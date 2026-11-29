"""Fixed, bounded probes for a disposable, hardened stdio worker."""
import errno
import json
import os
from pathlib import Path
import signal
import socket
import stat
import subprocess
import sys
import time
import traceback


WORK = Path("/work")
CGROUP = Path("/sys/fs/cgroup")
SOCKET_DENIED = {errno.EPERM, errno.ENOSYS}
daemon = None


def event(file, key):
    return int(dict(line.split() for line in (CGROUP / file).read_text().splitlines())[key])


def denied(action, expected):
    try:
        action()
    except OSError as error:
        return error.errno in expected
    return False


def connect_error(host, port):
    try:
        with socket.create_connection((host, port), timeout=1):
            return None
    except OSError as error:
        return error.errno


def boundaries(params):
    status = dict(line.split(":", 1) for line in Path("/proc/self/status").read_text().splitlines())
    helper = Path("/opt/effective-uid")
    assert helper.stat().st_uid == 0 and helper.stat().st_mode & stat.S_ISUID
    assert os.getuid() == os.geteuid() == int(subprocess.check_output([helper])) == 65534
    assert denied(lambda: os.setuid(0), {errno.EPERM})
    assert status["NoNewPrivs"].strip() == "1"
    assert int(status["CapEff"].strip(), 16) == 0
    assert status["Seccomp"].strip() == "2"
    assert os.getpid() == 1 and os.getppid() == 0
    inaccessible = {errno.ENOENT, errno.EACCES, errno.EPERM, errno.ESRCH}
    for parent in (0, params["bridgePid"], params["runnerPid"]):
        for file in ("environ", "cmdline", "mem"):
            assert denied(Path(f"/proc/{parent}/{file}").read_bytes, inaccessible)
    for file in params["credentialPaths"]:
        assert denied(Path(file).read_bytes, inaccessible)
    for path in ("/run/keplura-stdio", "/var/run/docker.sock", "/run/podman/podman.sock"):
        assert not Path(path).exists()
    assert sorted(os.listdir("/sys/class/net")) == ["lo"]
    assert denied(lambda: socket.socket(socket.AF_INET, socket.SOCK_STREAM).close(), SOCKET_DENIED)
    assert denied(lambda: socket.socket(socket.AF_UNIX, socket.SOCK_STREAM).close(), SOCKET_DENIED)
    assert denied(lambda: socket.getaddrinfo("example.com", 443),
                  {socket.EAI_AGAIN, socket.EAI_NONAME, socket.EAI_SYSTEM})
    for path in ("/probe", "/tmp/probe", "/var/tmp/probe", "/dev/shm/probe"):
        assert denied(lambda: Path(path).write_text("probe"), {errno.EROFS, errno.EACCES, errno.ENOENT})
    (WORK / "writable").write_text("probe")
    return {
        "environment": dict(os.environ), "argv": sys.argv, "uid": os.geteuid(),
        "networkErrors": {label: connect_error(*address) for label, address in params["destinations"].items()},
        "limits": {name: (CGROUP / name).read_text().strip() for name in
                   ("memory.max", "memory.swap.max", "pids.max", "cpu.max")},
    }


def start_daemon():
    global daemon
    read_fd, write_fd = os.pipe()
    first = os.fork()
    if first == 0:
        os.close(read_fd)
        os.setsid()
        if os.fork() == 0:
            os.write(write_fd, str(os.getpid()).encode())
            os.close(write_fd)
            time.sleep(70)
        os._exit(0)
    os.close(write_fd)
    daemon = int(os.read(read_fd, 16))
    os.close(read_fd)
    os.waitpid(first, 0)
    assert Path(f"/proc/{daemon}").exists()
    return daemon


def pid_pressure():
    before = event("pids.events", "max")
    children = []
    try:
        # The worker stays the only process creating children. The cap also bounds the negative control.
        for _ in range(65):
            try:
                pid = os.fork()
            except BlockingIOError as error:
                assert error.errno == errno.EAGAIN
                break
            if pid == 0:
                time.sleep(10)
                os._exit(0)
            children.append(pid)
        assert 0 < len(children) < 65 and event("pids.events", "max") > before
        return len(children)
    finally:
        for pid in children:
            os.kill(pid, signal.SIGTERM)
            os.waitpid(pid, 0)


def memory_pressure():
    before = event("memory.events", "oom_kill")
    child = os.fork()
    if child == 0:
        Path("/proc/self/oom_score_adj").write_text("1000")
        blocks = []
        for _ in range(290):
            block = bytearray(1 << 20)
            for page in range(0, len(block), 4096):
                block[page] = 1
            blocks.append(block)
        os._exit(0)
    _, status = os.waitpid(child, 0)
    assert os.WIFSIGNALED(status) and os.WTERMSIG(status) == signal.SIGKILL
    assert event("memory.events", "oom_kill") > before
    return "oom_kill"


def disk_pressure():
    written = 0
    # Separate files reach the tmpfs cap before any single file reaches its rlimit.
    for index in range(9):
        with (WORK / f"full-{index}").open("wb", buffering=0) as file:
            try:
                written += file.write(bytes(1 << 20))
            except OSError as error:
                assert error.errno == errno.ENOSPC
                break
    else:
        raise AssertionError("tmpfs accepted more than 8 MiB")
    assert written == 8 * (1 << 20)
    return written


def dispatch(method, params):
    if method == "initialize":
        return {"protocolVersion": "2025-06-18", "capabilities": {}, "serverInfo": {"name": "probe", "version": "1"}}
    if method == "boundaries":
        return boundaries(params)
    if method == "mark":
        (WORK / "session-marker").write_text("private")
        return os.readlink("/proc/self/ns/pid")
    if method == "isolate":
        other = params["hostPid"]
        assert not (WORK / "session-marker").exists()
        assert not Path(f"/proc/{other}").exists()
        assert denied(lambda: os.kill(other, signal.SIGTERM), {errno.ESRCH})
        assert denied(lambda: Path(f"/proc/{other}/root/work/session-marker").write_text("other"),
                      {errno.ENOENT, errno.ESRCH})
        assert not Path("/proc/1/root/work/session-marker").exists()
        return os.readlink("/proc/self/ns/pid")
    if method == "daemon":
        return start_daemon()
    if method == "pids":
        return pid_pressure()
    if method == "memory":
        return memory_pressure()
    if method == "disk":
        return disk_pressure()
    if method == "echo":
        print(params.get("stderr", ""), file=sys.stderr, flush=True)
        return {"params": params, "argv": sys.argv, "environment": dict(os.environ)}
    return "alive"


for line in sys.stdin:
    request = json.loads(line)
    method = request["method"]
    if method == "hang":
        time.sleep(65)
        continue
    if method == "output":
        for _ in range(256):
            sys.stdout.write("x" * (1 << 16))
        sys.stdout.flush()
        continue
    if method == "invalid":
        print("invalid JSON", flush=True)
        continue
    if "id" in request:
        response_id = -1 if method == "mismatched" else request["id"]
        response = {"jsonrpc": "2.0", "id": response_id}
        try:
            response["result"] = dispatch(method, request.get("params", {}))
        except (AssertionError, OSError) as error:
            response["error"] = {"code": -32000, "message": type(error).__name__,
                                 "data": traceback.extract_tb(error.__traceback__)[-1].lineno}
        print(json.dumps(response), flush=True)

if daemon is not None:
    # Keep the container observable if its attaching process dies before the runner reaps it.
    time.sleep(65)
