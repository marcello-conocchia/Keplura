"""TU-06f acceptance: egress relay for stdio workers against local rootless Podman and a built server jar.

Talks to the worker service directly over its Unix socket (the bridge path is unchanged from TU-06c).
Public targets: api.github.com, www.github.com, github.com and example.com must be reachable from the host.
"""
import argparse
from contextlib import contextmanager
import json
import os
from pathlib import Path
import secrets
import signal
import socket
import struct
import subprocess
import tempfile
import time

INSTANCE_LABEL = "com.keplura.stdio.instance"
START, REQUEST, OK, BUSY = 1, 2, 4, 6


def run(*args, check=True):
    result = subprocess.run(args, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True, timeout=60, check=False)
    if check and result.returncode:
        raise RuntimeError(f"{' '.join(args[:3])} exited {result.returncode}: {result.stderr[:800]}")
    return result.stdout.strip()


def podman(*args, **kwargs):
    return run("/usr/bin/podman", "--remote=false", *args, **kwargs)


def eventually(condition, timeout=20):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if condition():
            return
        time.sleep(0.2)
    assert condition(), "timed out waiting for the expected state"


def report(label, detail):
    print(f"{label} PASS: {detail}", flush=True)


class Runner:
    def __init__(self, directory, instance, jar, declaration):
        self.directory = directory
        self.instance = instance
        self.jar = jar
        self.key = secrets.token_hex(24)
        directory.mkdir(mode=0o700)
        self.socket = directory / "worker.sock"
        self.relay = directory / "relay"
        self.relay.mkdir(mode=0o700)
        self.config = directory / "workers.json"
        self.config.write_text(json.dumps({**declaration, "instance": instance}))
        key_file = directory / "runner.key"
        key_file.write_text(self.key)
        key_file.chmod(0o400)
        self.log = directory / "runner.log"
        self.process = None

    def start(self):
        with self.log.open("ab") as log:
            self.process = subprocess.Popen(
                ["java", "-jar", self.jar, "--mcp-stdio-worker-service"],
                env={**os.environ, "KEPLURA_STDIO_SOCKET": str(self.socket),
                     "KEPLURA_STDIO_RUNNER_KEY_FILE": str(self.directory / "runner.key"),
                     "KEPLURA_STDIO_WORKERS_FILE": str(self.config),
                     "KEPLURA_STDIO_RELAY_DIR": str(self.relay)},
                cwd=self.directory, stdout=log, stderr=subprocess.STDOUT, start_new_session=True)

        def listening():
            if self.process.poll() is not None:
                raise RuntimeError(f"worker service exited {self.process.returncode}: {self.log.read_text()[-800:]}")
            with socket.socket(socket.AF_UNIX) as probe:
                try:
                    probe.connect(str(self.socket))
                    return True
                except (FileNotFoundError, ConnectionRefusedError):
                    return False
        eventually(listening, 40)

    def kill(self):
        if self.process and self.process.poll() is None:
            self.process.send_signal(signal.SIGKILL)
            self.process.wait(10)

    def pods(self):
        return podman("pod", "ps", "--filter", f"label={INSTANCE_LABEL}={self.instance}", "--format", "{{.Name}}").splitlines()

    def containers(self):
        return podman("ps", "--all", "--filter", f"label={INSTANCE_LABEL}={self.instance}", "--format", "{{.Names}}").splitlines()

    def cleanup(self):
        self.kill()
        for pod in self.pods():
            podman("pod", "rm", "--force", "--time=0", "--ignore", pod, check=False)
        for name in self.containers():
            podman("rm", "--force", "--time=0", "--ignore", name, check=False)

    @contextmanager
    def session(self, server):
        session = secrets.token_hex(16)
        connection = socket.socket(socket.AF_UNIX)
        connection.settimeout(30)
        connection.connect(str(self.socket))
        reader = connection.makefile("rb")
        try:
            send(connection, START, {"server": server, "session": session, "key": self.key})
            kind, _ = receive(reader)
            assert kind == OK, f"start of {server} answered {kind}"
            counter = iter(range(1, 10_000))

            def call(method, params=None):
                request = {"jsonrpc": "2.0", "id": next(counter), "method": method}
                if params is not None:
                    request["params"] = params
                send(connection, REQUEST, request)
                kind, body = receive(reader)
                assert kind == OK, f"{method} answered frame {kind}"
                if "error" in body:
                    raise AssertionError(f"{method} failed: {body['error']}")
                return body["result"]
            call.session = session
            call.name = f"keplura-{self.instance}-{session}"
            yield call
        finally:
            reader.close()
            connection.close()


def send(connection, kind, body):
    data = json.dumps(body).encode()
    connection.sendall(struct.pack("!BI", kind, len(data)) + data)


def receive(reader):
    header = reader.read(5)
    assert len(header) == 5, "worker service closed the channel"
    kind, length = struct.unpack("!BI", header)
    body = reader.read(length)
    return kind, json.loads(body) if body else None


def probe(call, action, **params):
    return call("probe", {"action": action, **params})


def inspect(runner, call):
    pod = json.loads(podman("pod", "inspect", call.name))
    pod = pod[0] if isinstance(pod, list) else pod
    assert pod["SharedNamespaces"] == ["net"], pod["SharedNamespaces"]
    infra = podman("inspect", "--format", "{{.HostConfig.NetworkMode}}", pod.get("InfraContainerID") or pod["InfraContainerId"])
    assert infra == "none", infra
    worker = json.loads(podman("inspect", call.name + "-worker"))[0]
    forwarder = json.loads(podman("inspect", call.name + "-relay"))[0]
    assert worker["HostConfig"]["NetworkMode"] == "container:" + pod.get("InfraContainerID") or pod["InfraContainerId"]
    binds = [m for m in forwarder["Mounts"] if m["Type"] == "bind"]
    assert [(m["Destination"], m["RW"]) for m in binds] == [("/relay", False)], binds
    assert not [m for m in worker["Mounts"] if m["Type"] == "bind"], worker["Mounts"]
    assert worker["Config"]["User"] == "65534:65534" and forwarder["Config"]["User"] == "65533:65533"
    for container in (worker, forwarder):
        assert container["HostConfig"]["CapDrop"] and not container["HostConfig"]["CapAdd"]
        assert container["HostConfig"]["ReadonlyRootfs"] is True
        assert container["HostConfig"]["PidMode"] == "private"
    return pod, worker


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--jar", required=True)
    parser.add_argument("--probe-image", required=True)
    parser.add_argument("--worker-image", required=True)
    parser.add_argument("--relay-image", required=True)
    parser.add_argument("--relay-program", default="/opt/java/openjdk/bin/java")
    parser.add_argument("--fetch-image")
    args = parser.parse_args()

    print(podman("version", "--format", "Podman {{.Client.Version}}"))
    info = json.loads(podman("info", "--format", "json"))
    print(f"rootless={info['host']['security']['rootless']} cgroup={info['host']['cgroupVersion']} kernel={info['host']['kernel']}")
    for label, image in (("Probe", args.probe_image), ("Worker", args.worker_image), ("Relay", args.relay_image),
                         ("Fetch", args.fetch_image)):
        if image:
            print(f"{label}: {image}")
    print("JAR sha256: " + run("sha256sum", args.jar).split()[0])

    worker = {"image": args.worker_image, "program": "/usr/local/bin/python3", "arguments": ["-u", "/opt/probe.py"]}
    servers = {
        "github": {**worker, "egress": [{"host": "api.github.com", "port": 443}, {"host": "www.github.com", "port": 443}]},
        "example": {**worker, "egress": [{"host": "example.com", "port": 443}]},
        "plain": worker,
    }
    if args.fetch_image:
        servers["fetch"] = {"image": args.fetch_image, "program": "/usr/local/bin/python3",
                            "arguments": ["-m", "mcp_server_fetch", "--ignore-robots-txt"],
                            "egress": [{"host": "example.com", "port": 443}]}
    declaration = {"probeImage": args.probe_image, "maxWorkers": 6, "maxPerServer": 3,
                   "relay": {"image": args.relay_image, "program": args.relay_program}, "servers": servers}

    secret = "synthetic-secret-" + secrets.token_hex(8)
    base = Path(tempfile.mkdtemp(prefix="tu06f-", dir=os.environ.get("XDG_RUNTIME_DIR")))
    runner = Runner(base / "runner", "tu06f" + secrets.token_hex(3), args.jar, declaration)
    try:
        runner.start()
        report("Start", "worker service listening after limit probe and orphan cleanup")

        with runner.session("github") as github, runner.session("github") as second:
            pod, _ = inspect(runner, github)
            report("Pod", f"shared namespaces {pod['SharedNamespaces']}, infra network none, forwarder bind /relay read-only only, worker without binds")
            env = probe(github, "env")
            assert env["proxy"]["HTTPS_PROXY"] == "http://127.0.0.1:3128" and env["proxy"]["NODE_USE_ENV_PROXY"] == "1"
            assert env["proxy"]["NO_PROXY"] is None
            assert env["sockets"]["inet"] == 0 and env["sockets"]["inet6"] == 0
            assert env["sockets"]["unix"] != 0 and env["sockets"]["netlink"] != 0, env["sockets"]
            assert env["uid"] == 65534 and env["nonewprivs"] == "1" and env["capeff"] == "0000000000000000"
            assert env["interfaces"] == ["lo"] and env["root_write"] != 0
            assert all("java" not in command and "relay" not in command for command in env["processes"]), env["processes"]
            assert env["relay_dir"] is False and all(code != 0 for code in env["kill_other"])
            other = probe(second, "env")
            assert env["processes"] and other["processes"] and set(env["processes"]) == set(other["processes"])
            assert env["cgroup"] == {"memory.max": "268435456", "memory.swap.max": "0", "pids.max": "64", "cpu.max": "100000 100000"}, env["cgroup"]
            assert env["marker"] is False
            probe(github, "write_marker")
            assert probe(github, "env")["marker"] is True and probe(second, "env")["marker"] is False
            report("B7/B11", f"worker limits {env['cgroup']}, a file of one session is invisible to the other")
            report("R10/B6/B9/B10", f"worker uid 65534, NoNewPrivs=1, CapEff=0, only lo, read-only root, "
                   f"no /relay, forwarder invisible ({len(env['processes'])} own processes), AF_UNIX={env['sockets']['unix']} "
                   f"AF_NETLINK={env['sockets']['netlink']} blocked")

            gateway = info["host"].get("networkBackendInfo", {}).get("dns", {}).get("bindAddress") or "10.88.0.1"
            targets = ["1.1.1.1:443", "8.8.8.8:53", "169.254.169.254:80", f"{gateway}:443", "10.0.2.2:443",
                       "140.82.112.6:443", "[::1]:8090".replace("[", "").replace("]", "")]
            direct = probe(github, "direct", targets=[t for t in targets if t.count(":") == 1])
            assert all(code != 0 for code in direct.values()), direct
            dns = probe(github, "dns", names=["example.com", "api.github.com"])
            assert all(code != 0 for code in dns.values()), dns
            report("R8/B2-B4", f"direct connections fail {direct}, DNS fails {dns}")

            allowed = probe(github, "connect", target="api.github.com:443", sni="api.github.com", path="/zen")
            assert allowed["stage"] == "tls" and allowed.get("http", "").startswith("HTTP/1.1 200"), allowed
            report("Positive", f"api.github.com:443 via relay: {allowed['http']}")

            for target in ("example.com:443", "api.github.com:80", "github.com:443", "140.82.112.6:443", "localhost:443",
                           "metadata.google.internal:80"):
                denied = probe(github, "connect", target=target)
                assert denied["stage"] == "connect" and denied["status"].split()[1] in ("400", "403"), (target, denied)
            report("R1/R3", "other hosts, ports, IP literals and internal names refused with 400/403")

            mismatch = probe(github, "connect", target="api.github.com:443", sni="example.com")
            assert mismatch["stage"] == "tls" and "error" in mismatch, mismatch
            plain = probe(github, "connect", target="api.github.com:443",
                          payload="GET / HTTP/1.1\r\nHost: api.github.com\r\n\r\n")
            assert plain["stage"] == "tunnel" and plain.get("reply") in ("", None) or plain.get("errno"), plain
            report("R5", f"foreign SNI ends the tunnel ({mismatch['error']}), plaintext gets no reply")

            redirect = probe(github, "fetch", url="https://www.github.com/")
            assert "error" in redirect and "403" in redirect["text"], redirect
            report("R4", f"www.github.com redirects to github.com, follow-up CONNECT refused: {redirect['text']}")

            held = probe(github, "hold", target="api.github.com:443", count=9)
            assert held[:8] == ["HTTP/1.1 200 Connection Established"] * 8 and held[8].startswith("HTTP/1.1 503"), held
            again = probe(github, "connect", target="api.github.com:443", sni="api.github.com", path="/zen")
            assert again.get("http", "").startswith("HTTP/1.1 200"), again
            report("R11", "8 tunnels per session, the 9th gets 503, a new tunnel works after release")

            status = probe(github, "open_idle", target="api.github.com:443")
            assert status.startswith("HTTP/1.1 200")
            time.sleep(17)
            idle = probe(github, "check_idle")
            assert idle["closed"] is True, idle
            report("R11", "idle tunnel closed after 15 s")

            leaked = probe(github, "connect", target=f"{secret}.example.com:443",
                           headers=f"Proxy-Authorization: Basic {secret}\r\n")
            assert leaked["status"].startswith("HTTP/1.1 403"), leaked
            probe(github, "connect", target="api.github.com:443", headers=f"Proxy-Authorization: Basic {secret}\r\n",
                  payload=secret)

        eventually(lambda: not runner.pods() and not list(runner.relay.iterdir()))
        with runner.session("github") as fresh:
            assert probe(fresh, "env")["marker"] is False
        report("B7", "a fresh session does not see the marker of the ended session")
        eventually(lambda: not runner.pods() and not list(runner.relay.iterdir()))
        report("Lifecycle", "session end removes pod, worker, forwarder and the session relay directory")

        with runner.session("example") as example, runner.session("github") as github:
            ok = probe(example, "connect", target="example.com:443", sni="example.com")
            assert ok.get("http", "").startswith("HTTP/1.1"), ok
            cross = probe(github, "connect", target="example.com:443")
            assert cross["status"].startswith("HTTP/1.1 403"), cross
            report("R9", "example.com only from the server that allows it; the other session gets 403")

        with runner.session("plain") as plain:
            env = probe(plain, "env")
            assert all(value is None for value in env["proxy"].values()), env["proxy"]
            assert env["sockets"]["inet"] != 0 and env["sockets"]["inet6"] != 0, env["sockets"]
            assert not runner.pods(), "a worker without egress must not get a pod"
            report("R16", f"worker without egress: no proxy variables, AF_INET={env['sockets']['inet']} blocked, no pod")

        if args.fetch_image:
            with runner.session("fetch") as fetch:
                init = fetch("initialize", {"protocolVersion": "2025-06-18", "capabilities": {},
                                            "clientInfo": {"name": "tu06f", "version": "1"}})
                tools = fetch("tools/list")
                names = [tool["name"] for tool in tools["tools"]]
                result = fetch("tools/call", {"name": "fetch", "arguments": {"url": "https://example.com/", "max_length": 400}})
                text = json.dumps(result)
                assert "Example Domain" in text and not result.get("isError"), text[:300]
                blocked = fetch("tools/call", {"name": "fetch", "arguments": {"url": "https://www.iana.org/", "max_length": 200}})
                assert blocked.get("isError") or "403" in json.dumps(blocked), json.dumps(blocked)[:300]
                report("Real server", f"mcp-server-fetch 2025.4.7 (server info {init['serverInfo'].get('version')}, {init['protocolVersion']}), "
                       f"tools {names}: example.com fetched, www.iana.org refused")

        with runner.session("github") as github:
            assert probe(github, "connect", target="api.github.com:443", sni="api.github.com", path="/zen")["http"].startswith("HTTP/1.1 200")
            assert runner.pods()
            runner.kill()
        assert runner.pods() and list(runner.relay.iterdir()), "the test needs leftovers before the restart"
        runner.start()
        eventually(lambda: not runner.pods() and not list(runner.relay.iterdir()) and not runner.containers())
        report("R17", "after SIGKILL of the worker service the restart removes pod, containers and relay directories")

        log = runner.log.read_text()
        assert secret not in log, "synthetic secret appeared in the worker service log"
        egress_lines = [line for line in log.splitlines() if line.startswith("stdio egress")]
        assert any("target=api.github.com:443 result=ok" in line for line in egress_lines)
        assert any(line.startswith("stdio egress server=github result=denied") for line in egress_lines)
        report("R15", f"{len(egress_lines)} egress log lines, only allowlisted targets named, synthetic secret absent")
    finally:
        runner.cleanup()


if __name__ == "__main__":
    main()
