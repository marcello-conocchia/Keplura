"""Fixed probes for a hardened stdio worker with and without egress (TU-06f acceptance)."""
import errno
import json
import os
from pathlib import Path
import socket
import ssl
import sys
import urllib.error
import urllib.request

PROXY = ("127.0.0.1", 3128)
IDLE = []


def errno_of(action):
    try:
        result = action()
        if hasattr(result, "close"):
            result.close()
        return 0
    except OSError as error:
        return error.errno or -1


def direct(host, port):
    return errno_of(lambda: socket.create_connection((host, port), timeout=2))


def connect(target, *, sni=None, headers="", path=None, payload=None):
    """CONNECT through the forwarder, then optionally TLS with the given SNI and one HTTP request."""
    try:
        raw = socket.create_connection(PROXY, timeout=8)
    except OSError as error:
        return {"stage": "proxy", "errno": error.errno}
    with raw:
        raw.sendall(f"CONNECT {target} HTTP/1.1\r\nHost: {target}\r\n{headers}\r\n".encode())
        status = b""
        while not status.endswith(b"\r\n\r\n") and len(status) < 4096:
            chunk = raw.recv(1)
            if not chunk:
                break
            status += chunk
        line = status.split(b"\r\n", 1)[0].decode(errors="replace")
        if not line.startswith("HTTP/1.1 200"):
            return {"stage": "connect", "status": line}
        if sni is None:
            if payload is not None:
                raw.sendall(payload.encode())
            try:
                return {"stage": "tunnel", "status": line, "reply": raw.recv(1)}
            except OSError as error:
                return {"stage": "tunnel", "status": line, "errno": error.errno}
        context = ssl.create_default_context()
        try:
            with context.wrap_socket(raw, server_hostname=sni) as tls:
                tls.sendall(f"GET {path or '/'} HTTP/1.1\r\nHost: {sni}\r\nUser-Agent: keplura-tu06f-probe\r\nConnection: close\r\n\r\n".encode())
                head = tls.recv(64).split(b"\r\n", 1)[0].decode(errors="replace")
                return {"stage": "tls", "status": line, "http": head}
        except (OSError, ssl.SSLError) as error:
            return {"stage": "tls", "status": line, "error": type(error).__name__}


def fetch(url):
    """Uses the standard proxy variables like an ordinary HTTP client; follows redirects."""
    try:
        with urllib.request.urlopen(url, timeout=10) as response:
            return {"status": response.status, "url": response.url}
    except urllib.error.HTTPError as error:
        return {"status": error.code, "url": error.url}
    except (urllib.error.URLError, OSError) as error:
        return {"error": type(getattr(error, "reason", error)).__name__, "text": str(getattr(error, "reason", error))[:120]}


def environment():
    families = {"inet": socket.AF_INET, "inet6": socket.AF_INET6, "unix": socket.AF_UNIX, "netlink": socket.AF_NETLINK}
    sockets = {name: errno_of(lambda family=family: socket.socket(family, socket.SOCK_STREAM if family != socket.AF_NETLINK else socket.SOCK_RAW))
               for name, family in families.items()}
    status = dict(line.split(":\t", 1) for line in Path("/proc/self/status").read_text().splitlines() if ":\t" in line)
    processes = sorted(int(p) for p in os.listdir("/proc") if p.isdigit())
    commands = [Path(f"/proc/{p}/cmdline").read_bytes().replace(b"\0", b" ").decode(errors="replace")[:80]
                for p in processes if Path(f"/proc/{p}/cmdline").exists()]
    return {
        "proxy": {key: os.environ.get(key) for key in ("HTTPS_PROXY", "HTTP_PROXY", "https_proxy", "http_proxy",
                                                       "NODE_USE_ENV_PROXY", "NO_PROXY", "no_proxy")},
        "sockets": sockets,
        "uid": os.getuid(), "nonewprivs": status.get("NoNewPrivs", "").strip(), "capeff": status.get("CapEff", "").strip(),
        "processes": commands,
        "relay_dir": Path("/relay").exists(),
        "interfaces": sorted(line.split(":")[0].strip() for line in Path("/proc/net/dev").read_text().splitlines()[2:]),
        "root_write": errno_of(lambda: open("/probe", "w")),
        "cgroup": {name: Path("/sys/fs/cgroup", name).read_text().strip() for name in ("memory.max", "memory.swap.max", "pids.max", "cpu.max")},
        "marker": Path("/work/marker").exists(),
        "kill_other": [errno_of(lambda p=p: os.kill(p, 0)) for p in range(2, 40) if p not in processes][:3],
    }


def handle(request):
    params = request.get("params") or {}
    action = params.get("action")
    if action == "env":
        return environment()
    if action == "write_marker":
        Path("/work/marker").write_text("session data")
        return True
    if action == "direct":
        return {target: direct(*target.rsplit(":", 1)) for target in params["targets"]}
    if action == "dns":
        return {name: errno_of(lambda name=name: socket.getaddrinfo(name, 443)) for name in params["names"]}
    if action == "connect":
        return connect(params["target"], sni=params.get("sni"), headers=params.get("headers", ""),
                       path=params.get("path"), payload=params.get("payload"))
    if action == "fetch":
        return fetch(params["url"])
    if action == "hold":
        held = []
        results = []
        for _ in range(params["count"]):
            raw = socket.create_connection(PROXY, timeout=8)
            raw.sendall(f"CONNECT {params['target']} HTTP/1.1\r\n\r\n".encode())
            results.append(raw.recv(64).split(b"\r\n", 1)[0].decode(errors="replace"))
            held.append(raw)
        for raw in held:
            raw.close()
        return results
    if action == "open_idle":
        raw = socket.create_connection(PROXY, timeout=8)
        raw.sendall(f"CONNECT {params['target']} HTTP/1.1\r\n\r\n".encode())
        IDLE.append(raw)
        return raw.recv(64).split(b"\r\n", 1)[0].decode(errors="replace")
    if action == "check_idle":
        raw = IDLE.pop()
        raw.settimeout(2)
        try:
            return {"closed": raw.recv(1) == b""}
        except socket.timeout:
            return {"closed": False}
        except OSError:
            return {"closed": True}
    raise ValueError("unknown action")


for line in sys.stdin:
    request = json.loads(line)
    if "id" not in request:
        continue
    try:
        reply = {"jsonrpc": "2.0", "id": request["id"], "result": handle(request)}
    except Exception as error:  # report the probe failure to the test, never crash the worker
        reply = {"jsonrpc": "2.0", "id": request["id"], "error": {"code": -32000, "message": type(error).__name__ + ": " + str(error)[:200]}}
    sys.stdout.write(json.dumps(reply, default=lambda value: value.decode(errors="replace") if isinstance(value, bytes) else str(value)) + "\n")
    sys.stdout.flush()
