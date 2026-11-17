"""Official db/api/web (+ optional NLP) creation entrypoint. Linux/WSL launch.

Only fixed Compose files and a restricted creation CLI are supported. Management
commands stay separate; direct Docker/Compose calls can bypass this preflight.
No .env is implicitly loaded and expanded config/secrets are never printed.
"""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys

from check_document_storage import StorageError, absolute, inspect_storage, uid_probe

PATH_KEYS = ("API_DOCUMENTS_HOST_DIR", "POSTGRES_DATA_DIR", "NLP_MODELS_HOST_DIR",
             "NLP_DATA_HOST_DIR", "NLP_KB_HOST_DIR")


def path_values(env_file, environ):
    """Strict literal subset ONLY for security-critical paths; fail on ambiguity.

    Other dotenv values (including secrets) are parsed solely by Compose. Shell
    environment has Compose's higher precedence. Reject path interpolation and
    escapes instead of guessing their meaning.
    """
    values = {}
    for line in env_file.read_text(encoding="utf-8-sig").splitlines():
        match = re.match(r"^\s*(?:export\s+)?([A-Za-z_][A-Za-z0-9_]*)\s*=(.*)$", line)
        if match and match[1] in PATH_KEYS:
            key, value = match.groups()
            if key in values:
                raise StorageError("environment: duplicate storage path key; use one literal value")
            value = value.strip()
            if value[:1] in ("'", '\"'):
                if len(value) < 2 or value[-1] != value[0]:
                    raise StorageError("environment: incomplete quoted storage path")
                value = value[1:-1]
            elif " #" in value:
                value = value.split(" #", 1)[0].rstrip()
            values[key] = value
    values.update({k: environ[k] for k in PATH_KEYS if k in environ})
    for value in values.values():
        if any(c in value for c in ("$", "\\", "\n", "\r", "\x00", "'", '\"')):
            raise StorageError("environment: use literal Linux paths without interpolation/escapes")
    return values


def execute(args, *, root=None, environ=None, render=subprocess.run,
            launch=subprocess.run, probe=uid_probe):
    root = Path(root or Path(__file__).resolve().parents[2])
    env = dict(os.environ if environ is None else environ)
    if any(k in env for k in ("COMPOSE_FILE", "COMPOSE_ENV_FILES", "COMPOSE_PROFILES",
                              "DOCKER_HOST", "DOCKER_CONTEXT")):
        raise StorageError("environment: unset Compose overrides and remote Docker selectors")
    env["COMPOSE_DISABLE_ENV_FILE"] = "1"
    env_file = Path(args.env_file).absolute()
    if not env_file.is_file():
        raise StorageError("env-file: explicit existing external environment file required")
    if root == env_file.parent or root in env_file.parents:
        raise StorageError("env-file: keep actual credentials outside the repository")
    values = path_values(env_file, env)
    db_only = bool(args.services) and set(args.services) == {"db"} and not args.nlp
    allowed_services = {"db"} if db_only else ({"db", "api", "web"} | ({"nlp"} if args.nlp else set()))
    if any(s not in allowed_services for s in args.services):
        raise StorageError("services: only db/api/web and explicitly enabled nlp are supported")
    if args.command == "run" and len(args.services) != 1:
        raise StorageError("run: exactly one service required; arbitrary run overrides are not accepted")
    needs_api = args.command != "config" and (
        not args.services or "api" in args.services or
        ("web" in args.services and not args.no_deps))
    checked = None
    if needs_api:
        if not args.protected_root:
            raise StorageError("protected-root: explicitly declare existing backup/development roots")
        protected = list(args.protected_root)
        for key in PATH_KEYS[1:]:
            if values.get(key):
                protected.append(str(absolute(values[key], root)))
        checked = inspect_storage(values.get("API_DOCUMENTS_HOST_DIR"),
                                  allowed_root=args.allowed_root, project_root=root,
                                  protected_roots=protected)
        env["API_DOCUMENTS_HOST_DIR"] = str(checked.path)
    files = ["compose.yaml", "infra/compose/ci.yaml"]
    if not db_only:
        files.append("infra/compose/application.yaml")
    if args.nlp:
        files.append("infra/compose/nlp.yaml")
    cmd = ["docker", "compose", "--project-directory", str(root),
           "--project-name", args.project_name, "--env-file", str(env_file)]
    for f in files:
        cmd += ["-f", str(root / f)]
    if args.nlp:
        cmd += ["--profile", "nlp"]
    if args.command == "config":
        result = render(cmd + ["config", "--quiet"], env=env, capture_output=True,
                        text=True, timeout=45, check=False)
        if result.returncode:
            raise StorageError("config: Compose rejected settings; inspect masked diagnostics separately")
        return 0
    result = render(cmd + ["config", "--format", "json"], env=env,
                    capture_output=True, text=True, timeout=45, check=False)
    if result.returncode:
        raise StorageError("config: Compose rejected settings; no launch")
    try:
        config = json.loads(result.stdout)
        if set(config["services"]) != allowed_services:
            raise StorageError("config: unexpected service inventory; no launch")
        if checked:
            api = config["services"]["api"]
            mounts = [v for v in api.get("volumes", []) if v.get("target") == "/data/documents"]
            if (len(mounts) != 1 or mounts[0].get("type") != "bind" or
                    mounts[0].get("source") != str(checked.path) or mounts[0].get("read_only", False)):
                raise StorageError("mount: rendered PDF bind differs from checked path; no launch")
            probe(checked, api["image"])
            checked.recheck()
    except (ValueError, KeyError, TypeError) as exc:
        raise StorageError("config: invalid rendered configuration; no launch") from exc
    # Freeze rendered settings in stdin: no env-file re-read, no secret temp file.
    launch_cmd = ["docker", "compose", "--project-directory", str(root),
                  "--project-name", args.project_name, "-f", "-"]
    if args.nlp:
        launch_cmd += ["--profile", "nlp"]
    launch_cmd += [args.command]
    if args.detach:
        launch_cmd += ["--detach"]
    if args.no_build:
        launch_cmd += ["--no-build"]
    if args.no_deps:
        launch_cmd += ["--no-deps"]
    if args.wait:
        launch_cmd += ["--wait", "--wait-timeout", str(args.wait_timeout)]
    launch_cmd += args.services
    if checked:
        checked.recheck()
    result = launch(launch_cmd, env=env, input=json.dumps(config), text=True,
                    capture_output=True, check=False)
    if result.returncode:
        raise StorageError("launch: Compose failed; inspect project-specific masked logs; no automatic retry/cleanup")
    return 0


def parser():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--env-file", required=True)
    p.add_argument("--project-name", required=True)
    p.add_argument("--allowed-root")
    p.add_argument("--protected-root", action="append", default=[])
    p.add_argument("--nlp", action="store_true")
    p.add_argument("command", choices=["config", "up", "create", "run"])
    p.add_argument("services", nargs="*")
    p.add_argument("--detach", action="store_true")
    p.add_argument("--no-build", action="store_true")
    p.add_argument("--no-deps", action="store_true")
    p.add_argument("--wait", action="store_true")
    p.add_argument("--wait-timeout", type=int, default=300)
    return p


def main():
    args = parser().parse_args()
    if not re.fullmatch(r"[a-z0-9][a-z0-9_-]*", args.project_name):
        parser().error("use a unique lowercase Compose project name")
    try:
        return execute(args)
    except (StorageError, OSError, subprocess.SubprocessError) as exc:
        # Do not print subprocess output, full config, environment or credentials.
        print(str(exc) if isinstance(exc, StorageError) else type(exc).__name__ + ": preflight/launch failed", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
