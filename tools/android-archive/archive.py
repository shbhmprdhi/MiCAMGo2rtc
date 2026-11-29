"""Read-only incremental SMB camera archive for Android/Termux (Python 3)."""
import argparse
import getpass
import ipaddress
import os
from pathlib import Path
import socket
import tempfile
import time

VIDEO = {".mp4", ".mkv", ".avi", ".mov"}
PRIVATE = tuple(ipaddress.ip_network(n) for n in
                ("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16"))
MIN_FREE = 1024**3

def local_ip(value):
    addr = ipaddress.IPv4Address(value)
    if not any(addr in network for network in PRIVATE):
        raise ValueError("Use a private LAN IPv4 address.")
    return str(addr)

def safe_name(name):
    return (bool(name) and name not in (".", "..") and
            not any(c in name for c in "/\\:\x00") and
            not any(ord(c) < 32 for c in name))

def destination(root, parts):
    current = root
    for part in parts:
        if not safe_name(part):
            raise ValueError("Unsafe filename.")
        current = current / part
        if current.is_symlink():
            raise ValueError("Symlink not allowed.")
    return current

def signature(info):
    return int(info.file_size), int(info.last_write_time)

def save_clip(conn, share, remote, target, initial, now, settle=300):
    size, modified = signature(initial)
    if size <= 0 or modified <= 0 or now - modified < settle:
        return "pending"
    if target.exists():
        if (target.is_file() and target.stat().st_size == size
                and abs(target.stat().st_mtime - modified) < 2):
            return "existing"
        return "conflict"
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.is_symlink():
        return "conflict"
    import shutil
    if shutil.disk_usage(target.parent).free < size + MIN_FREE:
        return "low_space"
    fd, temp = tempfile.mkstemp(prefix=".micam-", suffix=".part", dir=target.parent)
    try:
        with os.fdopen(fd, "wb") as out:
            _, received = conn.retrieveFile(share, remote, out, timeout=60)
            out.flush()
            os.fsync(out.fileno())
        if received != size or os.stat(temp).st_size != size:
            return "incomplete"
        if signature(conn.getAttributes(share, remote, timeout=30)) != (size, modified):
            return "changed"
        os.utime(temp, (modified, modified))
        # The archive lock prevents concurrent runs by this tool. Never intentionally
        # replace existing clips; do not let another writer modify this directory.
        if target.exists() or target.is_symlink():
            return "conflict"
        os.replace(temp, target)
        return "copied"
    finally:
        if os.path.exists(temp):
            os.unlink(temp)

def sync(conn, share, remote_root, root, settle=300):
    counts = {}
    now = time.time()
    pending = [(remote_root, ())]
    while pending:
        folder, parts = pending.pop()
        if len(parts) > 32:
            raise ValueError("Remote directory depth exceeded.")
        entries = conn.listPath(share, folder, timeout=30)
        for entry in entries:
            name = entry.filename
            if not safe_name(name):
                continue
            remote = folder.rstrip("/") + "/" + name
            path = parts + (name,)
            if entry.isDirectory:
                pending.append((remote, path))
                continue
            if Path(name).suffix.lower() not in VIDEO:
                continue
            try:
                result = save_clip(conn, share, remote, destination(root, path),
                                   entry, now, settle)
            except (OSError, ValueError):
                result = "error"
            counts[result] = counts.get(result, 0) + 1
            if result == "low_space":
                return counts
    return counts

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    sub.add_parser("probe-port", help="Check whether this Android process can bind TCP 445 on loopback.")
    p = sub.add_parser("sync", help="Copy completed videos from your existing SMB share.")
    p.add_argument("--host", required=True, type=local_ip)
    p.add_argument("--server-name", required=True, help="SMB server computer name")
    p.add_argument("--share", required=True)
    p.add_argument("--remote", default="/")
    p.add_argument("--dest", required=True, type=Path)
    p.add_argument("--user", required=True)
    p.add_argument("--domain", default="")
    p.add_argument("--settle", type=int, default=300)
    args = parser.parse_args()
    if args.command == "probe-port":
        try:
            with socket.socket() as sock:
                sock.bind(("127.0.0.1", 445))
            print("TCP 445 bind succeeded; LAN reachability and camera SMB compatibility still unverified.")
            return 0
        except OSError as exc:
            print("TCP 445 bind failed (errno %s); no server started." % exc.errno)
            return 1
    if args.settle < 60 or not safe_name(args.share):
        parser.error("Use a share name and settle time of at least 60 seconds.")
    if any(not safe_name(s) for s in args.remote.strip("/").split("/") if s):
        parser.error("Invalid remote path.")
    # Import only for SMB sync, not the port probe or offline tests.
    from smb.SMBConnection import SMBConnection
    import fcntl
    root = args.dest.expanduser().resolve()
    root.mkdir(parents=True, exist_ok=True)
    lock = root / ".micam-archive.lock"
    with lock.open("a") as handle:
        try:
            fcntl.flock(handle, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:
            print("Another sync is running or destination does not support locking.")
            return 1
        password = getpass.getpass("SMB password: ")
        conn = SMBConnection(args.user, password, "micam-archive", args.server_name,
                             domain=args.domain, use_ntlm_v2=True, is_direct_tcp=True)
        try:
            if not conn.connect(args.host, 445, timeout=15):
                print("SMB authentication failed.")
                return 1
            if not conn.isUsingSMB2:
                print("Legacy SMB1 is not supported by this importer.")
                return 1
            result = sync(conn, args.share, "/" + args.remote.strip("/"), root, args.settle)
            print("Archive result:", result)
            return int(any(result.get(k) for k in ("error","conflict","changed","incomplete","low_space")))
        except Exception:
            # Do not print exception text: it can contain private paths or server data.
            print("Sync stopped (network, authentication, or file error). Completed clips retained; retry later.")
            return 1
        finally:
            conn.close()

if __name__ == "__main__":
    raise SystemExit(main())
