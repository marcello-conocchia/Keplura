"""TU-07e2 fixed command program of the keplura-terminal image.

Started only by the terminal service as a short `podman exec` with `python3 -I -S` (no user site, no environment
influence). `run` hands the command to a detached watcher (setsid + double fork, all inherited descriptors closed) and
returns, so no exec session and no host-side conmon stays behind per command. The watcher runs `/bin/bash -lc` as its
child, under the container's init, inside the container's cgroup. Output goes to a size-capped file on the
container's tmpfs; reading, decoding and dropping a flood happen here, never in the service.

Everything here runs as the unprivileged container user. A command can tamper with these files: that only affects its
own environment. Hard limits come from the cgroup (pids, memory) and from the service.

Requests arrive as one JSON object on stdin; the answer is one JSON object on stdout.
"""
import json
import os
import secrets
import select
import shutil
import signal
import sys
import time

BASE = "/run/keplura/proc"
HOME = "/home/user"
HEAD = 8000
TAIL = 8000
CAP_BYTES = 16 * 1024 * 1024
MAX_RUNNING = 8
MAX_ENTRIES = 16
FINISHED_TTL = 600
MAX_AGE = 3600
MAX_COMMAND = 8000


def fail(code):
    sys.stdout.write(json.dumps({"error": code}))
    sys.stdout.flush()
    sys.exit(2)


def read_json(path):
    try:
        with open(path, "r", encoding="utf-8") as handle:
            return json.load(handle)
    except (OSError, ValueError):
        return None


def write_json(path, data):
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as handle:
        json.dump(data, handle)
    os.replace(tmp, path)


def entry_dir(process_id):
    return os.path.join(BASE, process_id)


def valid_id(value):
    return isinstance(value, str) and len(value) == 16 and all(c in "0123456789abcdef" for c in value)


def entries():
    try:
        names = os.listdir(BASE)
    except FileNotFoundError:
        return []
    out = []
    for name in names:
        if not valid_id(name):
            continue
        meta = read_json(os.path.join(BASE, name, "meta.json"))
        if isinstance(meta, dict):
            out.append((name, meta))
    return out


def alive(meta):
    if meta.get("status") != "running":
        return False
    pid = meta.get("watcher")
    if not isinstance(pid, int):
        # Created by `run`, watcher not yet recorded: counts as running for a short start window.
        return time.time() - (meta.get("startedAt") or 0) < 10
    try:
        os.kill(pid, 0)
        return True
    except OSError:
        return False


def prune():
    now = time.time()
    finished = []
    for name, meta in entries():
        if alive(meta):
            continue
        done_at = meta.get("finishedAt") or meta.get("startedAt") or 0
        seen_at = meta.get("finalSeenAt")
        if (seen_at and now - seen_at > FINISHED_TTL) or now - done_at > MAX_AGE:
            shutil.rmtree(entry_dir(name), ignore_errors=True)
        else:
            finished.append((done_at, name))
    finished.sort()
    while len(entries()) >= MAX_ENTRIES and finished:
        shutil.rmtree(entry_dir(finished.pop(0)[1]), ignore_errors=True)


def watcher(directory, command):
    """Runs in the detached grandchild. Never returns."""
    out_path = os.path.join(directory, "out.log")
    meta_path = os.path.join(directory, "meta.json")
    read_end, write_end = os.pipe()
    child = os.fork()
    if child == 0:
        os.close(read_end)
        null = os.open("/dev/null", os.O_RDONLY)
        os.dup2(null, 0)
        os.dup2(write_end, 1)
        os.dup2(write_end, 2)
        os.closerange(3, 65536)
        os.chdir(HOME)
        signal.signal(signal.SIGPIPE, signal.SIG_DFL)
        os.execv("/bin/bash", ["bash", "-lc", command])
    os.close(write_end)
    meta = {"status": "running", "watcher": os.getpid(), "startedAt": time.time(), "dropped": 0}
    write_json(meta_path, meta)
    written = 0
    exit_code = None
    with open(out_path, "ab", buffering=0) as out:
        open_pipe = True
        drain_until = None
        while open_pipe:
            ready, _, _ = select.select([read_end], [], [], 0.5)
            if ready:
                chunk = os.read(read_end, 65536)
                if not chunk:
                    open_pipe = False
                else:
                    room = CAP_BYTES - written
                    if room > 0:
                        part = chunk[:room]
                        try:
                            out.write(part)
                            written += len(part)
                        except OSError:
                            meta["dropped"] += len(part)
                    meta["dropped"] += max(0, len(chunk) - max(room, 0))
            if exit_code is None:
                pid, status = os.waitpid(child, os.WNOHANG)
                if pid == child:
                    exit_code = os.waitstatus_to_exitcode(status)
                    if exit_code < 0:
                        exit_code = 128 - exit_code
                    drain_until = time.time() + 1.0
            if drain_until is not None and time.time() > drain_until:
                break
    os.close(read_end)
    if exit_code is None:
        _, status = os.waitpid(child, 0)
        exit_code = os.waitstatus_to_exitcode(status)
        if exit_code < 0:
            exit_code = 128 - exit_code
    meta.update({"status": "finished", "exitCode": exit_code, "finishedAt": time.time()})
    write_json(meta_path, meta)
    os._exit(0)


def detach(directory, command):
    first = os.fork()
    if first == 0:
        os.setsid()
        second = os.fork()
        if second == 0:
            try:
                null = os.open("/dev/null", os.O_RDWR)
                for fd in (0, 1, 2):
                    os.dup2(null, fd)
                os.closerange(3, 65536)
                watcher(directory, command)
            finally:
                os._exit(1)
        os._exit(0)
    os.waitpid(first, 0)


def decode(data):
    return data.decode("utf-8", errors="replace")


def snapshot(process_id):
    directory = entry_dir(process_id)
    meta = read_json(os.path.join(directory, "meta.json"))
    if not isinstance(meta, dict):
        fail("unknown-process")
    out_path = os.path.join(directory, "out.log")
    delivered_path = os.path.join(directory, "delivered")
    try:
        with open(delivered_path, "r", encoding="ascii") as handle:
            offset = int(handle.read().strip() or "0")
    except (OSError, ValueError):
        offset = 0
    try:
        size = os.path.getsize(out_path)
    except OSError:
        size = 0
    remaining = max(0, size - offset)
    text = ""
    if remaining:
        with open(out_path, "rb") as handle:
            if remaining <= 64 * 1024:
                handle.seek(offset)
                full = decode(handle.read(remaining))
                if len(full) <= HEAD + TAIL:
                    text = full
                else:
                    text = full[:HEAD] + "\n[… %d Zeichen ausgelassen …]\n" % (len(full) - HEAD - TAIL) + full[-TAIL:]
            else:
                handle.seek(offset)
                head = decode(handle.read(32 * 1024))[:HEAD]
                handle.seek(size - 32 * 1024)
                tail = decode(handle.read(32 * 1024))[-TAIL:]
                text = head + "\n[… etwa %d Bytes ausgelassen …]\n" % (remaining - 64 * 1024) + tail
    with open(delivered_path + ".tmp", "w", encoding="ascii") as handle:
        handle.write(str(size))
    os.replace(delivered_path + ".tmp", delivered_path)
    finished = meta.get("status") == "finished"
    dropped = meta.get("dropped") or 0
    if finished and not meta.get("finalSeenAt"):
        meta["finalSeenAt"] = time.time()
        write_json(os.path.join(directory, "meta.json"), meta)
    if dropped:
        text += "\n[Ausgabe über %d MiB verworfen: %d Bytes]" % (CAP_BYTES // (1024 * 1024), dropped)
    return {
        "processId": process_id,
        "status": "finished" if finished else "running",
        "exitCode": meta.get("exitCode") if finished else None,
        "output": text,
    }


def wait_for(process_id, seconds):
    deadline = time.time() + seconds
    while time.time() < deadline:
        meta = read_json(os.path.join(entry_dir(process_id), "meta.json"))
        if not isinstance(meta, dict) or meta.get("status") == "finished":
            return
        time.sleep(0.1)


def wait_seconds(request):
    value = request.get("wait", 0)
    if not isinstance(value, int) or isinstance(value, bool) or value < 0 or value > 60:
        fail("invalid-request")
    return value


def run(request):
    command = request.get("command")
    if not isinstance(command, str) or not command.strip() or len(command) > MAX_COMMAND or "\x00" in command:
        fail("invalid-request")
    wait = wait_seconds(request)
    os.makedirs(BASE, mode=0o700, exist_ok=True)
    prune()
    current = entries()
    if sum(1 for _, meta in current if alive(meta)) >= MAX_RUNNING:
        fail("too-many-processes")
    if len(current) >= MAX_ENTRIES:
        fail("too-many-processes")
    process_id = secrets.token_hex(8)
    directory = entry_dir(process_id)
    os.mkdir(directory, 0o700)
    write_json(os.path.join(directory, "meta.json"), {"status": "running", "startedAt": time.time(), "dropped": 0})
    detach(directory, command)
    wait_for(process_id, wait)
    return snapshot(process_id)


def status(request):
    process_id = request.get("processId")
    if not valid_id(process_id):
        fail("invalid-request")
    wait = wait_seconds(request)
    if not os.path.isdir(entry_dir(process_id)):
        fail("unknown-process")
    wait_for(process_id, wait)
    return snapshot(process_id)


def main():
    if len(sys.argv) != 2 or sys.argv[1] not in ("run", "status"):
        fail("invalid-request")
    raw = sys.stdin.buffer.read(64 * 1024 + 1)
    if len(raw) > 64 * 1024:
        fail("invalid-request")
    try:
        request = json.loads(raw.decode("utf-8"))
    except (UnicodeDecodeError, ValueError):
        fail("invalid-request")
    if not isinstance(request, dict):
        fail("invalid-request")
    answer = run(request) if sys.argv[1] == "run" else status(request)
    sys.stdout.write(json.dumps(answer))
    sys.stdout.flush()


if __name__ == "__main__":
    main()
