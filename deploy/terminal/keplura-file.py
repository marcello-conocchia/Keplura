"""TU-07e2 fixed file program of the keplura-terminal image (T11).

Started only by the terminal service as a short `podman exec` with `python3 -I -S`. Every path is resolved below
/home/user component by component, relative to an open directory descriptor, with O_NOFOLLOW: no `..`, no symlink in
any component, no absolute path outside the home. The type is checked on the opened descriptor; special files and
oversized data are refused. Writes below `uploads` are refused (the mount is read-only as well).

Request: one JSON object on stdin. Answer: one JSON object on stdout; `export` writes one JSON header line followed by
the raw file bytes.
"""
import json
import os
import stat
import sys

ROOT = "/home/user"
MAX_PATH = 4096
MAX_CONTENT = 200_000
MAX_EXPORT = 10 * 1024 * 1024
MAX_LIST = 500
MAX_READ_CHARS = 16_000
MAX_READ_LINES = 2000
DIR_FLAGS = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | os.O_CLOEXEC


def fail(code):
    sys.stdout.write(json.dumps({"error": code}))
    sys.stdout.flush()
    sys.exit(2)


def parts_of(path):
    if not isinstance(path, str) or len(path) > MAX_PATH or "\x00" in path:
        fail("invalid-path")
    rel = path
    if rel.startswith("/"):
        if rel == ROOT or rel == ROOT + "/":
            rel = ""
        elif rel.startswith(ROOT + "/"):
            rel = rel[len(ROOT) + 1:]
        else:
            fail("outside-home")
    parts = [p for p in rel.split("/") if p not in ("", ".")]
    if any(p == ".." for p in parts):
        fail("invalid-path")
    return parts


def open_dir(parts, create=False):
    fd = os.open(ROOT, DIR_FLAGS)
    for part in parts:
        try:
            nfd = os.open(part, DIR_FLAGS, dir_fd=fd)
        except FileNotFoundError:
            if not create:
                os.close(fd)
                fail("not-found")
            try:
                os.mkdir(part, 0o755, dir_fd=fd)
                nfd = os.open(part, DIR_FLAGS, dir_fd=fd)
            except OSError:
                os.close(fd)
                fail("not-writable")
        except (NotADirectoryError, OSError):
            # ELOOP for a symlink with O_NOFOLLOW, ENOTDIR for a file in the middle of the path.
            os.close(fd)
            fail("invalid-path")
        os.close(fd)
        fd = nfd
    return fd


def open_file(parts):
    if not parts:
        fail("invalid-path")
    parent = open_dir(parts[:-1])
    try:
        fd = os.open(parts[-1], os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC, dir_fd=parent)
    except FileNotFoundError:
        fail("not-found")
    except OSError:
        fail("invalid-path")
    finally:
        os.close(parent)
    info = os.fstat(fd)
    if not stat.S_ISREG(info.st_mode):
        os.close(fd)
        fail("not-regular")
    return fd, info


def list_files(request):
    parts = parts_of(request.get("path", ""))
    fd = open_dir(parts)
    try:
        names = sorted(os.listdir(fd))
        out = []
        for name in names[:MAX_LIST]:
            try:
                info = os.stat(name, dir_fd=fd, follow_symlinks=False)
            except OSError:
                continue
            mode = info.st_mode
            kind = "dir" if stat.S_ISDIR(mode) else "file" if stat.S_ISREG(mode) else "link" if stat.S_ISLNK(mode) else "other"
            out.append({"name": name, "type": kind, "size": info.st_size if kind == "file" else None})
        return {"path": "/".join([ROOT] + parts), "entries": out, "more": len(names) > MAX_LIST}
    finally:
        os.close(fd)


def read_file(request):
    parts = parts_of(request.get("path"))
    offset = request.get("offset", 0)
    limit = request.get("limit", 400)
    for value, upper in ((offset, 10_000_000), (limit, MAX_READ_LINES)):
        if not isinstance(value, int) or isinstance(value, bool) or value < 0 or value > upper:
            fail("invalid-request")
    if limit == 0:
        fail("invalid-request")
    fd, _ = open_file(parts)
    with os.fdopen(fd, "rb") as handle:
        if b"\x00" in handle.read(8192):
            fail("binary")
        handle.seek(0)
        lines = []
        chars = 0
        more = False
        for number, raw in enumerate(handle):
            if number < offset:
                continue
            if len(lines) >= limit:
                more = True
                break
            line = raw.decode("utf-8", errors="replace")
            if chars + len(line) > MAX_READ_CHARS:
                if not lines:
                    # A single line longer than the limit: return its start, so the next offset moves past it.
                    lines.append(line[:MAX_READ_CHARS] + "\n[Zeile gekürzt]\n")
                    chars = MAX_READ_CHARS
                more = True
                break
            lines.append(line)
            chars += len(line)
    return {"path": "/".join([ROOT] + parts), "offset": offset, "lines": len(lines), "more": more, "text": "".join(lines)}


def write_file(request):
    parts = parts_of(request.get("path"))
    content = request.get("content")
    if not isinstance(content, str) or len(content) > MAX_CONTENT:
        fail("invalid-request")
    if not parts or parts[0] == "uploads":
        fail("read-only")
    parent = open_dir(parts[:-1], create=True)
    try:
        fd = os.open(parts[-1], os.O_WRONLY | os.O_CREAT | os.O_TRUNC | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC,
                     0o644, dir_fd=parent)
    except OSError:
        fail("not-writable")
    finally:
        os.close(parent)
    info = os.fstat(fd)
    if not stat.S_ISREG(info.st_mode):
        os.close(fd)
        fail("not-regular")
    data = content.encode("utf-8", errors="replace")
    try:
        with os.fdopen(fd, "wb") as handle:
            handle.write(data)
    except OSError:
        fail("no-space")
    return {"path": "/".join([ROOT] + parts), "bytes": len(data)}


def export_file(request):
    parts = parts_of(request.get("path"))
    fd, info = open_file(parts)
    if info.st_size > MAX_EXPORT:
        os.close(fd)
        fail("too-large")
    with os.fdopen(fd, "rb") as handle:
        data = handle.read(MAX_EXPORT + 1)
    if len(data) > MAX_EXPORT:
        fail("too-large")
    header = json.dumps({"name": parts[-1], "size": len(data)}).encode("utf-8") + b"\n"
    sys.stdout.buffer.write(header)
    sys.stdout.buffer.write(data)
    sys.stdout.flush()


def main():
    ops = {"list": list_files, "read": read_file, "write": write_file, "export": export_file}
    if len(sys.argv) != 2 or sys.argv[1] not in ops:
        fail("invalid-request")
    raw = sys.stdin.buffer.read(1_400_000 + 1)
    if len(raw) > 1_400_000:
        fail("invalid-request")
    try:
        request = json.loads(raw.decode("utf-8"))
    except (UnicodeDecodeError, ValueError):
        fail("invalid-request")
    if not isinstance(request, dict):
        fail("invalid-request")
    answer = ops[sys.argv[1]](request)
    if answer is not None:
        sys.stdout.write(json.dumps(answer))
        sys.stdout.flush()


if __name__ == "__main__":
    main()
