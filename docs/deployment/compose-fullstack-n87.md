# N01 full-stack launch and recovery

Use the existing official Linux/WSL launcher `infra/scripts/application_compose.py`.
The repository-root compose.yaml alone starts only PostgreSQL. Do not bypass the
PDF preflight to obtain a shorter command. Prepare reviewed images and independent
existing DB/PDF/NLP storage paths and keep the actual env file outside Git.

```sh
python3 -B infra/scripts/application_compose.py \
  --project-name ax-fullstack-unique --env-file /srv/ax/private/application.env \
  --allowed-root /srv/ax/pdf-only --protected-root /srv/ax/backups \
  --protected-root /srv/ax/development --nlp \
  up db api web nlp --detach --no-build --wait --wait-timeout 300
```

The fixed file list is compose.yaml + infra/compose/ci.yaml +
infra/compose/application.yaml + infra/compose/nlp.yaml, with profile nlp.
DB has no host port through this official path. API/web loopback ports, service
DNS, healthchecks, source manifest/model pins, offline cache and real UID/GID PDF
checks remain unchanged. Model images/caches are prerequisites, not an automatic
large download. Never substitute the HTTP stub for actual NLP readiness.

## Process restart policy

DB, API, web and optional NLP use `restart: unless-stopped`. An exited process is
restarted by Docker; a deliberate operator stop remains stopped. A failing
healthcheck alone does not trigger this policy. Incorrect source manifests or
incomplete caches still fail closed and may cause repeated NLP process exits;
stop that deployment and fix inputs instead of bypassing verification.

API health uses unauthenticated /api/auth/me=401; it does not prove database or NLP
readiness. Validate DB operations and /v1/ask separately. depends_on orders initial
startup only and does not guarantee later dependency recovery. Session state is
in API memory, so API restart may invalidate sessions; persistent DB/PDF data must
survive. /data/docs and /data/kb, input /kb snapshots and the API PDF store require
backups separate from PostgreSQL dumps.

## Verified and unverified boundaries

The previous PR evidence is historical. The N01 follow-up uses main ba8b9a7 in
WSL/Linux AMD64 with separate test resources; its external execution report records
actual results. This document does not declare actual NLP/model E2E, Docker daemon
restart, native macOS, ARM64 or browser automation complete.

The launcher currently supports a local Linux/WSL unix:///var/run/docker.sock.
Native macOS Docker Desktop socket/path mappings and UID behavior require separate
implementation/validation; do not relax the daemon/PDF guards to claim support.
A bare `docker compose up` at repository root is not the protected full-stack
entrypoint. Confirm with the issue owner whether the explicit, preflight-protected
command above satisfies the intended one-command acceptance criterion.
