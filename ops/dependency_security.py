"""Offline dependency audit adapters; never installs tools or performs network calls."""
import argparse
from datetime import datetime, timezone
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import subprocess
import stat

TOOL = {"name": "osv-scanner", "version": "2.7.1", "license": "Apache-2.0",
        "linux_arm64_sha256": "983d22fbad9724514e3fcc6acc83b5fa64c5ffa6b0d9f510028f22c1b223ff81"}
CONFIGS = ("runtimeClasspath", "compileClasspath", "testRuntimeClasspath")
ERRORS = {"not_run", "input_missing", "tool_failed", "network_failed", "database_failed",
          "parse_failed", "scope_unknown"}
SHA = re.compile(r"[0-9a-f]{40}")
HASH = re.compile(r"[0-9a-f]{64}")
MAX_BYTES = 8 * 1024 * 1024
MAX_JSON_DEPTH = 64
MAX_JSON_TOKENS = 150000
ATOM = re.compile(r"[A-Za-z0-9_@.+:/-]{1,240}")
ID = re.compile(r"[A-Za-z0-9][A-Za-z0-9_.-]{0,199}")
FILES = {"web": ("apps/web/package.json", "apps/web/package-lock.json"),
         "nlp": ("nlp/requirements.txt", "nlp/requirements.lock",
                 "nlp/requirements-dev.txt", "nlp/Dockerfile"),
         "backend": ("apps/api/build.gradle", "apps/api/settings.gradle",
                     "apps/api/gradle/wrapper/gradle-wrapper.properties")}


class InputError(ValueError):
    """Diagnostics contain fixed codes, never untrusted input or absolute paths."""


def require(ok, code):
    if not ok:
        raise InputError(code)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def canonical(value):
    return json.dumps(value, sort_keys=True, ensure_ascii=False, separators=(",", ":")).encode("utf-8")


def pairs_unique(pairs):
    out = {}
    for key, value in pairs:
        require(key not in out, "DUPLICATE_JSON_KEY")
        out[key] = value
    return out


def loads(data):
    require(isinstance(data, (str, bytes)) and len(data) <= MAX_BYTES, "JSON_SIZE_LIMIT")
    # Bound nesting/tokens before json.loads allocates the object tree.
    try:
        text = data.decode("utf-8") if isinstance(data, bytes) else data
    except UnicodeError:
        raise InputError("INVALID_JSON") from None
    depth, tokens, quoted, escaped = 0, 0, False, False
    for char in text:
        if quoted:
            if escaped:
                escaped = False
            elif char == "\\":
                escaped = True
            elif char == '"':
                quoted = False
        elif char == '"':
            quoted = True
        elif char in "[{":
            depth += 1
            tokens += 1
            require(depth <= MAX_JSON_DEPTH, "JSON_DEPTH_LIMIT")
        elif char in "]}":
            depth -= 1
        elif char in ",:":
            tokens += 1
        require(tokens <= MAX_JSON_TOKENS, "JSON_TOKEN_LIMIT")
    try:
        return json.loads(data, object_pairs_hook=pairs_unique,
                          parse_constant=lambda _: (_ for _ in ()).throw(InputError("INVALID_JSON")))
    except (ValueError, UnicodeError, TypeError, RecursionError):
        raise InputError("INVALID_JSON") from None


def checked_path(path):
    """Refuse existing symlinks/reparse ancestors; no path is taken from a manifest."""
    p = Path(path).absolute()
    require(".." not in p.parts, "PATH_TRAVERSAL")
    for item in (*reversed(p.parents), p):
        try:
            meta = item.lstat()
        except FileNotFoundError:
            continue
        require(not stat.S_ISLNK(meta.st_mode) and not (
            getattr(meta, "st_file_attributes", 0) & getattr(stat, "FILE_ATTRIBUTE_REPARSE_POINT", 0x400)),
            "LINK_OR_REPARSE_REFUSED")
    return p


def read_file(path):
    p = checked_path(path)
    require(p.is_file(), "INPUT_MISSING_OR_LINK")
    flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_BINARY", 0)
    with os.fdopen(os.open(p, flags), "rb") as stream:
        before = os.fstat(stream.fileno())
        require(stat.S_ISREG(before.st_mode) and before.st_size <= MAX_BYTES, "INPUT_SIZE_LIMIT")
        data = stream.read(MAX_BYTES + 1)
        after = os.fstat(stream.fileno())
    checked_path(p)
    current = p.stat()
    require(len(data) <= MAX_BYTES, "INPUT_SIZE_LIMIT")
    require((before.st_dev, before.st_ino, before.st_size, before.st_mtime_ns) ==
            (after.st_dev, after.st_ino, after.st_size, after.st_mtime_ns) and
            (after.st_dev, after.st_ino) == (current.st_dev, current.st_ino), "INPUT_CHANGED")
    return data


def git(root, *args):
    root = Path(root).resolve()
    git_path = root / ".git"
    command = ["git", "-c", "safe.directory=" + str(root)]
    # Windows-created worktrees record an absolute Windows gitdir; map on WSL.
    if os.name != "nt" and git_path.is_file():
        location = git_path.read_text(encoding="utf-8").strip().removeprefix("gitdir: ")
        if re.match(r"^[A-Za-z]:[/\\]", location):
            location = "/mnt/" + location[0].lower() + "/" + location[3:].replace("\\", "/")
        command += ["--git-dir=" + location, "--work-tree=" + str(root)]
    command += ["-C", str(root), *args]
    try:
        return subprocess.run(command, check=True, stdout=subprocess.PIPE,
                              stderr=subprocess.DEVNULL, timeout=15).stdout
    except (OSError, subprocess.SubprocessError):
        raise InputError("SOURCE_GIT_UNAVAILABLE") from None


def source_inputs(root, service, source):
    require(isinstance(source, str) and SHA.fullmatch(source), "INVALID_SOURCE_SHA")
    require(git(root, "rev-parse", "HEAD").decode().strip() == source, "SOURCE_HEAD_MISMATCH")
    hashes = {}
    for name in FILES[service]:
        data = read_file(Path(root) / name)
        committed = git(root, "show", source + ":" + name)
        # Git autocrlf changes checkout line endings; hash the exact bytes read below.
        require(data.replace(b"\r\n", b"\n") == committed.replace(b"\r\n", b"\n"),
                "SOURCE_FILE_CHANGED")
        hashes[name] = digest(data)
    return hashes


def valid_version(version, ecosystem):
    if not isinstance(version, str) or len(version) > 120:
        return False
    patterns = {
        "npm": r"[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?(?:\+[A-Za-z0-9.-]+)?",
        "PyPI": r"(?:[0-9]+!)?[0-9]+(?:\.[0-9]+)*(?:(?:a|b|rc)[0-9]+)?"
                r"(?:[.-]?post[0-9]+)?(?:[.-]?dev[0-9]+)?(?:\+[A-Za-z0-9]+(?:[._-][A-Za-z0-9]+)*)?",
        "Maven": r"[0-9][A-Za-z0-9_.+!-]*",
    }
    return ecosystem in patterns and re.fullmatch(patterns[ecosystem], version) is not None


def lock_slot(path):
    pattern = r"(?:node_modules/(?:@[A-Za-z0-9_.-]+/)?[A-Za-z0-9_.-]+/)*node_modules/((?:@[A-Za-z0-9_.-]+/)?[A-Za-z0-9_.-]+)"
    match = re.fullmatch(pattern, path) if isinstance(path, str) else None
    require(match is not None, "INVALID_LOCK_ENTRY")
    return match[1]


def package(name, version, ecosystem, relation="unknown", **extra):
    require(isinstance(name, str) and ATOM.fullmatch(name) and not name.startswith(("/", ".")),
            "INVALID_PACKAGE_NAME")
    patterns = {"npm": r"(?:@[A-Za-z0-9_.-]+/)?[A-Za-z0-9_.-]+",
                "PyPI": r"[A-Za-z0-9_.-]+", "Maven": r"[A-Za-z0-9_.-]+:[A-Za-z0-9_.-]+"}
    require(ecosystem in patterns and re.fullmatch(patterns[ecosystem], name), "INVALID_PACKAGE_NAME")
    require(valid_version(version, ecosystem), "UNRESOLVED_VERSION")
    return {"name": name, "version": version, "ecosystem": ecosystem,
            "relation": relation, **extra}


def web_packages(root):
    meta = loads(read_file(Path(root) / FILES["web"][0]))
    lock = loads(read_file(Path(root) / FILES["web"][1]))
    require(lock.get("lockfileVersion") in (2, 3), "UNSUPPORTED_LOCK")
    require(isinstance(meta, dict) and isinstance(lock, dict), "INVALID_LOCK")
    entries = lock.get("packages")
    require(isinstance(entries, dict) and isinstance(entries.get(""), dict), "INVALID_LOCK")
    require(all(meta.get(k) == lock.get(k) == entries[""].get(k) and isinstance(meta.get(k), str)
                for k in ("name", "version")), "LOCK_IDENTITY_MISMATCH")
    direct = set()
    for section in ("dependencies", "devDependencies", "optionalDependencies"):
        require(meta.get(section, {}) == entries[""].get(section, {}), "LOCK_DECLARATION_MISMATCH")
        require(isinstance(meta.get(section, {}), dict), "INVALID_DECLARATIONS")
        direct.update(meta.get(section, {}))
    out = []
    for path, item in entries.items():
        if not path:
            continue
        require(isinstance(item, dict) and "/node_modules/" in "/" + path and
                ".." not in path.split("/") and "\\" not in path, "INVALID_LOCK_ENTRY")
        slot = lock_slot(path)
        require(not item.get("link"), "LOCAL_LINK_UNSUPPORTED")
        resolved = item.get("resolved", "")
        require(isinstance(resolved, str) and resolved.startswith("https://registry.npmjs.org/"),
                "NON_REGISTRY_PACKAGE_UNSUPPORTED")
        name = item.get("name") or slot
        require(resolved.startswith("https://registry.npmjs.org/" + name + "/-/"),
                "REGISTRY_COORDINATE_MISMATCH")
        for flag in ("dev", "optional"):
            require(flag not in item or type(item[flag]) is bool, "INVALID_PACKAGE_FLAGS")
        out.append(package(name, item.get("version"), "npm",
                           "direct" if path == "node_modules/" + slot and slot in direct else "transitive",
                           lock_path=path, requested_name=slot,
                           development=bool(item.get("dev")), optional=bool(item.get("optional")),
                           platform={"os": item.get("os", []), "cpu": item.get("cpu", [])}))
    require(all("node_modules/" + n in entries for n in direct), "DIRECT_PACKAGE_MISSING")
    return out, ["Lockfile inventory including dev/optional and all recorded platforms; not installed ARM64 inventory."]


def pinned_lines(data, allow_markers=False):
    out = {}
    for line in data.decode("utf-8").splitlines():
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        if ";" in line:
            require(allow_markers, "UNSUPPORTED_REQUIREMENT")
            line, marker = line.split(";", 1)
            require(re.fullmatch(r"""[A-Za-z0-9_ !='"().-]+""", marker), "UNSUPPORTED_MARKER")
            line = line.strip()
        match = re.fullmatch(r"([A-Za-z0-9_.-]+)==([A-Za-z0-9_.+!-]+)", line)
        require(match is not None, "UNSUPPORTED_REQUIREMENT")
        name = re.sub(r"[-_.]+", "-", match[1]).lower()
        require(name not in out or out[name] == match[2], "CONFLICTING_PIN")
        out[name] = match[2]
    return out


def nlp_packages(root):
    def read(name):
        return read_file(Path(root) / "nlp" / name)
    direct = pinned_lines(read("requirements.txt"))
    pins = pinned_lines(read("requirements.lock"), allow_markers=True)
    for name, version in direct.items():
        require(pins.get(name) == version, "NLP_LOCK_MISMATCH")
    dev = read("requirements-dev.txt").decode("utf-8").splitlines()
    require(dev and dev[0].strip() == "-r requirements.lock", "UNSUPPORTED_DEV_INCLUDE")
    devpins = pinned_lines(("\n".join(dev[1:])).encode())
    # Read the fixed CPU torch pin from the actual Dockerfile, never guess it.
    torch = re.findall(r"pip install --no-cache-dir torch==([0-9.]+) --index-url https://download.pytorch.org/whl/cpu",
                       read("Dockerfile").decode("utf-8"))
    require(len(torch) == 1, "TORCH_PIN_UNCONFIRMED")
    require("torch" not in pins, "TORCH_DUPLICATE")
    out = [package(n, v, "PyPI", "direct" if n in direct else "transitive",
                   development=False) for n, v in sorted(pins.items())]
    out.append(package("torch", torch[0], "PyPI", "direct", development=False,
                       distribution_source="pytorch-cpu", coordinate_status="candidate"))
    # Preserve dev overrides as separate candidate versions; do not claim a resolved union.
    out += [package(n, v, "PyPI", "direct", development=True) for n, v in sorted(devpins.items())]
    return out, ["PARTIAL: all marker-conditional universal pins and Docker CPU torch; markers not evaluated for installed environment.",
                 "Dev-only transitive dependencies, native bundled libraries, platform markers and model weights unverified.",
                 "Lock lacks hashes; CPU wheel identity/local-version mapping is unverified."]


def backend_packages(root, evidence, source, inputs):
    require(evidence is not None, "BACKEND_INPUT_MISSING")
    base = Path(evidence)
    receipt = loads(read_file(base / "scope.json"))
    require(isinstance(receipt, dict) and isinstance(receipt.get("graphs"), dict) and
            set(receipt["graphs"]) == set(CONFIGS), "GRAPH_CONFIGURATIONS_MISSING_OR_EXTRA")
    require(receipt.get("source_commit") == source and receipt.get("source_inputs") == inputs,
            "GRAPH_SOURCE_MISMATCH")
    require(receipt.get("task") == "n12ExportGraphs" and
            SHA.fullmatch(receipt.get("tool_commit", "")), "GRAPH_PROVENANCE_MISSING")
    spec = importlib.util.spec_from_file_location(
        "dependency_n12", Path(__file__).resolve().parents[1] / "infra/scripts/n12_audit.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    out, hashes, unresolved = [], {}, 0
    for conf in CONFIGS:
        raw = read_file(base / (conf + ".json"))
        hashes[conf] = digest(raw)
        require(receipt.get("graphs", {}).get(conf) == hashes[conf], "GRAPH_HASH_MISMATCH")
        graph = loads(raw)
        try:
            module.validate_graph(graph)
        except (ValueError, KeyError, TypeError):
            raise InputError("GRAPH_INVALID") from None
        require(graph["configuration"] == conf, "GRAPH_CONFIGURATION_MISMATCH")
        direct = {e["selected"] for e in graph["edges"] if e["direct"] and not e["constraint"]}
        unresolved += sum(e["failure"] is not None for e in graph["edges"])
        for c in graph["components"]:
            require(c["kind"] != "unknown", "GRAPH_UNKNOWN_COMPONENT")
            if c["kind"] == "module":
                out.append(package(c["group"] + ":" + c["name"], c["version"], "Maven",
                                   "direct" if c["id"] in direct else "transitive", configuration=conf))
    return out, ["Resolved graph components; BOM/constraints included, not deployed JAR count.",
                 "Collector receipt requires independent provenance review; hashes are not an attestation."], {
                     "graphs": hashes, "unresolved": unresolved, "tool_commit": receipt["tool_commit"],
                     "collector_approval": "unverified"}


def prepare(root, service, source, evidence=None):
    require(service in FILES, "INVALID_SERVICE")
    hashes = source_inputs(root, service, source)
    extra = {}
    if service == "backend":
        packages, limits, extra = backend_packages(root, evidence, source, hashes)
    else:
        packages, limits = (web_packages if service == "web" else nlp_packages)(root)
    require(packages, "EMPTY_PACKAGE_INPUT")
    # One query per ecosystem/name/version; metadata retains occurrences/configurations.
    query = {tuple(p[k] for k in ("ecosystem", "name", "version")) for p in packages}
    scan_input = {"results": [{"packages": [
        {"package": dict(zip(("ecosystem", "name", "version"), key))} for key in sorted(query)]}]}
    value = {"schema": 1, "service": service, "source_commit": source, "inputs": hashes,
            "tool": TOOL, "scope": "partial" if service == "nlp" or extra.get("unresolved") else "inventory",
            "limitations": limits, "packages": packages, "scan_input": scan_input,
            "scan_input_sha256": digest(canonical(scan_input)), "provenance": extra}
    require(source_inputs(root, service, source) == hashes, "SOURCE_CHANGED_DURING_PREPARE")
    validate_prepared(value)
    return value


def identity(p):
    require(isinstance(p, dict), "INVALID_PACKAGE")
    key = tuple(p.get(k) for k in ("ecosystem", "name", "version"))
    require(all(isinstance(v, str) for v in key), "INVALID_PACKAGE")
    return key


def clean_id(value):
    require(isinstance(value, str) and ID.fullmatch(value), "INVALID_ADVISORY_ID")
    return value


def valid_severity(kind, score):
    if not isinstance(score, str) or len(score) > 240:
        return False
    definitions = {
        "CVSS_V2": ("", {"AV": "LAN", "AC": "HML", "Au": "MSN", "C": "NPC", "I": "NPC", "A": "NPC"}),
        "CVSS_V3": (("CVSS:3.0/", "CVSS:3.1/"),
                    {"AV": "NALP", "AC": "LH", "PR": "NLH", "UI": "NR", "S": "UC",
                     "C": "NLH", "I": "NLH", "A": "NLH"}),
        "CVSS_V4": ("CVSS:4.0/", {"AV": "NALP", "AC": "LH", "AT": "NP", "PR": "NLH",
                    "UI": "NPA", "VC": "HLN", "VI": "HLN", "VA": "HLN", "SC": "HLN", "SI": "HLN", "SA": "HLN"}),
    }
    if kind not in definitions:
        return False
    prefix, required = definitions[kind]
    if prefix:
        prefixes = prefix if isinstance(prefix, tuple) else (prefix,)
        chosen = next((p for p in prefixes if score.startswith(p)), None)
        if chosen is None:
            return False
        score = score[len(chosen):]
    metrics = {}
    for token in score.split("/"):
        parts = token.split(":")
        if len(parts) != 2 or parts[0] in metrics or not re.fullmatch(r"[A-Za-z0-9]+", parts[1]):
            return False
        metrics[parts[0]] = parts[1]
    # Do not label arbitrary free text as a valid CVSS score.
    optional = {
        "CVSS_V2": {"E": "ND U POC F H", "RL": "ND OF TF W U", "RC": "ND UC UR C",
                    "CDP": "ND N L LM MH H", "TD": "ND N L M H", "CR": "ND L M H",
                    "IR": "ND L M H", "AR": "ND L M H"},
        "CVSS_V3": {"E": "X U P F H", "RL": "X O T W U", "RC": "X U R C",
                    "CR": "X L M H", "IR": "X L M H", "AR": "X L M H",
                    "MAV": "X N A L P", "MAC": "X L H", "MPR": "X N L H",
                    "MUI": "X N R", "MS": "X U C", "MC": "X N L H", "MI": "X N L H", "MA": "X N L H"},
        "CVSS_V4": {"E": "X A P U", "CR": "X H M L", "IR": "X H M L", "AR": "X H M L",
                    "MAV": "X N A L P", "MAC": "X L H", "MAT": "X N P", "MPR": "X N L H",
                    "MUI": "X N P A", "MVC": "X H L N", "MVI": "X H L N", "MVA": "X H L N",
                    "MSC": "X H L N", "MSI": "X H L N S", "MSA": "X H L N S",
                    "S": "X N P", "AU": "X N Y", "R": "X A U I", "V": "X D C", "RE": "X L M H",
                    "U": "X Clear Green Amber Red"},
    }
    return (set(metrics) <= set(required) | set(optional[kind]) and
            all(k in metrics and len(metrics[k]) == 1 and metrics[k] in allowed for k, allowed in required.items()) and
            all(v in optional[kind][k].split() for k, v in metrics.items() if k not in required))


def suppressed_findings(row):
    """OSV 2.7.1 may exit 0 for only unimportant/uncalled vulnerability groups."""
    ids = {v["id"] for v in row.get("vulnerabilities", [])}
    covered = set()
    for group in row.get("groups", []):
        require(isinstance(group, dict) and isinstance(group.get("ids"), list), "INVALID_GROUP")
        analysis = group.get("experimental_analysis", {})
        require(isinstance(analysis, dict), "INVALID_ANALYSIS")
        if not analysis:
            continue
        require(all(isinstance(a, dict) and type(a.get("called")) is bool and
                    type(a.get("unimportant", False)) is bool for a in analysis.values()), "INVALID_ANALYSIS")
        if all(not a["called"] for a in analysis.values()) or all(a.get("unimportant", False) for a in analysis.values()):
            covered.update(group["ids"])
    return ids <= covered


def findings(vulns, pkg):
    """Merge only explicit overlapping ID/alias sets, within one package/version."""
    groups = []
    for v in vulns:
        require(isinstance(v, dict), "INVALID_ADVISORY")
        aliases = v.get("aliases", [])
        require(isinstance(aliases, list), "INVALID_ALIASES")
        ids = {clean_id(v.get("id"))} | {clean_id(a) for a in aliases}
        matched = [g for g in groups if g["ids"] & ids]
        require(not v.get("withdrawn"), "WITHDRAWN_ADVISORY_UNSUPPORTED")
        rows = [v]
        for g in matched:
            ids |= g["ids"]
            rows += g["rows"]
            groups.remove(g)
        groups.append({"ids": ids, "rows": rows})
    out = []
    for g in groups:
        severity, fixed = set(), set()
        for row in g["rows"]:
            require(isinstance(row.get("severity", []), list), "INVALID_SEVERITY")
            for item in row.get("severity", []):
                require(isinstance(item, dict), "INVALID_SEVERITY")
                kind, score = item.get("type"), item.get("score")
                require(valid_severity(kind, score), "INVALID_SEVERITY")
                severity.add((kind, score))
            affected = row.get("affected", [])
            require(isinstance(affected, list), "INVALID_AFFECTED")
            for a in affected:
                require(isinstance(a, dict), "INVALID_AFFECTED")
                ap = a.get("package", {})
                require(isinstance(ap, dict), "INVALID_AFFECTED_PACKAGE")
                if ap.get("name") != pkg["name"] or ap.get("ecosystem") != pkg["ecosystem"]:
                    continue
                require(isinstance(a.get("ranges", []), list), "INVALID_RANGES")
                for r in a.get("ranges", []):
                    require(isinstance(r, dict) and r.get("type") in ("SEMVER", "ECOSYSTEM", "GIT")
                            and isinstance(r.get("events", []), list), "INVALID_RANGES")
                    if r["type"] == "GIT":
                        continue  # A commit fix is not a package release version.
                    for event in r.get("events", []):
                        require(isinstance(event, dict), "INVALID_EVENT")
                        if "fixed" in event:
                            val = event["fixed"]
                            require(valid_version(val, pkg["ecosystem"]), "INVALID_FIX")
                            fixed.add(val)
        ids = sorted(g["ids"])
        out.append({"ids": ids, "severity": [{"type": t, "score": s, "source": "OSV severity"}
                                            for t, s in sorted(severity)],
                    "severity_label": "unknown", "fixed_versions": sorted(fixed),
                    "fix_selection": "unverified", "source": ["https://osv.dev/vulnerability/" + x for x in ids]})
    return out


def result_status(state, report=None):
    return {"status": state, "findings": [] if report is None else report,
            "license_review_complete": False}


def validate_prepared(value):
    require(isinstance(value, dict) and set(value) == {
        "schema", "service", "source_commit", "inputs", "tool", "scope", "limitations",
        "packages", "scan_input", "scan_input_sha256", "provenance"}, "INVALID_PREPARED")
    require(type(value["schema"]) is int and value["schema"] == 1 and
            value["service"] in FILES and value["tool"] == TOOL, "INVALID_PREPARED")
    require(isinstance(value["source_commit"], str) and SHA.fullmatch(value["source_commit"]),
            "INVALID_SOURCE_SHA")
    require(isinstance(value["inputs"], dict) and set(value["inputs"]) == set(FILES[value["service"]]),
            "INVALID_INPUT_SCOPE")
    require(all(isinstance(x, str) and HASH.fullmatch(x) for x in value["inputs"].values()),
            "INVALID_INPUT_HASH")
    require(value["service"] != "nlp" or value["scope"] == "partial", "NLP_SCOPE_MUST_BE_PARTIAL")
    require(value["scope"] in ("partial", "inventory") and
            isinstance(value["limitations"], list) and value["limitations"], "INVALID_SCOPE")
    for text in value["limitations"]:
        require(isinstance(text, str) and len(text) <= 300 and
                not re.search(r"(?:[A-Za-z]:[\\/]|/home/|/Users/|https?://|token|password)", text, re.I),
                "UNSAFE_LIMITATION")
    require(isinstance(value["packages"], list) and value["packages"], "EMPTY_PACKAGE_INPUT")
    for row in value["packages"]:
        require(isinstance(row, dict) and set(row) <= {
            "name", "version", "ecosystem", "relation", "development", "optional", "platform", "configuration",
            "lock_path", "requested_name", "distribution_source", "coordinate_status"},
            "INVALID_PACKAGE_FIELDS")
        package(row.get("name"), row.get("version"), row.get("ecosystem"))
        require(row.get("ecosystem") == {"web": "npm", "nlp": "PyPI", "backend": "Maven"}[value["service"]],
                "INVALID_ECOSYSTEM")
        require(row.get("relation") in ("direct", "transitive", "unknown"), "INVALID_RELATION")
        for field in ("development", "optional"):
            if field in row:
                require(type(row[field]) is bool, "INVALID_PACKAGE_FLAGS")
        if "lock_path" in row or "requested_name" in row:
            require(value["service"] == "web" and
                    lock_slot(row.get("lock_path")) == row.get("requested_name"), "INVALID_LOCK_OCCURRENCE")
        if "distribution_source" in row or "coordinate_status" in row:
            require(value["service"] == "nlp" and row["name"] == "torch" and
                    row.get("distribution_source") == "pytorch-cpu" and
                    row.get("coordinate_status") == "candidate", "INVALID_DISTRIBUTION_SOURCE")
        if "configuration" in row:
            require(row["configuration"] in CONFIGS, "INVALID_CONFIGURATION")
        if "platform" in row:
            require(isinstance(row["platform"], dict) and set(row["platform"]) == {"os", "cpu"},
                    "INVALID_PLATFORM")
            for values in row["platform"].values():
                require(isinstance(values, list) and all(isinstance(x, str) and
                        re.fullmatch(r"!?[a-z0-9_-]{1,30}", x) for x in values), "INVALID_PLATFORM")
    query = sorted({identity(p) for p in value["packages"]})
    expected = {"results": [{"packages": [
        {"package": dict(zip(("ecosystem", "name", "version"), key))} for key in query]}]}
    require(value["scan_input"] == expected and value["scan_input_sha256"] == digest(canonical(expected)),
            "PREPARED_INPUT_MISMATCH")


def normalize(prepared, raw, receipt):
    """Receipt is operator evidence, not authenticated proof of remote execution."""
    validate_prepared(prepared)
    require(isinstance(receipt, dict), "INVALID_RECEIPT")
    require(receipt.get("exit_code") is None or type(receipt["exit_code"]) is int, "INVALID_EXIT_CODE")
    require(receipt.get("outcome") in ERRORS | {"completed"}, "INVALID_OUTCOME")
    outcome = receipt["outcome"]
    base = {"schema": 1, "service": prepared["service"], "source_commit": prepared["source_commit"],
            "tool": TOOL, "inputs": prepared["inputs"], "scope": prepared["scope"],
            "limitations": prepared["limitations"], "tool_exit_code": receipt.get("exit_code"),
            "started_at": None, "ended_at": None, "provenance_verified": False,
            "source_hash_linkage_verified": False, "execution_status": "not_confirmed",
            "coverage_status": "unverified", "finding_status": "unverified",
            "policy_status": "blocked_incomplete"}
    if outcome != "completed":
        return {**base, **result_status(outcome)}
    require(receipt.get("source_commit") == prepared["source_commit"] and
            receipt.get("prepared_sha256") == digest(canonical(prepared)) and
            receipt.get("raw_sha256") == digest(raw) and receipt.get("tool_version") == TOOL["version"],
            "RESULT_PROVENANCE_MISMATCH")
    for field in ("started_at", "ended_at"):
        try:
            val = datetime.fromisoformat(receipt[field].replace("Z", "+00:00"))
            require(val.tzinfo is not None, "INVALID_TIME")
            base[field] = val.astimezone(timezone.utc).isoformat()
        except (KeyError, ValueError, TypeError, AttributeError):
            raise InputError("INVALID_TIME") from None
    require(base["started_at"] <= base["ended_at"], "INVALID_TIME_ORDER")
    code = receipt.get("exit_code")
    require(type(code) is int, "INVALID_EXIT_CODE")
    if code not in (0, 1):
        return {**base, **result_status("input_missing" if code == 128 else "tool_failed")}
    data = loads(raw)
    require(isinstance(data, dict) and isinstance(data.get("results"), list), "INVALID_RESULTS")
    expected = {identity(p) for p in prepared["packages"]}
    seen, report, suppressed = set(), [], []
    for source in data["results"]:
        require(isinstance(source, dict) and isinstance(source.get("packages"), list), "INVALID_RESULTS")
        for row in source["packages"]:
            require(isinstance(row, dict), "INVALID_RESULTS")
            key = identity(row.get("package"))
            require(key in expected and key not in seen, "UNEXPECTED_OR_DUPLICATE_PACKAGE")
            seen.add(key)
            vulns = row.get("vulnerabilities", [])
            require(isinstance(vulns, list), "INVALID_VULNERABILITIES")
            rows = findings(vulns, row["package"])
            if rows:
                suppressed.append(suppressed_findings(row))
                occurrences = [p for p in prepared["packages"] if identity(p) == key]
                report.append({"package": dict(zip(("ecosystem", "name", "version"), key)), "occurrences": occurrences, "advisories": rows})
    require(seen == expected, "RESULT_SCOPE_INCOMPLETE")
    require(code == 0 or report, "EXIT_RESULT_MISMATCH")
    require(code != 0 or not report or all(suppressed), "EXIT_RESULT_MISMATCH")
    # OSV JSON has no authenticated per-package query-success ledger.
    # A matching inventory and caller-supplied receipt cannot prove full coverage.
    state = "partial"
    return {**base, **result_status(state, report), "source_hash_linkage_verified": True,
            "execution_status": "reported_completed", "coverage_status": "query_unverified",
            "finding_status": "found" if report else "none_reported",
            "inventory_packages": len(expected), "vulnerability_groups": sum(len(r["advisories"]) for r in report),
            "provenance_note": "Hash linkage only; collector approval, query coverage and execution authenticity unverified."}


def exit_code(result):
    return 0 if result["status"] in ("no_findings", "findings") else 2


def write_new(path, data):
    # Never overwrite existing evidence; restrictive creation, no parent creation/deletion.
    p = checked_path(path)
    payload = canonical(data) + b"\n"
    flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_BINARY", 0)
    with os.fdopen(os.open(p, flags, 0o600), "wb") as stream:
        stream.write(payload)


class FixedParser(argparse.ArgumentParser):
    def error(self, message):
        raise InputError("INVALID_ARGUMENTS")


def main(argv=None):
    parser = FixedParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    p = sub.add_parser("prepare")
    p.add_argument("--root", required=True)
    p.add_argument("--service", choices=tuple(FILES), required=True)
    p.add_argument("--source-sha", required=True)
    p.add_argument("--evidence")
    p.add_argument("--output", required=True)
    n = sub.add_parser("normalize")
    for arg in ("prepared", "raw", "receipt", "output"):
        n.add_argument("--" + arg, required=True)
    try:
        opts = parser.parse_args(argv)
        if opts.command == "prepare":
            value = prepare(opts.root, opts.service, opts.source_sha, opts.evidence)
            write_new(opts.output, value)
            print("INPUT_PREPARED_NOT_SCANNED")
            return 0
        prepared = loads(read_file(opts.prepared))
        receipt = loads(read_file(opts.receipt))
        validate_prepared(prepared)
        try:
            value = normalize(prepared, read_file(opts.raw), receipt)
        except InputError as exc:
            state = "scope_unknown" if str(exc) in (
                "RESULT_PROVENANCE_MISMATCH", "RESULT_SCOPE_INCOMPLETE",
                "UNEXPECTED_OR_DUPLICATE_PACKAGE", "EXIT_RESULT_MISMATCH") else "parse_failed"
            value = {"schema": 1, "service": prepared["service"],
                     "source_commit": prepared["source_commit"],
                     "error_code": str(exc), **result_status(state)}
        write_new(opts.output, value)
        print(value["status"])
        return exit_code(value)
    except InputError as exc:
        code = str(exc)
        state = "input_missing" if code in (
            "BACKEND_INPUT_MISSING", "INPUT_MISSING_OR_LINK", "EMPTY_PACKAGE_INPUT") else "scope_unknown"
        print(canonical({"error_code": code, **result_status(state)}).decode("utf-8"))
        return 2
    except (OSError, KeyError, TypeError, AttributeError, RecursionError, UnicodeError):
        print(canonical({"error_code": "AUDIT_INPUT_OR_RESULT_FAILED",
                         **result_status("tool_failed")}).decode("utf-8"))
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
