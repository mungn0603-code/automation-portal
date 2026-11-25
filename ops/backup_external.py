"""F19-3B encrypted packages. No operational storage adapter is enabled."""
import argparse
import contextlib
import contextvars
import datetime as dt
import gzip
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import re
import stat
import tarfile
import time
import uuid
import sys

_spec = importlib.util.spec_from_file_location("f19_external_core", Path(__file__).with_name("backup.py"))
b = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(b)
pg = b.pg
CHUNK = 1024 * 1024
KINDS = ("db", "pdf")
KEYS = {"scratch_root", "external_root", "store_id", "documents_dir", "database_dir",
        "recipients_file", "age_binary", "age_sha256", "compression", "reserve_bytes",
        "stream_cache_reserve_bytes", "max_package_bytes", "max_files", "timeout_seconds"}
FLAGS = ("local_complete", "package_created", "encryption_complete", "external_copy_complete",
         "external_copy_verified", "remote_upload_confirmed", "remote_integrity_verified",
         "external_verified", "restore_verified")


OUTPUTS = contextvars.ContextVar("f19_external_outputs", default=None)


class OwnedOutputs:
    def __init__(self, root, cfg):
        self.root, self.cfg = root, cfg
        self.files = {}

    @contextlib.contextmanager
    def active(self):
        token = OUTPUTS.set(self)
        try: yield
        finally: OUTPUTS.reset(token)

    def cleanup(self, path):
        identity = self.files.get(path)
        if identity is not None:
            b.RootGuard(self.root).check()
            remove_owned_plain(path, identity)
            self.files.pop(path)


@contextlib.contextmanager
def owned_output(path):
    registry = OUTPUTS.get()
    if registry is not None and path.parent != registry.root:
        b.fail("OUTPUT_OUTSIDE_OWNED_RUN")
    with pg.exclusive_file(path) as stream:
        if registry is not None:
            registry.files[path] = pg.identity(os.fstat(stream.fileno()))
        class Bounded:
            written = 0
            def write(self, data):
                pg.checkpoint()
                if registry is not None:
                    cfg = registry.cfg
                    self.written += len(data)
                    if self.written > cfg["max_package_bytes"]+32*CHUNK+2048*cfg["max_files"]:
                        b.fail("PACKAGE_OUTPUT_LIMIT_EXCEEDED")
                    b.space(cfg["scratch_root"],len(data)+cfg["reserve_bytes"])
                return stream.write(data)
            def __getattr__(self, name): return getattr(stream, name)
        yield Bounded()


def cleanup_plain(registry, path):
    primary = sys.exc_info()[1]
    try:
        registry.cleanup(path)
    except Exception as error:
        diagnostic = {"primary_error":b.error_code(primary) if primary else None,
                      "cleanup_error":b.error_code(error) if isinstance(error,b.BackupError) else "PLAIN_CLEANUP_FAILED",
                      "plaintext_remaining_possible":True}
        propagated = primary if primary is not None else b.BackupError("PLAIN_CLEANUP_FAILED")
        propagated.f19_cleanup = diagnostic
        try:
            b.replace_owned_json(registry.root,"cleanup.json",diagnostic)
        except Exception:
            # Preserve both risks even when the diagnostic filesystem is unavailable.
            pass
        try:
            print(json.dumps({"cleanup":diagnostic},sort_keys=True),file=sys.stderr)
        except Exception:
            pass
        if primary is None:
            raise propagated from None


def synthetic_only(storage, crypto=None):
    # This stage has no approved operational entry point. Tags never prove crypto.
    if storage is None or getattr(storage,"mode",None)!="synthetic":
        b.fail("STORAGE_ADAPTER_UNAVAILABLE")
    if crypto is not None and getattr(crypto,"mode",None)!="mock":
        b.fail("SYNTHETIC_CRYPTO_REQUIRED")


def synthetic_crypto(crypto):
    if crypto is None or getattr(crypto,"mode",None)!="mock":
        b.fail("SYNTHETIC_CRYPTO_REQUIRED")



def states(copied=False):
    return dict(zip(FLAGS, (True, True, True, copied, copied, False, False, False, False)))


def load_config(path):
    path = b.checked(path)
    cfg = b.read_json(path)
    if not isinstance(cfg, dict) or set(cfg) != KEYS:
        b.fail("INVALID_EXTERNAL_CONFIG")
    for key in ("scratch_root", "external_root", "documents_dir", "database_dir"):
        cfg[key] = b.checked(cfg[key], directory=True)
    cfg["database_dir"] = b.database_path(cfg["database_dir"])
    cfg["recipients_file"] = b.checked(cfg["recipients_file"])
    cfg["age_binary"] = Path(cfg["age_binary"])
    if not cfg["age_binary"].is_absolute() or ".." in cfg["age_binary"].parts:
        b.fail("INVALID_AGE_BINARY")
    if not isinstance(cfg["age_sha256"], str) or not b.HEX.fullmatch(cfg["age_sha256"]):
        b.fail("INVALID_AGE_DIGEST")
    if not isinstance(cfg["store_id"], str) or not b.HEX.fullmatch(cfg["store_id"]):
        b.fail("INVALID_STORE_ID")
    if cfg["compression"] not in ("none", "gzip"):
        b.fail("INVALID_COMPRESSION")
    for key, upper in (("reserve_bytes", 100*b.GIB), ("stream_cache_reserve_bytes", 100*b.GIB),
                       ("max_package_bytes", 100*b.GIB), ("max_files", 100000), ("timeout_seconds", 3600)):
        b.integer(cfg[key], minimum=1)
        if cfg[key] > upper: b.fail("EXTERNAL_LIMIT_EXCEEDED")
    protected = [cfg["documents_dir"], cfg["database_dir"], path, cfg["recipients_file"], cfg["age_binary"], *b.worktree_roots()]
    if not b.disjoint(cfg["scratch_root"], cfg["external_root"]):
        b.fail("EXTERNAL_PATH_OVERLAP")
    for dest in (cfg["scratch_root"], cfg["external_root"]):
        if any(not b.disjoint(dest, source) for source in protected):
            b.fail("EXTERNAL_PATH_OVERLAP")
    cfg["_inputs"] = [(p, b.file_info(p)) for p in (path, cfg["recipients_file"])]
    return cfg


def inputs_unchanged(cfg):
    if any(b.file_info(path) != seal for path, seal in cfg["_inputs"]):
        b.fail("EXTERNAL_CONFIG_CHANGED")


class StorageAdapter:
    """A marker alone cannot prove a connected File Provider/shared drive.

    Future approved adapters must bound observations and detect disconnect,
    ordinary-folder fallback, account/store/session replacement independently.
    No Google Drive API, OAuth or operational adapter is implemented here.
    """
    mode = "disabled"

    def observe(self, path, expected_id, *, timeout):
        b.fail("STORAGE_ADAPTER_UNAVAILABLE")


class StoreProbe:
    def __init__(self, cfg, adapter):
        self.cfg, self.adapter = cfg, adapter
        self.guard = b.RootGuard(cfg["external_root"])
        self.marker = cfg["external_root"] / ".f19-store.json"
        if b.read_json(self.marker) != {"format": "f19-store-v1", "store_id": cfg["store_id"]}:
            b.fail("STORE_MARKER_MISMATCH")
        self.seal = b.file_info(self.marker)
        self.session = None

    def check(self):
        synthetic_only(self.adapter)
        self.guard.check()
        if b.file_info(self.marker) != self.seal: b.fail("STORE_MARKER_CHANGED")
        observed = self.adapter.observe(self.cfg["external_root"], self.cfg["store_id"], timeout=5)
        if (not isinstance(observed, dict) or set(observed) != {"store_id", "session", "connected"}
                or observed["store_id"] != self.cfg["store_id"] or observed["connected"] is not True
                or not isinstance(observed["session"], str) or not b.HEX.fullmatch(observed["session"])):
            b.fail("STORE_CONNECTION_UNVERIFIED")
        if self.session is not None and observed["session"] != self.session:
            b.fail("STORE_SESSION_CHANGED")
        self.session = observed["session"]


class Age:
    mode = "age"

    def __init__(self, cfg):
        self.cfg = cfg

    def ready(self):
        try:
            binary = b.checked(self.cfg["age_binary"])
        except (OSError, ValueError):
            b.fail("AGE_TOOL_MISSING")
        if b.file_info(binary)["sha256"] != self.cfg["age_sha256"]:
            b.fail("AGE_TOOL_DIGEST_MISMATCH")
        if not os.access(binary, os.X_OK): b.fail("AGE_TOOL_NOT_EXECUTABLE")
        with b.reader(self.cfg["recipients_file"]) as stream:
            raw = stream.read(65537)
        if len(raw) > 65536: b.fail("INVALID_RECIPIENTS_FILE")
        try:
            lines = [line.strip() for line in raw.decode("ascii").splitlines() if line.strip() and not line.lstrip().startswith("#")]
        except UnicodeDecodeError:
            b.fail("INVALID_RECIPIENTS_FILE")
        if not lines or len(lines) > 20 or any(not re.fullmatch(r"age1[023456789acdefghjklmnpqrstuvwxyz]{58}", line) for line in lines):
            b.fail("INVALID_RECIPIENTS_FILE")
        # Only native public recipients. No passphrases, SSH keys or plugins.
        return binary

    def _run(self, arguments, source, destination, timeout):
        binary = self.ready()
        env = {k: v for k,v in os.environ.items() if k.upper() in {"PATH", "SYSTEMROOT", "WINDIR", "TEMP", "TMP"}}
        try:
            with b.reader(source) as incoming, owned_output(destination) as outgoing:
                pg.command([str(binary), *arguments], input_file=incoming, output_file=outgoing,
                           timeout=timeout, env=env)
                outgoing.flush(); os.fsync(outgoing.fileno())
        except (b.BackupError, KeyboardInterrupt):
            raise
        except Exception:
            b.fail("AGE_OPERATION_FAILED")

    def encrypt(self, source, destination, *, timeout):
        self._run(["--encrypt", "--recipients-file", str(self.cfg["recipients_file"])], source, destination, timeout)
        with b.reader(destination) as stream:
            if stream.read(22) != b"age-encryption.org/v1\n": b.fail("INVALID_AGE_OUTPUT")

    def decrypt(self, source, destination, identity_file, *, timeout):
        identity_file = b.checked(identity_file)
        b.RootGuard(identity_file.parent)
        for root in (self.cfg["scratch_root"], self.cfg["external_root"], *b.worktree_roots()):
            if not b.disjoint(identity_file, root): b.fail("UNSAFE_IDENTITY_LOCATION")
        if os.name != "nt" and identity_file.stat().st_mode & 0o077:
            b.fail("UNSAFE_IDENTITY_PERMISSIONS")
        with b.reader(identity_file) as stream: raw = stream.read(65537)
        if len(raw)>65536: b.fail("INVALID_IDENTITY_FILE")
        try:
            lines = [line.strip() for line in raw.decode("ascii").splitlines() if line.strip() and not line.lstrip().startswith("#")]
        except UnicodeDecodeError:
            b.fail("INVALID_IDENTITY_FILE")
        if len(lines) != 1 or not re.fullmatch(r"AGE-SECRET-KEY-1[023456789ACDEFGHJKLMNPQRSTUVWXYZ]{58}", lines[0]):
            b.fail("INVALID_IDENTITY_FILE")
        # argv contains a file reference, never the secret key material.
        self._run(["--decrypt", "--identity", str(identity_file)], source, destination, timeout)


class Guards:
    def __init__(self, *guards): self.guards = guards
    def check(self):
        for guard in self.guards: guard.check()


def select(bundle):
    bundle = b.checked(bundle, directory=True)
    snapshot = b._verified_manifest(bundle)
    # Parse verified immutable bytes, never a later version of the pathname.
    return bundle, b.parse_json(snapshot.raw_bytes), snapshot.sha256


def selected_files(manifest, kind):
    return [manifest["database"], manifest["database_metadata"]] if kind == "db" else manifest["documents"]


def package(bundle, manifest, seal, kind, destination, cfg):
    if kind not in KINDS: b.fail("INVALID_PACKAGE_KIND")
    records = selected_files(manifest, kind)
    if len(records)+3 > cfg["max_files"] or sum(r["size"] for r in records) > cfg["max_package_bytes"]:
        b.fail("PACKAGE_LIMIT_EXCEEDED")
    info = {"format": "f19-package-v1", "backup_id": manifest["backup_id"], "kind": kind,
            "source_manifest_sha256": seal, "source_publication_sha256": b.file_info(bundle / "publication.json")["sha256"],
            "files": records}
    metadata = [("package-manifest.json", (json.dumps(info, ensure_ascii=False, sort_keys=True)+"\n").encode("utf-8")),
                ("source-manifest.json", None), ("source-publication.json", None)]
    with owned_output(destination) as raw:
        inode = pg.identity(os.fstat(raw.fileno()))
        try:
            with contextlib.ExitStack() as stack:
                output = stack.enter_context(gzip.GzipFile(fileobj=raw, mode="wb", compresslevel=1, mtime=0)) if cfg["compression"] == "gzip" else raw
                archive = stack.enter_context(tarfile.open(fileobj=output, mode="w|", format=tarfile.USTAR_FORMAT))
                for name, data in metadata:
                    pg.checkpoint()
                    if data is None:
                        path = bundle / ("manifest.json" if name == "source-manifest.json" else "publication.json")
                        with b.reader(path) as stream:
                            header = tarfile.TarInfo(name); header.size = os.fstat(stream.fileno()).st_size; header.mode = 0o600
                            archive.addfile(header, stream)
                    else:
                        header = tarfile.TarInfo(name); header.size = len(data); header.mode = 0o600
                        archive.addfile(header, io.BytesIO(data))
                for entry in records:
                    pg.checkpoint()
                    if b.file_info(bundle / entry["path"]) != {k:entry[k] for k in ("size","sha256")}:
                        b.fail("PACKAGE_SOURCE_CHANGED")
                    with b.reader(bundle / entry["path"]) as stream:
                        header = tarfile.TarInfo(entry["path"]); header.size = entry["size"]; header.mode = 0o600
                        archive.addfile(header, stream)
            raw.flush(); os.fsync(raw.fileno())
        except BaseException:
            # The caller owns the private run directory; no source is removed.
            raise
    if select(bundle)[2] != seal: b.fail("PACKAGE_SOURCE_CHANGED")
    return inode


def remove_owned_plain(path, inode):
    if inode is None: return
    with pg.parent_handle(path) as (name, parent):
        if pg.identity(b.regular(path)) != inode: b.fail("PLAIN_TEMP_OWNERSHIP_LOST")
        os.unlink(name if parent is not None else path, dir_fd=parent)


class LimitedReader:
    """Bound bytes before a decompressor/parser; never satisfy an unbounded read."""
    def __init__(self, stream, limit, code):
        self.stream, self.limit, self.code = stream, limit, code
        self.count = 0

    def read(self, size=-1):
        pg.checkpoint()
        if size < 0 or size > CHUNK:
            b.fail("UNBOUNDED_ARCHIVE_READ")
        if size == 0:
            return b""
        remaining = self.limit-self.count
        # At most one look-ahead byte detects a limit violation without a huge read.
        data = self.stream.read(min(size,10240,remaining+1))
        self.count += len(data)
        if self.count > self.limit:
            b.fail(self.code)
        pg.checkpoint()
        return data


def verify_package(path, cfg, expected_id, expected_kind, expected_seal):
    """Stream-validate without extracting paths or restoring any application data."""
    seen, actual, documents = set(), {}, {}
    total = 0
    headers = 0
    declared = 0
    class StrictUstarInfo(tarfile.TarInfo):
        @classmethod
        def frombuf(cls, buf, encoding, errors):
            info = super().frombuf(buf,encoding,errors)
            if buf[257:265] != tarfile.POSIX_MAGIC:
                b.fail("UNSUPPORTED_TAR_FORMAT")
            return info

        def _proc_member(self, archive):
            nonlocal headers, declared
            # Called before tarfile can consume PAX/GNU/sparse payloads.
            if self.type != tarfile.REGTYPE:
                b.fail("UNSUPPORTED_TAR_EXTENSION")
            name = str(b.safe_relative(self.name))
            headers += 1
            declared += self.size
            if self.size < 0 or headers > cfg["max_files"] or declared > cfg["max_package_bytes"]:
                b.fail("ARCHIVE_LIMIT_EXCEEDED")
            if name in {"package-manifest.json","source-manifest.json","source-publication.json"} and self.size > 16*CHUNK:
                b.fail("ARCHIVE_METADATA_TOO_LARGE")
            return super()._proc_member(archive)
    try:
        with b.reader(path) as stream, contextlib.ExitStack() as stack:
            magic = stream.read(2)
            stream.seek(0)
            encoded_limit = cfg["max_package_bytes"]+32*CHUNK+2048*cfg["max_files"]
            raw = LimitedReader(stream,encoded_limit,"ARCHIVE_INPUT_LIMIT_EXCEEDED")
            decoded = stack.enter_context(gzip.GzipFile(fileobj=raw,mode="rb")) if magic==b"\x1f\x8b" else raw
            decoded = LimitedReader(decoded,cfg["max_package_bytes"]+1024*cfg["max_files"]+10240,"ARCHIVE_DECODED_LIMIT_EXCEEDED")
            archive = stack.enter_context(tarfile.open(fileobj=decoded,mode="r|",tarinfo=StrictUstarInfo))
            for member in archive:
                pg.checkpoint()
                name = str(b.safe_relative(member.name))
                if name in seen or not member.isfile() or member.pax_headers:
                    b.fail("UNSAFE_ARCHIVE_MEMBER")
                seen.add(name); total += member.size
                if member.size < 0 or len(seen) > cfg["max_files"] or total > cfg["max_package_bytes"]:
                    b.fail("ARCHIVE_LIMIT_EXCEEDED")
                source = archive.extractfile(member)
                digest = hashlib.sha256(); size = 0
                is_metadata = name in {"package-manifest.json", "source-manifest.json", "source-publication.json"}
                if is_metadata and member.size > 16*CHUNK: b.fail("ARCHIVE_METADATA_TOO_LARGE")
                data = bytearray()
                with source:
                    for block in iter(lambda: source.read(CHUNK), b""):
                        pg.checkpoint(); digest.update(block); size += len(block)
                        if is_metadata: data.extend(block)
                if size != member.size: b.fail("ARCHIVE_SIZE_MISMATCH")
                actual[name] = {"size":size, "sha256":digest.hexdigest()}
                if is_metadata:
                    def unique(pairs):
                        result = {}
                        for key,value in pairs:
                            if key in result: b.fail("DUPLICATE_PACKAGE_JSON_KEY")
                            result[key]=value
                        return result
                    documents[name] = json.loads(data.decode("utf-8"), object_pairs_hook=unique)
            while decoded.read(CHUNK):
                pg.checkpoint()
    except b.BackupError: raise
    except Exception: b.fail("INVALID_PACKAGE_ARCHIVE")
    if set(documents) != {"package-manifest.json", "source-manifest.json", "source-publication.json"}:
        b.fail("PACKAGE_METADATA_MISSING")
    info, original, publication = (documents[k] for k in ("package-manifest.json", "source-manifest.json", "source-publication.json"))
    keys = {"format","backup_id","kind","source_manifest_sha256","source_publication_sha256","files"}
    if (not isinstance(info,dict) or set(info)!=keys or info["format"]!="f19-package-v1"
            or info["backup_id"]!=expected_id or info["kind"]!=expected_kind or expected_kind not in KINDS
            or info["source_manifest_sha256"]!=expected_seal
            or actual["source-manifest.json"]["sha256"]!=expected_seal
            or actual["source-publication.json"]["sha256"]!=info["source_publication_sha256"]):
        b.fail("PACKAGE_PROVENANCE_MISMATCH")
    if (not isinstance(original,dict) or original.get("format")!="f19-bundle-v1"
            or original.get("backup_id")!=expected_id or original.get("status")!=b.states(complete=True,consistent=True)
            or publication!={"format":"f19-publication-v1","backup_id":expected_id,"manifest_sha256":expected_seal}):
        b.fail("PACKAGE_PROVENANCE_MISMATCH")
    if (not isinstance(original.get("documents"),list) or not isinstance(original.get("database"),dict)
            or not isinstance(original.get("database_metadata"),dict) or not isinstance(info["files"],list)):
        b.fail("PACKAGE_FILE_SET_MISMATCH")
    if info["files"] != selected_files(original,expected_kind): b.fail("PACKAGE_FILE_SET_MISMATCH")
    expected = set(documents)
    for entry in info["files"]:
        name=b.record(entry)
        if name in expected: b.fail("DUPLICATE_PACKAGE_FILE")
        if expected_kind=="db" and name not in ("database.dump","database-metadata.json"): b.fail("PACKAGE_FILE_SET_MISMATCH")
        if expected_kind=="pdf" and not re.fullmatch(r"documents/"+b.PDF.pattern,name): b.fail("PACKAGE_FILE_SET_MISMATCH")
        expected.add(name)
        if actual.get(name)!={k:entry[k] for k in ("size","sha256")}: b.fail("PACKAGE_CHECKSUM_MISMATCH")
    if seen!=expected: b.fail("PACKAGE_FILE_SET_MISMATCH")
    return {"backup_id":expected_id,"kind":expected_kind,"package_verified":True,"restore_verified":False}


def estimate(manifest, cfg):
    size=sum(r["size"] for r in [manifest["database"],manifest["database_metadata"],*manifest["documents"]])
    # Bound tar headers, JSON provenance, compression/cipher expansion. Conservative,
    # not a compression-ratio guarantee or a Drive-cache measurement.
    return size+32*CHUNK+2048*(len(manifest["documents"])+5)


def make_run(cfg):
    run_id=uuid.uuid4().hex
    root=cfg["scratch_root"]/(".external-"+run_id+".incomplete")
    root.mkdir(mode=0o700)
    b.write_json(root/".owner.json",{"format":"f19-external-run-v1","run_id":run_id})
    return root,run_id


def owned_identity(path, expected):
    if pg.identity(b.regular(path)) != expected:
        b.fail("EXTERNAL_FILE_OWNERSHIP_LOST")


def copy_cipher(source, target, expected, probe, cfg, *, source_identity=None):
    digest=hashlib.sha256(); size=0
    probe.check()
    with b.reader(source) as incoming, pg.exclusive_file(target) as outgoing:
        created = pg.identity(os.fstat(outgoing.fileno()))
        if source_identity is not None:
            if pg.identity(os.fstat(incoming.fileno())) != source_identity:
                b.fail("EXTERNAL_FILE_OWNERSHIP_LOST")
            owned_identity(source,source_identity)
        for block in iter(lambda: incoming.read(CHUNK),b""):
            pg.checkpoint(); probe.check()
            b.space(cfg["external_root"],len(block)+cfg["stream_cache_reserve_bytes"])
            outgoing.write(block); digest.update(block); size+=len(block)
        outgoing.flush(); os.fsync(outgoing.fileno())
    probe.check()
    owned_identity(target,created)
    if {"size":size,"sha256":digest.hexdigest()}!=expected or b.file_info(target)!=expected:
        b.fail("EXTERNAL_COPY_CHECKSUM_MISMATCH")
    owned_identity(target,created)
    if source_identity is not None: owned_identity(source,source_identity)
    return created


def externalize(bundle, config, *, storage=None, crypto=None):
    synthetic_only(storage,crypto)
    synthetic_crypto(crypto)
    cfg=load_config(config)
    bundle,manifest,seal=select(bundle)
    for root in (cfg["scratch_root"],cfg["external_root"]):
        if not b.disjoint(root,bundle.parent): b.fail("EXTERNAL_PATH_OVERLAP")
    crypto.ready()
    probe=StoreProbe(cfg,storage)
    guards=Guards(b.RootGuard(cfg["scratch_root"]),probe.guard,b.RootGuard(bundle))
    with b.Cancellation() as cancel:
        cancel.guard=guards
        deadline=time.monotonic()+cfg["timeout_seconds"]
        def checkpoint():
            cancel.checkpoint()
            if time.monotonic()>=deadline: b.fail("EXTERNAL_TIMEOUT")
        with pg.execution(checkpoint), b.BundleLock(cfg["scratch_root"]) as local_lock, b.BundleLock(cfg["external_root"]) as store_lock:
            guards.guards[0].lock = local_lock
            probe.guard.lock = store_lock
            probe.check(); inputs_unchanged(cfg)
            needed=estimate(manifest,cfg)
            b.space(cfg["scratch_root"],2*needed+cfg["reserve_bytes"])
            b.space(cfg["external_root"],needed+cfg["stream_cache_reserve_bytes"])
            run,run_id=make_run(cfg)
            registry=OwnedOutputs(run,cfg)
            result={"format":"f19-external-result-v1","backup_id":manifest["backup_id"],"run_id":run_id,
                    "mode":"synthetic","cryptographic_verification":False,"packages":{k:{"status":{flag:flag=="local_complete" for flag in FLAGS},"receipt":None,"error":None} for k in KINDS},"external_verified":False,"restore_verified":False,"error":None}
            kind=None
            try:
                for kind in KINDS:
                    checkpoint(); probe.check(); inputs_unchanged(cfg)
                    if select(bundle)[2]!=seal: b.fail("PACKAGE_SOURCE_CHANGED")
                    name=manifest["backup_id"]+"-"+kind+".age"
                    final=cfg["external_root"]/name
                    receipt_path=cfg["external_root"]/(name+".receipt.json")
                    pending=cfg["external_root"]/("."+name+".pending.json")
                    if any(p.exists() or p.is_symlink() for p in (final,receipt_path,pending)):
                        b.fail("EXTERNAL_BACKUP_ALREADY_EXISTS")
                    plain=run/(kind+".tar"); cipher=run/(kind+".age")
                    try:
                        with registry.active():
                            package(bundle,manifest,seal,kind,plain,cfg)
                            verify_package(plain,cfg,manifest["backup_id"],kind,seal)
                            result["packages"][kind]["status"]["package_created"]=True
                            b.replace_owned_json(run,"result.json",result)
                            crypto.encrypt(plain,cipher,timeout=max(.001,deadline-time.monotonic()))
                        synthetic_only(storage,crypto)
                        checkpoint()
                        encrypted=b.file_info(cipher)
                        if not encrypted["size"]: b.fail("EMPTY_ENCRYPTED_PACKAGE")
                        result["packages"][kind]["status"]["encryption_complete"]=True
                        b.replace_owned_json(run,"result.json",result)
                    finally:
                        cleanup_plain(registry,plain)
                    inputs_unchanged(cfg); probe.check()
                    temporary=cfg["external_root"]/("."+run_id+"-"+kind+".part")
                    b.write_json(pending,{"format":"f19-external-pending-v1","run_id":run_id,"backup_id":manifest["backup_id"],"kind":kind})
                    temporary_identity=copy_cipher(cipher,temporary,encrypted,probe,cfg)
                    checkpoint(); probe.check()
                    # Exclusive final creation: rename can overwrite a concurrent publisher
                    # on POSIX. Pending remains until both read-back and receipt succeed.
                    owned_identity(temporary,temporary_identity)
                    final_identity=copy_cipher(temporary,final,encrypted,probe,cfg,source_identity=temporary_identity)
                    remove_owned_plain(temporary,temporary_identity)
                    owned_identity(final,final_identity)
                    receipt={"format":"f19-external-v1","backup_id":manifest["backup_id"],"run_id":run_id,"kind":kind,
                             "source_manifest_sha256":seal,"ciphertext":{"filename":name,**encrypted},
                             "mode":"synthetic","crypto":"mock","status":states(copied=True)}
                    b.write_json(receipt_path,receipt); b.sync_dir(cfg["external_root"])
                    checkpoint(); probe.check()
                    owned_identity(final,final_identity)
                    with pg.parent_handle(pending) as (pending_name,parent):
                        os.unlink(pending_name if parent is not None else pending,dir_fd=parent)
                    result["packages"][kind].update(status=states(copied=True),receipt=receipt)
                    b.replace_owned_json(run,"result.json",result)
                return result
            except BaseException as error:
                result["error"]=b.error_code(error)
                if hasattr(error,"f19_cleanup"): result["cleanup"]=error.f19_cleanup
                if kind in KINDS: result["packages"][kind]["error"]=b.error_code(error)
                try: b.replace_owned_json(run,"result.json",result)
                except BaseException: pass
                raise


def check_receipt(path, cfg, probe):
    path=b.checked(path)
    if path.parent!=cfg["external_root"]: b.fail("RECEIPT_OUTSIDE_STORE")
    probe.check()
    receipt=b.read_json(path)
    keys={"format","backup_id","run_id","kind","source_manifest_sha256","ciphertext","mode","crypto","status"}
    if (not isinstance(receipt,dict) or set(receipt)!=keys or receipt["format"]!="f19-external-v1"
            or not isinstance(receipt["backup_id"],str) or not b.ID.fullmatch(receipt["backup_id"])
            or receipt["kind"] not in KINDS or not isinstance(receipt["run_id"],str)
            or not re.fullmatch(r"[0-9a-f]{32}",receipt["run_id"])
            or receipt["mode"]!="synthetic" or probe.adapter.mode!="synthetic" or receipt["crypto"]!="mock"
            or receipt["status"]!=states(copied=True) or any(type(v) is not bool for v in receipt["status"].values())
            or not isinstance(receipt["source_manifest_sha256"],str) or not b.HEX.fullmatch(receipt["source_manifest_sha256"])):
        b.fail("INVALID_EXTERNAL_RECEIPT")
    name=receipt["backup_id"]+"-"+receipt["kind"]+".age"
    if path.name!=name+".receipt.json": b.fail("INVALID_EXTERNAL_RECEIPT_NAME")
    pending=path.parent/("."+name+".pending.json")
    if pending.exists() or pending.is_symlink(): b.fail("EXTERNAL_PUBLICATION_UNCONFIRMED")
    record=receipt["ciphertext"]
    if not isinstance(record,dict) or set(record)!={"filename","size","sha256"} or record["filename"]!=name:
        b.fail("INVALID_CIPHERTEXT_RECORD")
    b.record({"path":name,"size":record["size"],"sha256":record["sha256"]})
    if b.file_info(path.parent/name)!={k:record[k] for k in ("size","sha256")}:
        b.fail("EXTERNAL_CHECKSUM_MISMATCH")
    probe.check()
    return receipt


@contextlib.contextmanager
def verification_context(cfg, storage, *, deadline=None):
    synthetic_only(storage)
    with b.Cancellation() as cancel:
        cancel.guard=b.RootGuard(cfg["scratch_root"])
        if deadline is None: deadline=time.monotonic()+cfg["timeout_seconds"]
        def checkpoint():
            cancel.checkpoint()
            if time.monotonic()>=deadline: b.fail("EXTERNAL_TIMEOUT")
        with pg.execution(checkpoint):
            probe=StoreProbe(cfg,storage)
            cancel.guard=Guards(cancel.guard,probe.guard)
            checkpoint(); inputs_unchanged(cfg); probe.check()
            yield probe
            checkpoint(); inputs_unchanged(cfg); probe.check()


def verify_external(path, config, *, storage=None):
    synthetic_only(storage)
    cfg=load_config(config)
    with verification_context(cfg,storage) as probe:
        return check_receipt(path,cfg,probe)


def external_restore_plan(paths, config, *, storage=None):
    synthetic_only(storage)
    cfg=load_config(config)
    with verification_context(cfg,storage) as probe:
        receipts=[check_receipt(p,cfg,probe) for p in paths]
    if not receipts: b.fail("NO_EXTERNAL_PACKAGES")
    if len({(r["backup_id"],r["source_manifest_sha256"]) for r in receipts})!=1: b.fail("MIXED_EXTERNAL_BACKUP_SETS")
    kinds=[r["kind"] for r in receipts]
    if len(set(kinds))!=len(kinds): b.fail("DUPLICATE_EXTERNAL_PACKAGE")
    return {"backup_id":receipts[0]["backup_id"],"scope":"db_pdf" if set(kinds)==set(KINDS) else kinds[0]+"_only",
            "decryption_verified":False,"external_verified":False,"restore_verified":False,"execution_performed":False,
            "steps":["confirm_offline_identity_and_private_scratch","verify_authenticated_decryption_and_package",
                     "prepare_separate_empty_restore_targets","restore_and_validate_database_pdf_references"]}


def decrypt_verify(receipt_path, config, identity_file, *, storage=None, crypto=None):
    synthetic_only(storage,crypto)
    synthetic_crypto(crypto)
    cfg=load_config(config)
    deadline=time.monotonic()+cfg["timeout_seconds"]
    with verification_context(cfg,storage,deadline=deadline) as probe:
        receipt=check_receipt(receipt_path,cfg,probe)
    if crypto.mode!=receipt["crypto"]: b.fail("CRYPTO_MODE_MISMATCH")
    identity_file=b.checked(identity_file)
    for root in (cfg["scratch_root"],cfg["external_root"],*b.worktree_roots()):
        if not b.disjoint(identity_file,root): b.fail("UNSAFE_IDENTITY_LOCATION")
    with b.Cancellation() as cancel, b.BundleLock(cfg["scratch_root"]) as local_lock:
        local_guard=b.RootGuard(cfg["scratch_root"])
        local_guard.lock=local_lock
        cancel.guard=Guards(local_guard,probe.guard)
        b.space(cfg["scratch_root"],cfg["max_package_bytes"]+cfg["reserve_bytes"])
        run,run_id=make_run(cfg)
        plain=run/"decrypted.tar"
        registry=OwnedOutputs(run,cfg)
        def checkpoint():
            cancel.checkpoint()
            if time.monotonic()>=deadline: b.fail("EXTERNAL_TIMEOUT")
        with pg.execution(checkpoint):
            try:
                inputs_unchanged(cfg)
                with registry.active():
                    crypto.decrypt(cfg["external_root"]/receipt["ciphertext"]["filename"],plain,identity_file,timeout=cfg["timeout_seconds"])
                synthetic_only(storage,crypto)
                verified=verify_package(plain,cfg,receipt["backup_id"],receipt["kind"],receipt["source_manifest_sha256"])
                check_receipt(receipt_path,cfg,probe)
                inputs_unchanged(cfg)
                return {**verified,"cryptographic_verification":False,"mode":"synthetic",
                        "external_verified":False,"restore_verified":False}
            finally:
                cleanup_plain(registry,plain)


def main(argv=None):
    parser=argparse.ArgumentParser(description=__doc__)
    sub=parser.add_subparsers(dest="action",required=True)
    for name in ("externalize","verify-external","external-restore-plan","decrypt-verify"):
        cmd=sub.add_parser(name)
        cmd.add_argument("paths",nargs="+" if name=="external-restore-plan" else None,type=Path)
        cmd.add_argument("--config",required=True,type=Path)
        if name=="decrypt-verify": cmd.add_argument("--identity-file",required=True,type=Path)
    args=parser.parse_args(argv)
    try:
        if args.action=="externalize": result=externalize(args.paths,args.config)
        elif args.action=="verify-external": result=verify_external(args.paths,args.config)
        elif args.action=="external-restore-plan": result=external_restore_plan(args.paths,args.config)
        else: result=decrypt_verify(args.paths,args.config,args.identity_file)
        print(json.dumps(result,ensure_ascii=False,sort_keys=True)); return 0
    except (Exception,KeyboardInterrupt) as error:
        diagnostic={"success":False,"error":b.error_code(error)}
        if hasattr(error,"f19_cleanup"): diagnostic["cleanup"]=error.f19_cleanup
        print(json.dumps(diagnostic),file=sys.stderr); return 1


if __name__=="__main__": sys.exit(main())
