"""Explicit plan/apply NLP policy for an existing Compose DB. Default is read-only.

Never starts/stops containers, initializes data, changes existing passwords/owners,
or creates backend accounts. Apply requires explicit PUBLIC USAGE authorization.
"""
import argparse
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
POLICY = ROOT / "infra/postgres/nlp-permissions.sql"


def config(database, admin, backend_role, nlp_role="automation_portal_nlp", owner_role="automation_portal_nlp_owner",
           tables=(), public_roles=(), grant_future=False):
    names = [database, admin, backend_role, nlp_role, owner_role, *tables, *public_roles]
    if any(not re.fullmatch(r"[a-z_][a-z0-9_]{0,62}", name) for name in names):
        raise ValueError("Use simple lowercase PostgreSQL identifiers (max 63 ASCII characters).")
    if nlp_role == owner_role or {nlp_role, owner_role} & {admin, backend_role}:
        raise ValueError("NLP runtime/owner must be distinct from each other and existing admin/backend.")
    approved = sorted(set([backend_role, *public_roles]))
    if {nlp_role, owner_role} & set(approved):
        raise ValueError("NLP policy roles cannot be granted public schema access.")
    return dict(database=database, admin=admin, backend_role=backend_role, nlp_role=nlp_role,
                owner_role=owner_role, tables=sorted(set(tables)), public_roles=approved,
                grant_future=bool(grant_future))


def literal(value):
    if any(char in value for char in ("\x00", "\n", "\r")):
        raise ValueError("Multiline/NUL values are not accepted.")
    return "'" + value.replace("'", "''") + "'"


def redact(text, password):
    if password:
        # PostgreSQL CONTEXT may contain an SQL-quoted password, not its raw value.
        for value in sorted({password, password.replace("'", "''"),
                             json.dumps(password)[1:-1]}, key=len, reverse=True):
            text = text.replace(value, "[REDACTED]")
    return text


def build_sql(policy, *, apply=False, password="", allow_public_usage_revoke=False):
    if apply and not allow_public_usage_revoke:
        raise ValueError("Apply requires explicit --allow-public-usage-revoke authorization.")
    cfg = dict(policy, apply=apply)
    begin = "BEGIN;" if apply else "BEGIN READ ONLY;"
    # Unique delimiter cannot be closed by a supplied password/config value.
    delimiter = "$config_" + secrets.token_hex(16) + "$"
    while delimiter in password or delimiter in json.dumps(cfg):
        delimiter = "$config_" + secrets.token_hex(16) + "$"
    # A failed provisioning statement must not put credentials into server error logs.
    # Session-local only; successful-statement/audit logging is checked before sending secrets.
    error_logging = ("SET LOCAL log_min_error_statement='panic';\n"
                     "SET LOCAL log_error_verbosity='terse';\n") if apply and password else ""
    return (begin + "\nSET LOCAL standard_conforming_strings=on;\n"
            + "SET LOCAL search_path=pg_catalog;\nSET LOCAL lock_timeout='5s';\n"
            + "SET LOCAL statement_timeout='60s';\nSET LOCAL idle_in_transaction_session_timeout='60s';\n"
            + error_logging + "DO " + delimiter + " BEGIN\n"
            + "PERFORM set_config('ax.nlp_policy'," + literal(json.dumps(cfg)) + ",true);\n"
            + "PERFORM set_config('ax.nlp_password'," + literal(password if apply else "") + ",true);\n"
            + "END " + delimiter + ";\n" + POLICY.read_text(encoding="utf-8") + "\nCOMMIT;\n")


def execute(compose, policy, *, apply=False, password="", allow_public_usage_revoke=False, env=None):
    if apply:
        if not allow_public_usage_revoke:
            raise ValueError("Apply requires explicit --allow-public-usage-revoke authorization.")
        planned = execute(compose,policy,env=env)
        if planned['needs_new_password']:
            if len(password) < 32:
                raise ValueError("New NLP role needs NLP_DB_PASSWORD with at least 32 characters.")
            if not planned['password_logging_safe']:
                raise ValueError("SQL statement/audit logging may expose credentials; review before provisioning a new role.")
        else:
            password = ""  # Existing passwords are never transmitted or changed.
    payload = build_sql(policy, apply=apply, password=password,
                        allow_public_usage_revoke=allow_public_usage_revoke)
    shell = ('export PGPASSWORD="$POSTGRES_PASSWORD"; exec psql -h db -U "$POSTGRES_USER" '
             '-d "$POSTGRES_DB" -X -qAt -v ON_ERROR_STOP=1 -v VERBOSITY=verbose')
    result = subprocess.run(compose + ["exec", "-T", "db", "sh", "-c", shell], env=env, cwd=ROOT,
                            input=payload.encode(), capture_output=True, timeout=120)
    if result.returncode:
        raise RuntimeError(redact(result.stderr.decode("utf-8", errors="replace"), password))
    return json.loads(redact(result.stdout.decode("utf-8", errors="replace"), password))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--expect-database", required=True)
    parser.add_argument("--expect-admin", required=True)
    parser.add_argument("--backend-role", default="automation_portal")
    parser.add_argument("--nlp-role", default="automation_portal_nlp")
    parser.add_argument("--owner-role", default="automation_portal_nlp_owner")
    parser.add_argument("--table", action="append", default=[])
    parser.add_argument("--public-role", action="append", default=[])
    parser.add_argument("--grant-future", action="store_true")
    parser.add_argument("--compose-file", type=Path, default=ROOT / "compose.yaml")
    parser.add_argument("--env-file", type=Path)
    parser.add_argument("--project-name")
    parser.add_argument("--apply", action="store_true")
    parser.add_argument("--allow-public-usage-revoke", action="store_true")
    args = parser.parse_args()
    if args.apply and not args.project_name:
        parser.error("--apply requires an explicit --project-name; verify the intended Compose project first.")
    policy = config(args.expect_database,args.expect_admin,args.backend_role,args.nlp_role,args.owner_role,
                    args.table,args.public_role,args.grant_future)
    compose = ["docker", "compose", "-f", str(args.compose_file.resolve())]
    if args.env_file:
        compose += ["--env-file",str(args.env_file.resolve())]
    if args.project_name:
        compose += ["-p",args.project_name]
    report = execute(compose,policy,apply=args.apply,password=os.environ.get("NLP_DB_PASSWORD", ""),
                     allow_public_usage_revoke=args.allow_public_usage_revoke)
    print(json.dumps(report,ensure_ascii=False,indent=2))


if __name__ == "__main__":
    try:
        main()
    except (ValueError, RuntimeError, OSError, subprocess.TimeoutExpired) as error:
        message = str(error)
        password = os.environ.get("NLP_DB_PASSWORD", "")
        message = redact(message,password)
        print("ERROR: " + message,file=sys.stderr)
        sys.exit(1)
