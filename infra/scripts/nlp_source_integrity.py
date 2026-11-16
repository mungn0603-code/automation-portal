"""Deterministic source/content checks. PR review and merge are the approval record."""
import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re

NORMALIZATION = "utf8-crlf-to-lf-v1"
SCOPE = {"python_root": "app", "extra_files": ["requirements.lock"]}

class IntegrityError(ValueError):
    """Verifier-owned diagnostic; never wrap arbitrary exception text as trusted."""


def relative_paths(names):
    # JSON quoting prevents newlines/control characters in filenames forging logs.
    shown = [json.dumps(name, ensure_ascii=True) for name in names[:10]]
    if len(names) > 10:
        shown.append("... (%d more)" % (len(names) - 10))
    return ", ".join(shown)


def safe_diagnostic(error):
    if isinstance(error, IntegrityError):
        reason = str(error)
    elif isinstance(error, OSError):
        reason = "Cannot access integrity input/output (" + type(error).__name__ + ")"
    elif isinstance(error, UnicodeError):
        reason = "Integrity input is not valid UTF-8"
    elif isinstance(error, ValueError):
        reason = "Invalid integrity input (" + type(error).__name__ + ")"
    else:
        reason = "Unexpected integrity check failure (" + type(error).__name__ + ")"
    # Relative filenames can themselves contain a secret. Never print those values.
    for key, value in os.environ.items():
        if value and re.search(r"PASSWORD|PASSWD|SECRET|TOKEN|CREDENTIAL|API_?KEY|PRIVATE_?KEY|ACCESS_?KEY", key, re.I):
            for secret in (value, json.dumps(value, ensure_ascii=True)[1:-1]):
                reason = reason.replace(secret, "[REDACTED]")
    return reason


def normalized_bytes(path):
    raw = path.read_bytes()
    if raw.startswith(b"\xef\xbb\xbf"):
        raise IntegrityError("UTF-8 BOM is not permitted")
    raw.decode("utf-8", errors="strict")
    raw = raw.replace(b"\r\n", b"\n")
    if b"\r" in raw:
        raise IntegrityError("Lone CR is not permitted")
    return raw

def inventory(root):
    root = Path(root)
    app = root / "app"
    if root.is_symlink() or app.is_symlink() or not app.is_dir():
        raise IntegrityError("Invalid source root/app directory")
    paths = []
    def walk_error(error):
        raise IntegrityError("Cannot enumerate source directory") from error
    for folder, dirs, files in os.walk(app, followlinks=False, onerror=walk_error):
        for name in dirs + files:
            if (Path(folder) / name).is_symlink():
                raise IntegrityError("Source symlinks are not permitted")
        for name in files:
            if name.endswith(".py"):
                paths.append(Path(folder) / name)
    if not paths:
        raise IntegrityError("No Python sources found")
    for name in SCOPE["extra_files"]:
        path = root / name
        if path.is_symlink() or not path.is_file():
            raise IntegrityError("Required source artifact is absent or unsafe: " + name)
        paths.append(path)
    records = []
    for path in sorted(paths, key=lambda p: p.relative_to(root).as_posix()):
        if not path.is_file():
            raise IntegrityError("Source artifact is not a regular file")
        name = path.relative_to(root).as_posix()
        try:
            digest = hashlib.sha256(normalized_bytes(path)).hexdigest()
        except IntegrityError as error:
            raise IntegrityError(str(error) + ": " + relative_paths([name])) from error
        except UnicodeError as error:
            raise IntegrityError("Source file is not valid UTF-8: " + relative_paths([name])) from error
        except OSError as error:
            raise IntegrityError("Cannot read source artifact: " + relative_paths([name])) from error
        records.append({"path": name, "sha256": digest})
    return records

def bundle_digest(records):
    content = json.dumps(records, sort_keys=True, ensure_ascii=True,
                         separators=(",", ":")).encode("utf-8")
    return hashlib.sha256(content).hexdigest()

def source_manifest(root, source_commit=None):
    """Manual NLP-owner generation only; no approval state is emitted."""
    records = inventory(root)
    manifest = {"schema": 1, "normalization": NORMALIZATION, "scope": SCOPE.copy(),
                "files": records, "bundle_sha256": bundle_digest(records)}
    if source_commit is not None:
        manifest["source_commit"] = source_commit  # Optional provenance note, not authorization.
    return manifest


def load_manifest(path):
    if Path(path).is_symlink():
        raise IntegrityError("Manifest symlinks are not permitted")
    def unique(items):
        result = {}
        for key, value in items:
            if key in result:
                raise IntegrityError("Duplicate manifest key")
            result[key] = value
        return result
    try:
        return json.loads(Path(path).read_text(encoding="utf-8"), object_pairs_hook=unique)
    except json.JSONDecodeError as error:
        raise IntegrityError("Invalid manifest JSON: " + error.msg
                             + " (line %d, column %d)" % (error.lineno, error.colno)) from error

def validate_manifest(manifest):
    if (not isinstance(manifest, dict) or type(manifest.get("schema")) is not int
            or manifest.get("schema") != 1
            or manifest.get("normalization") != NORMALIZATION
            or manifest.get("scope") != SCOPE):
        raise IntegrityError("Unsupported source manifest policy")
    records = manifest.get("files")
    if not isinstance(records, list) or not records:
        raise IntegrityError("Empty source manifest")
    names = []
    for row in records:
        if not isinstance(row, dict) or set(row) != {"path", "sha256"}:
            raise IntegrityError("Malformed source manifest entry")
        name = row["path"]
        if not isinstance(name, str):
            raise IntegrityError("Invalid manifest path")
        path = PurePosixPath(name)
        if (path.is_absolute() or path.as_posix() != name or ".." in path.parts
                or "\\" in name or not (name in SCOPE["extra_files"]
                    or (name.startswith("app/") and name.endswith(".py")))
                or not isinstance(row["sha256"], str)
                or not re.fullmatch(r"[0-9a-f]{64}", row["sha256"])):
            raise IntegrityError("Invalid manifest path or digest")
        names.append(name)
    if (names != sorted(names) or len(set(names)) != len(names)
            or not set(SCOPE["extra_files"]) <= set(names)
            or not any(name.startswith("app/") for name in names)
            or manifest.get("bundle_sha256") != bundle_digest(records)):
        raise IntegrityError("Manifest inventory/order/digest mismatch")
    return records

def compare_source_content(root, manifest):
    """Match exact source bytes; approval provenance is managed through Git/GitHub."""
    expected = validate_manifest(manifest)
    actual = inventory(root)
    expected_hashes = {row["path"]: row["sha256"] for row in expected}
    actual_hashes = {row["path"]: row["sha256"] for row in actual}
    if [x["path"] for x in actual] != [x["path"] for x in expected]:
        missing = sorted(expected_hashes.keys() - actual_hashes.keys())
        added = sorted(actual_hashes.keys() - expected_hashes.keys())
        raise IntegrityError("NLP source file set differs from reviewed manifest; missing: ["
                             + relative_paths(missing) + "]; added: [" + relative_paths(added) + "]")
    if actual != expected:
        changed = [row["path"] for row in actual if row["sha256"] != expected_hashes[row["path"]]]
        raise IntegrityError("NLP source content differs from reviewed manifest: " + relative_paths(changed))
    return {"files": len(actual), "bundle_sha256": bundle_digest(actual)}

def verify_source(root, manifest_path):
    # Legacy approval/source_commit metadata is ignored, never promoted or rewritten.
    return compare_source_content(root, load_manifest(manifest_path))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="mode", required=True)
    generate = sub.add_parser("candidate", help="Legacy name: manually generate a content manifest")
    generate.add_argument("--source-root", type=Path, required=True)
    generate.add_argument("--source-commit", help="Optional provenance note only")
    generate.add_argument("--output", type=Path, required=True)
    check = sub.add_parser("check-candidate")
    check.add_argument("--source-root", type=Path, required=True)
    check.add_argument("--manifest", type=Path, required=True)
    args = parser.parse_args()
    try:
        if args.mode == "candidate":
            manifest = source_manifest(args.source_root, args.source_commit)
            with args.output.open("x", encoding="utf-8") as stream:
                json.dump(manifest, stream, indent=2, ensure_ascii=True)
                stream.write("\n")
            print("CONTENT MANIFEST CREATED; PR review/merge remains a separate team procedure")
        else:
            result = verify_source(args.source_root, args.manifest)
            print("SOURCE CONTENT MATCH; files=" + str(result["files"]))
    except Exception as error:
        print("Source inventory/manifest check failed: " + safe_diagnostic(error)
              + "; no automatic overwrite performed")
        return 1
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
