"""Fail-closed local bind checks; never creates a storage directory.

Relative bind sources use the FIRST Compose file's directory (repository root).
The operator must declare dedicated allowed/protected roots. No remote daemon is
supported: a host-created nonce must be readable through the actual UID mount.
"""
from dataclasses import dataclass
import argparse
import os
from pathlib import Path
import stat
import subprocess
import sys
import uuid


class StorageError(RuntimeError):
    pass


def fail(item, path, reason, remedy="Check the dedicated existing directory and permissions"):
    raise StorageError(f"{item}: {path}: {reason}; remedy: {remedy}")


def overlaps(a, b):
    return a == b or a in b.parents or b in a.parents


def directory_chain(path):
    """lstat every ancestor, rejecting symlinks and Windows reparse points."""
    result = []
    for part in [*reversed(path.parents), path]:
        try:
            info = part.lstat()
        except OSError:
            fail("existence", part, "Cannot inspect existing directory; no mkdir is performed")
        if stat.S_ISLNK(info.st_mode) or getattr(info, "st_file_attributes", 0) & 0x400:
            fail("symlink", part, "Links/reparse points are not permitted")
        if not stat.S_ISDIR(info.st_mode):
            fail("type", part, "Expected directory")
        result.append((str(part), info.st_dev, info.st_ino))
    return tuple(result)


def absolute(raw, base):
    if not raw or not raw.strip():
        fail("path", "<unset>", "Missing path")
    p = Path(raw)
    # No resolve(): it would hide an intermediate symlink before lstat.
    if ".." in p.parts:
        fail("traversal", p, "Parent traversal is refused; provide a canonical path")
    return Path(os.path.abspath(p if p.is_absolute() else base / p))


@dataclass(frozen=True)
class CheckedStorage:
    path: Path
    allowed: Path
    protected: tuple
    identity: tuple

    def recheck(self):
        if directory_chain(self.path) != self.identity:
            fail("identity", self.path, "Directory/ancestor changed after inspection")
        directory_chain(self.allowed)
        for item in self.protected:
            if overlaps(self.path, item):
                fail("protected", self.path, "Overlaps a protected directory")


def inspect_storage(raw, *, allowed_root, project_root, protected_roots):
    base = Path(project_root).absolute()
    if not allowed_root or not Path(allowed_root).is_absolute():
        fail("allowed-root", "<unset>", "An explicit absolute allowed root is required")
    allowed = absolute(allowed_root, base)
    directory_chain(allowed)
    if not protected_roots:
        fail("protected-root", "<unset>", "Declare backup/development protection roots explicitly")
    protected = tuple(absolute(str(p), base) for p in [base, *protected_roots])
    for item in protected:
        directory_chain(item)
    # Broad roots containing the repository or a declared backup/DB are ambiguous.
    if any(overlaps(allowed, p) for p in protected):
        fail("allowed-root", allowed, "Must be dedicated and disjoint from protected roots")
    path = absolute(raw, base)
    if path == allowed or allowed not in path.parents:
        fail("containment", path, "Must be a child of the dedicated allowed root")
    if any(overlaps(path, p) for p in protected):
        fail("protected", path, "Overlaps repository, DB, cache or backup path")
    for ancestor in [path, *path.parents]:
        if (ancestor / ".git").exists():
            fail("protected", path, "Storage is inside a Git worktree")
    identity = directory_chain(path)
    return CheckedStorage(path, allowed, protected, identity)


def uid_probe(checked, image, runner=subprocess.run):
    """Fresh network-none local-image probe; no existing container is used.

    Operator write access is also required for the exclusive host nonce. This
    detects a remote/mismapped daemon rather than trusting its UID output alone.
    """
    checked.recheck()
    if os.name != "posix":
        fail("UID", checked.path, "Run this launch path in Linux/WSL, not Windows Python")
    if any(k in os.environ for k in ("DOCKER_HOST", "DOCKER_CONTEXT")):
        fail("daemon", checked.path, "Unset remote Docker selectors")
    try:
        context = runner(["docker", "context", "inspect", "--format", "{{.Endpoints.docker.Host}}"],
                         capture_output=True, text=True, timeout=10, check=False)
    except (OSError, subprocess.SubprocessError):
        fail("daemon", checked.path, "Cannot verify local Docker context; no launch")
    if context.returncode or context.stdout.strip() != "unix:///var/run/docker.sock":
        fail("daemon", checked.path, "Only the local Linux/WSL Unix-socket context is supported")
    if any(c in str(checked.path) for c in (",", "\n", "\r")):
        fail("mount", checked.path, "Docker --mount cannot safely encode this path")
    name = ".ax-pdf-preflight-" + uuid.uuid4().hex
    marker = checked.path / name
    nonce = uuid.uuid4().hex
    identity = None
    primary = None
    try:
        # Never follow a pre-existing entry and never overwrite another file.
        fd = os.open(marker, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0), 0o644)
        try:
            os.fchmod(fd, 0o644)
            identity = os.fstat(fd)
            os.write(fd, nonce.encode("ascii"))
        finally:
            os.close(fd)
        checked.recheck()
        script = '''test "$(id -u):$(id -g)" = 10001:10001
p="/data/documents/$1"
test "$(cat "$p")" = "$2"
q="${p}.uid"
# mkdir is exclusive. Install cleanup only after this process owns the directory.
mkdir -m 700 -- "$q"
trap 'rm -f -- "$q/probe"; rmdir -- "$q"' EXIT
umask 077
printf x > "$q/probe"
test "$(cat "$q/probe")" = x
printf y >> "$q/probe"
test "$(cat "$q/probe")" = xy
'''
        command = ["docker", "run", "--rm", "--pull=never", "--network=none",
                   "--read-only", "--memory=64m", "--cpus=0.25", "--pids-limit=32", "--cap-drop=ALL", "--security-opt=no-new-privileges",
                   "--user=10001:10001", "--label=ax.pdf-preflight=true",
                   "--name=ax-pdf-preflight-" + uuid.uuid4().hex,
                   "--mount", f"type=bind,source={checked.path},target=/data/documents",
                   "--entrypoint=/bin/sh", image, "-ec", script, "probe", name, nonce]
        result = runner(command, capture_output=True, text=True, timeout=30, check=False)
        if result.returncode:
            fail("UID", checked.path, "UID 10001:10001 read/write probe failed; no Compose launch",
                 "Prepare UID/GID permissions and a trusted local API image with /bin/sh; do not chmod 777")
        if marker.read_text(encoding="ascii") != nonce:
            fail("mount", checked.path, "Host nonce mismatch")
        checked.recheck()
    except StorageError as exc:
        primary = exc
        raise
    except (OSError, subprocess.SubprocessError) as exc:
        primary = exc
        fail("UID", checked.path, f"Cannot establish access ({type(exc).__name__}); no Compose launch")
    finally:
        if identity is not None:
            try:
                checked.recheck()
                current = marker.lstat()
                if (current.st_dev, current.st_ino) != (identity.st_dev, identity.st_ino):
                    fail("probe-cleanup", marker, "Nonce identity changed; refusing deletion")
                marker.unlink()
            except (OSError, StorageError):
                # Preserve the primary access error; report cleanup separately.
                if primary is None:
                    fail("probe-cleanup", marker, "Cannot safely remove own nonce; no launch")
                print("probe-cleanup: cannot remove own nonce; primary failure preserved", file=sys.stderr)



def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--path", default=os.environ.get("API_DOCUMENTS_HOST_DIR"))
    parser.add_argument("--allowed-root", required=True)
    parser.add_argument("--protected-root", action="append", required=True)
    parser.add_argument("--image", required=True)
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[2]
    try:
        checked = inspect_storage(args.path, allowed_root=args.allowed_root,
                                  project_root=root, protected_roots=args.protected_root)
        uid_probe(checked, args.image)
        print("PDF storage preflight passed: UID/GID 10001:10001")
        return 0
    except StorageError as exc:
        print(str(exc), file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
