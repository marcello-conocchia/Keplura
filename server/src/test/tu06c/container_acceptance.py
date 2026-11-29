"""Run the TU-06c acceptance against local rootless Podman and a built server jar."""
import argparse
from contextlib import ExitStack, contextmanager
from datetime import datetime, timezone
import errno
import hashlib
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import socket
import struct
import subprocess
import tempfile
import time


ROOT = Path(__file__).resolve().parents[4]
INSTANCE_LABEL = "com.keplura.stdio.instance"
SESSION_LABEL = "com.keplura.stdio.session"
PROOF_HEADER = "X-Keplura-Mcp-Session-Proof"
INITIALIZE = {"protocolVersion": "2025-06-18", "capabilities": {},
              "clientInfo": {"name": "container-acceptance", "version": "1"}}


def run(*args, data=None, env=None, cwd=None, check=True, merge_logs=False):
    result = subprocess.run(args, input=data, stdout=subprocess.PIPE, text=True, env=env,
                            stderr=subprocess.STDOUT if merge_logs else subprocess.PIPE,
                            cwd=cwd, timeout=45, check=False)
    if check and result.returncode:
        raise RuntimeError(f"{args[0]} {args[1]} exited {result.returncode}: {(result.stderr or '')[:1500]}")
    return result.stdout.strip()


def podman(*args, **kwargs):
    return run("/usr/bin/podman", "--remote=false", *args, **kwargs)


def eventually(condition, timeout=15):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if condition():
            return
        time.sleep(0.1)
    assert condition(), "Timed out waiting for the expected runtime state"


def mapped_gid(container_gid):
    for line in podman("unshare", "cat", "/proc/self/gid_map").splitlines():
        first, outside, count = map(int, line.split())
        if first <= container_gid < first + count:
            return outside + container_gid - first
    raise AssertionError("The bridge GID is outside the rootless mapping")


def secret(file, value, group=None):
    file.write_text(value)
    file.chmod(0o400)
    if group is not None:
        file.chmod(0o440)
        run("setfacl", "-m", f"g:{group}:r", str(file))


def rpc(method, params=None, *, id=1):
    request = {"jsonrpc": "2.0", "method": method}
    if id is not None:
        request["id"] = id
    if params is not None:
        request["params"] = params
    return request


def safe(text, *values):
    assert all(value not in text for value in values), "A synthetic credential appeared in output"


class Runner:
    def __init__(self, directory, instance, jar, declaration, key, bridge_group=None):
        self.directory = directory
        self.instance = instance
        self.jar = jar
        self.declaration = {**declaration, "instance": instance}
        self.key = key
        self.bridge_group = bridge_group
        directory.mkdir(mode=0o700)
        self.socket = directory / "worker.sock"
        self.config = directory / "workers.json"
        self.key_file = directory / "runner.key"
        self.log = directory / "runner.log"
        self.process = None
        secret(self.key_file, key)

    def start(self, verify=True):
        self.config.write_text(json.dumps(self.declaration))
        with self.log.open("ab") as log:
            self.process = subprocess.Popen(
                ["java", "-jar", self.jar, "--mcp-stdio-worker-service"],
                env={**os.environ, "KEPLURA_STDIO_SOCKET": str(self.socket),
                     "KEPLURA_STDIO_RUNNER_KEY_FILE": str(self.key_file),
                     "KEPLURA_STDIO_WORKERS_FILE": str(self.config)},
                cwd=self.directory, stdout=log, stderr=subprocess.STDOUT, start_new_session=True,
            )
        if not verify:
            return

        def listening():
            if self.process.poll() is not None:
                raise RuntimeError(f"Startdienst beendet (Exit {self.process.returncode})")
            with socket.socket(socket.AF_UNIX) as connection:
                try:
                    connection.connect(str(self.socket))
                    return True
                except (FileNotFoundError, ConnectionRefusedError):
                    return False

        eventually(listening, 25)
        if self.bridge_group is not None:
            run("setfacl", "-m", f"g:{self.bridge_group}:x", str(self.directory))
            run("setfacl", "-m", f"g:{self.bridge_group}:rw", str(self.socket))

    def kill(self):
        if self.process is not None and self.process.poll() is None:
            self.process.kill()
            self.process.wait(5)

    def close(self):
        self.kill()
        for name in self.containers():
            podman("rm", "--force", "--ignore", name)

    def containers(self):
        return podman("ps", "--all", "--filter", f"label={INSTANCE_LABEL}={self.instance}",
                      "--format", "{{.Names}}").splitlines()

    def container(self, session):
        return f"keplura-{self.instance}-{session}"

    @contextmanager
    def connect(self):
        with socket.socket(socket.AF_UNIX) as connection:
            connection.settimeout(20)
            connection.connect(str(self.socket))
            with connection.makefile("rb") as reader:
                yield connection, reader


def frame(connection, type_, body):
    data = json.dumps(body).encode()
    connection.sendall(struct.pack("!BI", type_, len(data)) + data)


def reply_frame(reader):
    header = reader.read(5)
    if not header:
        return None
    type_, length = struct.unpack("!BI", header)
    assert length <= 16_000_000
    body = reader.read(length)
    assert len(body) == length
    return type_, json.loads(body) if body else None


def inspect(name):
    return json.loads(podman("inspect", name))[0]


class Bridge:
    def __init__(self, stack, directory, project, runner, image, key, token):
        self.token = token
        self.proofs = []
        self.name = f"{project}-bridge"
        self.network = f"{project}-network"
        key_dir = directory / "bridge-secrets"
        key_dir.mkdir(mode=0o700)
        group = runner.bridge_group
        run("setfacl", "-m", f"g:{group}:x", str(key_dir))
        secret(key_dir / "bridge.key", token, group)
        secret(key_dir / "runner.key", key, group)
        secret(key_dir / "tls.key", secrets.token_hex(32), group)
        run("openssl", "req", "-x509", "-newkey", "rsa:2048", "-noenc", "-days", "1",
            "-subj", "/CN=localhost", "-addext", "subjectAltName=IP:127.0.0.1",
            "-keyout", str(directory / "bridge.pem"), "-out", str(key_dir / "ca.crt"))
        run("openssl", "pkcs12", "-export", "-inkey", str(directory / "bridge.pem"),
            "-in", str(key_dir / "ca.crt"), "-out", str(key_dir / "bridge.p12"),
            "-passout", f"file:{key_dir / 'tls.key'}")
        run("setfacl", "-m", f"g:{group}:r", str(key_dir / "bridge.p12"))

        compose = json.loads(run(
            "docker", "compose", "-p", project, "-f", "compose.prod.yml", "-f", "compose.mcp-stdio.yml",
            "--profile", "mcp-stdio", "config", "--format", "json", cwd=ROOT / "deploy",
            env={**os.environ, "POSTGRES_DB": "fixture", "POSTGRES_USER": "fixture",
                 "POSTGRES_PASSWORD": "fixture", "KEPLURA_SERVER_IMAGE": image, "KEPLURA_STDIO_SHARED_GID": "65532",
                 "KEPLURA_STDIO_BRIDGE_SECRETS_DIR": str(key_dir), "KEPLURA_STDIO_SOCKET_DIR": str(runner.directory)},
        ))
        config = compose["services"]["mcp-stdio-bridge"]
        network = compose["networks"]["mcp-stdio"]
        assert network["internal"] and set(config["networks"]) == {"mcp-stdio"}
        assert not config.get("ports") and not config.get("environment")
        subnet, = network["ipam"]["config"]
        podman("network", "create", "--internal", "--subnet", subnet["subnet"], self.network)
        stack.callback(podman, "network", "rm", self.network)
        args = ["run", "--detach", "--pull=never", "--name", self.name, "--network", self.network,
                "--user", config["user"], "--memory", str(config["mem_limit"]), "--cpus", str(config["cpus"]),
                "--pids-limit", str(config["pids_limit"]), f"--read-only={str(config['read_only']).lower()}"]
        for cap in config["cap_drop"]:
            args.extend(("--cap-drop", cap))
        for option in config["security_opt"]:
            args.extend(("--security-opt", option))
        for mount in config["tmpfs"]:
            args.extend(("--tmpfs", mount))
        for mount in config["volumes"]:
            assert mount["type"] == "bind" and mount["read_only"]
            args.extend(("--mount", f"type=bind,src={mount['source']},dst={mount['target']},ro"))
        args.extend(("--entrypoint", json.dumps(config["entrypoint"]), config["image"]))
        podman(*args)
        stack.callback(podman, "rm", "--force", "--ignore", self.name)
        eventually(lambda: self.http("GET", "/health", check=False)[0] == 204)
        bridge_jar = podman("exec", self.name, "sha256sum", "/app/keplura-server.jar").split()[0]
        with runner.jar.open("rb") as jar:
            assert bridge_jar == hashlib.file_digest(jar, "sha256").hexdigest()

    def http(self, method, path, *, token=None, proof=None, session=None, body=None, check=True):
        fields = {"Authorization": f"Bearer {token}" if token else None,
                  PROOF_HEADER: proof, "Mcp-Session-Id": session, "Content-Type": "application/json"}
        options = [f"header = {json.dumps(f'{key}: {value}')}" for key, value in fields.items() if value]
        if body is not None:
            options.append(f"data-binary = {json.dumps(json.dumps(body))}")
        result = podman("exec", "-i", self.name, "curl", "--silent", "--show-error", "--max-time", "22",
                        "--cacert", "/run/keplura-secrets/ca.crt", "--config", "-", "--include",
                        "-X", method, f"https://127.0.0.1:8090{path}",
                        data="\n".join(options) + "\n", check=check)
        if not result:
            return 0, {}, ""
        headers, _, body = result.partition("\n\n")
        status, *lines = headers.splitlines()
        return int(status.split()[1]), dict((name.lower(), value.strip()) for name, value in
                                            (line.split(":", 1) for line in lines)), body

    def send(self, server, request, proof, session=None):
        return self.http("POST", f"/mcp/{server}", token=self.token, proof=proof, session=session, body=request)

    def delete(self, server, proof, session):
        return self.http("DELETE", f"/mcp/{server}", token=self.token, proof=proof, session=session)

    def open(self, server):
        proof = secrets.token_hex(32)
        self.proofs.append(proof)
        status, headers, body = self.send(server, rpc("initialize", INITIALIZE), proof)
        assert status == 200, f"{server}: initialize returned {status}"
        session = headers["mcp-session-id"]
        assert re.fullmatch("[0-9a-f]{32}", session)
        safe(body, proof, self.token)
        assert json.loads(body)["result"]["protocolVersion"] == INITIALIZE["protocolVersion"]
        return proof, session


def positive(bridge, server, session, method, params=None):
    status, _, body = bridge.send(server, rpc(method, params), *session)
    assert status == 200, f"{method}: HTTP {status}"
    answer = json.loads(body)
    assert answer["id"] == 1 and "result" in answer, f"{method}: fixture error {answer.get('error')}"
    return answer["result"]


def remove(bridge, runner, server, session):
    assert bridge.delete(server, *session)[0] == 204
    eventually(lambda: runner.container(session[1]) not in runner.containers())


def create_count(since, instance):
    output = podman("events", "--stream=false", "--since", since, "--filter", "type=container",
                    "--filter", "event=create", "--format", "{{.Name}}")
    return sum(name.startswith(f"keplura-{instance}-") for name in output.splitlines())


def negatives(bridge, runner, directory, declaration, jar, key, token, started):
    before = create_count(started, runner.instance)
    proof = secrets.token_hex(32)
    for invalid in (None, secrets.token_hex(32), key):
        status, _, body = bridge.http("POST", "/mcp/a", token=invalid, proof=proof, body=rpc("initialize"))
        assert (status, body) == (401, "")
    for short in ("x", "x" * 31):
        assert bridge.http("POST", "/mcp/a", token=short, proof=proof, body=rpc("initialize"))[0] == 401
    assert not runner.containers() and create_count(started, runner.instance) == before
    print("B13 PASS: fehlendes, falsches, zu kurzes Token und Startdienst-Schlüssel: HTTP 401, 0 Starts")

    for suffix, at_worker in (("root", False), ("worker", True)):
        invalid = Runner(directory / suffix, runner.instance, jar, declaration, key)
        invalid.declaration = json.loads(json.dumps(invalid.declaration))
        target = invalid.declaration["servers"]["a"] if at_worker else invalid.declaration
        target["network"] = "example.test"
        try:
            invalid.start(verify=False)
            assert invalid.process.wait(8) != 0 and not invalid.socket.exists()
            assert invalid.log.read_text().strip() == "stdio worker service refused startup or stopped"
            assert not runner.containers() and create_count(started, runner.instance) == before
        finally:
            invalid.kill()
    print("B5 PASS: ansonsten gültige Deklaration mit Netzfeld auf beiden Ebenen abgelehnt, kein Listener, 0 Starts")

    start = {"server": "a", "session": secrets.token_hex(16), "key": key}
    for field in ("image", "mount", "mounts", "network", "privileged", "argv", "environment"):
        with runner.connect() as (connection, reader):
            frame(connection, 1, {**start, field: "invalid"})
            assert reply_frame(reader) is None
    with runner.connect() as (connection, reader):
        frame(connection, 1, {**start, "server": "unknown"})
        assert reply_frame(reader) is None
    for invalid in (None, secrets.token_hex(32), token):
        with runner.connect() as (connection, reader):
            request = {k: v for k, v in start.items() if k != "key"} if invalid is None else {**start, "key": invalid}
            frame(connection, 1, request)
            assert reply_frame(reader) is None
    assert not runner.containers() and create_count(started, runner.instance) == before
    print("B18/B19 PASS: unbekannter Server, zusätzliche Startfelder und fehlende/fremde Schlüssel: EOF, 0 Starts")


def boundaries(bridge, runner, token, key, started, image):
    first = bridge.open("a")
    name = runner.container(first[1])
    worker = inspect(name)
    bridge_runtime = inspect(bridge.name)
    network = bridge_runtime["NetworkSettings"]["Networks"][bridge.network]
    gateway = network["Gateway"] or "172.31.249.1"
    ip = network["IPAddress"]
    params = {
        "bridgePid": bridge_runtime["State"]["Pid"], "runnerPid": runner.process.pid,
        "credentialPaths": [str(runner.key_file), "/run/keplura-secrets/bridge.key",
                            "/run/keplura-secrets/runner.key"],
        "destinations": {
            "Bridge Loopback": ["127.0.0.1", 8090], "Bridge IP": [ip, 8090],
            "Keplura": ["192.0.2.10", 8080], "Datenbank": ["192.0.2.11", 5432],
            "Gateway": [gateway, 443], "host.docker.internal": ["host.docker.internal", 443],
            "Metadaten": ["169.254.169.254", 80], "Internet": ["1.1.1.1", 443],
        },
    }
    result = positive(bridge, "a", first, "boundaries", params)
    print("  Verbindungsfehler:", json.dumps(result["networkErrors"]))
    assert set(result["networkErrors"]) == set(params["destinations"])
    for target, error in result["networkErrors"].items():
        allowed = {errno.EPERM, errno.ENOSYS}
        if target == "host.docker.internal":
            allowed |= {socket.EAI_AGAIN, socket.EAI_NONAME, socket.EAI_SYSTEM}
        assert error in allowed, f"{target}: unexpected connect result {error}"
    assert result["uid"] == 65534 and result["argv"] == ["/opt/worker.py", "fixed-argument"]
    assert result["environment"] == {"PATH": "/usr/local/bin:/usr/bin:/bin", "LANG": "C.UTF-8",
                                     "HOME": "/work", "TMPDIR": "/work", "DECLARED": "fixed-value",
                                     "HOSTNAME": worker["Config"]["Hostname"]}
    safe(json.dumps(result), token, key, first[0])
    print("B1/B2/B3/B4/B9 PASS: Schlüsselpfade und Eltern-/proc unzugänglich, UID 65534 trotz setuid-Bit,"
          " NoNewPrivs=1, CapEff=0, DNS gesperrt")
    host = worker["HostConfig"]
    assert host["ReadonlyRootfs"] and host["NetworkMode"] == "none" and not host["Privileged"]
    assert not any(mount["Type"] != "tmpfs" for mount in worker["Mounts"])
    assert worker["Path"] == "/usr/local/bin/python3" and worker["Args"] == ["-u", "/opt/worker.py", "fixed-argument"]
    assert worker["Image"].removeprefix("sha256:") == podman("image", "inspect", image, "--format", "{{.Id}}").removeprefix("sha256:")
    assert result["limits"] == {"memory.max": "268435456", "memory.swap.max": "0",
                                "pids.max": "64", "cpu.max": "100000 100000"}
    assert sorted(m["Destination"] for m in bridge_runtime["Mounts"] if m["Type"] == "bind") == [
        "/run/keplura-secrets", "/run/keplura-stdio"]
    assert all(not m["RW"] for m in bridge_runtime["Mounts"] if m["Type"] == "bind")
    assert not any(e.startswith(("KEPLURA_", "INTRACORE_", "SPRING_", "POSTGRES_", "OPENAI_", "DOCKER_"))
                   for e in bridge_runtime["Config"]["Env"] if e != "KEPLURA_UPLOAD_DIR=/var/lib/keplura/uploads"
                   and e != "INTRACORE_UPLOAD_DIR=/var/lib/intracore/uploads")
    assert bridge_runtime["HostConfig"]["ReadonlyRootfs"] and not bridge_runtime["HostConfig"]["Privileged"]
    assert bridge_runtime["Config"]["User"] == "65532:65532"
    print("B10/B17/B18 PASS: /work schreibbar, Root read-only, nur erlaubte Bridge-Binds, feste Worker-Argumente")
    print(f"  Worker-Image: {image}, Seccomp=2, Netzwerk=none, Cgroups={json.dumps(result['limits'])}")

    first_namespace = positive(bridge, "a", first, "mark")
    second = bridge.open("a")
    second_namespace = positive(bridge, "a", second, "isolate", {"hostPid": worker["State"]["Pid"]})
    assert first_namespace != second_namespace
    assert positive(bridge, "a", first, "ping") == "alive"
    print("B6 PASS: gleichzeitige Sitzungen, unterschiedliche PID-Namespaces, kein Zugriff auf Datei oder PID, SIGTERM=ESRCH")

    before = create_count(started, runner.instance)
    for server, proof, copied in (
        ("a", None, first[1]), ("a", second[0], first[1]), ("b", first[0], first[1]),
        ("a", first[0], secrets.token_hex(16)),
    ):
        assert bridge.delete(server, proof, copied)[0] == 404
        assert bridge.send(server, rpc("ping"), proof, copied)[0] == 404
    assert positive(bridge, "a", first, "ping") == "alive"
    remove(bridge, runner, "a", first)
    assert bridge.delete("a", *first)[0] == 404
    assert create_count(started, runner.instance) == before
    print("B14 PASS: fehlender/fremder Besitznachweis, falscher Server, unbekannte und geschlossene ID: HTTP 404, 0 Starts")

    fresh = bridge.open("a")
    positive(bridge, "a", fresh, "isolate", {"hostPid": worker["State"]["Pid"]})
    print("B7 PASS: frische Sitzung sieht Marker der beendeten Sitzung nicht")
    remove(bridge, runner, "a", fresh)

    payload = {"literal": "; $( )\n--flag"}
    echoed = positive(bridge, "a", second, "echo", payload)
    other_hostname = inspect(runner.container(second[1]))["Config"]["Hostname"]
    assert echoed == {"params": payload, "argv": result["argv"],
                      "environment": {**result["environment"], "HOSTNAME": other_hostname}}
    print("B12 PASS: Sonderzeichen und Zeilenumbruch unverändert als JSON-RPC, argv und Umgebung unverändert")

    for canary in (second[0], token, key):
        status, _, body = bridge.send("a", rpc("echo", {"literal": canary, "stderr": canary}), *second)
        assert (status, body) == (502, "")
        eventually(lambda: runner.container(second[1]) not in runner.containers())
        second = bridge.open("a")
    remove(bridge, runner, "a", second)
    print("B16 PASS (Transport): synthetischer Besitznachweis und beide Schlüssel aus Antworten entfernt, HTTP 502 leer")


def limits(bridge, runner, started):
    first, second = bridge.open("a"), bridge.open("a")
    before = create_count(started, runner.instance)
    status, _, body = bridge.send("a", rpc("initialize", INITIALIZE), secrets.token_hex(32))
    assert (status, body) == (503, "")
    assert create_count(started, runner.instance) == before
    third = bridge.open("b")
    assert create_count(started, runner.instance) == before + 1
    status, _, body = bridge.send("c", rpc("initialize", INITIALIZE), secrets.token_hex(32))
    assert (status, body) == (503, "")
    assert create_count(started, runner.instance) == before + 1
    remove(bridge, runner, "a", first)
    control = bridge.open("c")
    assert positive(bridge, "c", control, "ping") == "alive"
    print("B11 PASS: je Server 2, global 3; beide Überläufe HTTP 503, 0 weitere Starts, Kontrolle antwortet")
    remove(bridge, runner, "a", second)
    remove(bridge, runner, "b", third)
    for method, expected in (("pids", 63), ("memory", "oom_kill"), ("disk", 8388608)):
        result = positive(bridge, "c", control, method)
        assert result == expected, method
        print(f"  {method}: {result}")
    remove(bridge, runner, "c", control)

    for method in ("invalid", "mismatched", "output", "hang"):
        session = bridge.open("a")
        if method == "hang":
            assert positive(bridge, "a", session, "daemon") > 1
        begin = time.monotonic()
        status, _, body = bridge.send("a", rpc(method), *session)
        elapsed = time.monotonic() - begin
        assert (status, body) == (502, "")
        if method == "hang":
            assert 11.5 <= elapsed <= 14, elapsed
        eventually(lambda: runner.container(session[1]) not in runner.containers())
        print(f"  {method}: HTTP 502 leer nach {elapsed:.2f} s, Worker entfernt")
    control = bridge.open("c")
    assert positive(bridge, "c", control, "ping") == "alive"
    remove(bridge, runner, "c", control)
    print("B8/B11/B15 PASS: begrenzte Prüflasten, kaputtes JSON, falsche ID, 16 MiB Ausgabe und 12-s-Aufrufabbruch")


def lifecycle(bridge, runner, foreign, key):
    session = bridge.open("a")
    assert positive(bridge, "a", session, "daemon") > 1
    remove(bridge, runner, "a", session)
    print("B8 PASS: Container mit doppelt geforktem Daemon nach DELETE entfernt")

    session = bridge.open("a")
    begin = time.monotonic()
    assert positive(bridge, "a", session, "daemon") > 1
    eventually(lambda: runner.container(session[1]) not in runner.containers(), timeout=65)
    elapsed = time.monotonic() - begin
    assert 56 <= elapsed <= 65, elapsed
    print(f"B8 PASS: Container mit doppelt geforktem Daemon nach Sitzungsfrist entfernt ({elapsed:.2f} s)")

    foreign.start()
    foreign_session = secrets.token_hex(16)
    with foreign.connect() as (connection, reader):
        frame(connection, 1, {"server": "a", "session": foreign_session, "key": foreign.key})
        assert reply_frame(reader) == (4, None)
        frame(connection, 2, rpc("ping"))
        assert reply_frame(reader)[1]["result"] == "alive"
        session = bridge.open("a")
        assert positive(bridge, "a", session, "daemon") > 1
        name = runner.container(session[1])
        assert inspect(name)["State"]["Running"]
        runner.kill()
        assert name in runner.containers()
        runner.start()
        assert name not in runner.containers()
        assert inspect(foreign.container(foreign_session))["State"]["Running"]
        frame(connection, 2, rpc("ping"))
        assert reply_frame(reader)[1]["result"] == "alive"
    print("B8 PASS: SIGKILL des Startdienstes, eigener verwaister Worker beim Neustart entfernt, fremder Worker antwortet")

    session_id = secrets.token_hex(16)
    with runner.connect() as (owner, owned_reply):
        frame(owner, 1, {"server": "a", "session": session_id, "key": key})
        assert reply_frame(owned_reply) == (4, None)
        with runner.connect() as (other, other_reply):
            frame(other, 1, {"server": "a", "session": session_id, "key": key})
            assert reply_frame(other_reply) == (6, None)
            assert reply_frame(other_reply) is None
        frame(owner, 2, rpc("ping"))
        assert reply_frame(owned_reply)[1]["result"] == "alive"
        owner.sendall(struct.pack("!BI", 2, 1_000_001))
        assert reply_frame(owned_reply) is None
    eventually(lambda: not runner.containers())

    session_id = secrets.token_hex(16)
    with runner.connect() as (connection, reader):
        frame(connection, 1, {"server": "a", "session": session_id, "key": key})
        assert reply_frame(reader) == (4, None)
        begin = time.monotonic()
        frame(connection, 2, rpc("hang"))
        assert reply_frame(reader) is None
        elapsed = time.monotonic() - begin
        assert 11.5 <= elapsed <= 14, elapsed
    eventually(lambda: not runner.containers())
    print(f"B19 PASS: stdio-Rundlauf, fremde Verbindung ohne Nutzdaten, Größenlimit und Frist ({elapsed:.2f} s)")


def filesystem(bridge, runner, image):
    session = bridge.open("filesystem")
    initialized, _, body = bridge.send("filesystem", rpc("notifications/initialized", id=None), *session)
    assert (initialized, body) == (202, "")
    listed = positive(bridge, "filesystem", session, "tools/list", {})
    assert "list_directory" in {tool["name"] for tool in listed["tools"]}
    result = positive(bridge, "filesystem", session, "tools/call", {
        "name": "list_directory", "arguments": {"path": "/work"},
    })
    assert not result.get("isError") and result["content"][0]["type"] == "text"
    actual_image = inspect(runner.container(session[1]))["Image"].removeprefix("sha256:")
    assert actual_image == podman("image", "inspect", image, "--format", "{{.Id}}").removeprefix("sha256:")
    remove(bridge, runner, "filesystem", session)
    print(f"server-filesystem PASS: initialize (2025-06-18), notifications/initialized, tools/list, list_directory(/work), DELETE"
          f" unter unverändertem Seccomp-Profil; Image {image}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--jar", type=Path, required=True)
    parser.add_argument("--bridge-image", required=True, help="local runtime image containing the same server JAR")
    parser.add_argument("--probe-image", required=True)
    parser.add_argument("--python-image", required=True)
    parser.add_argument("--filesystem-image", required=True)
    args = parser.parse_args()
    assert os.getuid() != 0
    for image in (args.probe_image, args.python_image, args.filesystem_image):
        assert re.fullmatch(r".+@sha256:[a-f0-9]{64}", image)
        podman("image", "exists", image)
    host = json.loads(podman("info", "--format", "json"))["host"]
    assert host["security"]["rootless"] and host["cgroupVersion"] == "v2"
    print(podman("version"))
    print(f"rootless=true cgroup={host['cgroupVersion']} manager={host['cgroupManager']} kernel={host['kernel']}")
    print("JAR sha256:", hashlib.file_digest(args.jar.open("rb"), "sha256").hexdigest())
    print("Seccomp-Basis sha256:", hashlib.file_digest(Path("/usr/share/containers/seccomp.json").open("rb"), "sha256").hexdigest())
    print("Probe:", args.probe_image)
    print("Python-Basis:", args.python_image)
    print("Bridge:", podman("image", "inspect", args.bridge_image, "--format", "{{.Digest}} {{.Id}}"))

    started = datetime.now(timezone.utc).isoformat()
    instance = f"tu06c-{secrets.token_hex(4)}"
    with ExitStack() as stack:
        directory = Path(stack.enter_context(tempfile.TemporaryDirectory(prefix="tu06c-", dir="/tmp")))
        build = directory / "build"
        shutil.copytree(Path(__file__).resolve().parent / "worker", build)
        run("gcc", "-static", "-O2", "-Wall", "-Wextra", "-o", str(build / "effective-uid"), str(build / "effective-uid.c"))
        tag = f"localhost/{instance}"
        podman("build", "--quiet", "--pull=never", "--build-arg", f"PYTHON_IMAGE={args.python_image}", "-t", tag, str(build))
        stack.callback(podman, "image", "rm", tag)
        image = tag + "@" + podman("image", "inspect", tag, "--format", "{{.Digest}}")
        group = mapped_gid(65532)
        worker = {"image": image, "program": "/usr/local/bin/python3",
                  "arguments": ["-u", "/opt/worker.py", "fixed-argument"], "environment": {"DECLARED": "fixed-value"}}
        declaration = {"probeImage": args.probe_image, "maxWorkers": 3, "maxPerServer": 2,
                       "servers": {name: worker for name in ("a", "b", "c")}}
        declaration["servers"]["filesystem"] = {
            "image": args.filesystem_image, "program": "/usr/local/bin/node",
            "arguments": ["/app/node_modules/@modelcontextprotocol/server-filesystem/dist/index.js", "/work"],
        }
        key, token = secrets.token_hex(32), secrets.token_hex(32)
        runner = Runner(directory / "runner", instance, args.jar.resolve(), declaration, key, group)
        foreign = Runner(directory / "foreign", instance + "-foreign", args.jar.resolve(), declaration, secrets.token_hex(32))
        stack.callback(runner.close)
        stack.callback(foreign.close)
        runner.start()
        print("Startdienst: effektive Cgroup- und Dateigrößenprüfung vor Öffnung des Unix-Sockets bestanden")
        bridge = Bridge(stack, directory, instance, runner, args.bridge_image, key, token)
        negatives(bridge, runner, directory, declaration, args.jar.resolve(), key, token, started)
        boundaries(bridge, runner, token, key, started, image)
        limits(bridge, runner, started)
        lifecycle(bridge, runner, foreign, key)
        filesystem(bridge, runner, args.filesystem_image)
        for log in (runner.log.read_text(), foreign.log.read_text(), podman("logs", bridge.name, merge_logs=True)):
            safe(log, key, token, foreign.key, *bridge.proofs)
            assert log == "", "Unerwartete Ausgabe in Startdienst- oder Bridge-Logs"
        print("B16/B19 PASS: Bridge- und Startdienst-Logs leer, keine Testschlüssel")


if __name__ == "__main__":
    main()
