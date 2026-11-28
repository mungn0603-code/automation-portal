## 현재 통합 기준과 검증 기록 — 2026-11-16

현재 통합 worktree HEAD와 이번 조회의 원격 main은 `1c73d0ea1345751689881e959911cad6a075f978`입니다.
아래의 `b2681f07`, `516de661`, `da651861`, `f9b581d` 등은 각 변경/시험 당시의 이력이며 현재 기준으로 일괄 치환하지 않습니다.

- **과거 완료 검증:** 이 통합 소스에서 PostgreSQL 17 Flyway V1~V17 적용·복원, Spring build/JUnit **1,094/1,094**, 저장소 스텁 기반 Spring E2E **33/33**, WSL 회귀 **233/233**, Windows **226 통과·Linux 전용 7 skip**. 이번 문서 작업에서 재실행하지 않았습니다.
- **이번 신규 검증:** 현재 소스로 웹 이미지를 빌드하고 격리 DB/API/web에서 `nginx -t` 및 HTTP **17/17** smoke 통과. 실행 ID `c527d872489f4525978b6a86f9658de8`. 페이지·SPA·정적 asset·프록시·쿠키·CORS·API 경로의 11m 초과 413을 확인했습니다. 브라우저 UI 자동화·ACTIVE 권한 전체·업무 기능 검증은 아닙니다.
HTTP smoke는 WSL/Linux AMD64 host의 loopback에서 실행했습니다. Windows 브라우저 렌더링·자동화 결과가 아닙니다.

- **미검증 유지:** 실제 NLP FastAPI E2E, NLP 검색 품질, 실제 NLP index 영속 복구, ARM64, 운영 환경. 스텁의 HTTP 성공을 실제 모델 검증으로 확대하지 않습니다.

manifest는 `b2681f07` 소스 기준에서 생성한 `app/**/*.py`와 `requirements.lock`의 내용/목록·개별·bundle SHA를 검사합니다. 해당 NLP tree는 현재 `1c73d0e`와 동일하며 이번에 manifest를 생성/갱신하지 않았습니다. Git HEAD, 원격 main, 당시 시험 HEAD 및 내용 manifest의 해시는 서로 다른 식별자입니다.

첫 smoke 시도는 external internal-network 구성에서 호스트 연결이 거부됐습니다. 서비스 health/`nginx -t` 성공과 별개인 시험망 문제로 기록을 보존했고, 새 일반 bridge/subnet·새 DB/PDF 경로로 바로잡아 위 17개 검사를 수행했습니다. 기능 코드·Compose를 수정하거나 기존 시험 DB를 재사용하지 않았습니다.

---

## Management fixture update at main 1c73d0e (model-free)

The same standalone stdlib fixture now supports authenticated `PUT /v1/kb`,
`POST /v1/index` multipart (`doc_id`, `title`, `file`) and `DELETE /v1/index/{doc_id}`.
`GET /health` is public and reports the last successfully applied `kb_revision`.
The old ask contract and Docker isolation remain. No Docker run was performed for this update.

Knowledge fixtures verify structural validation, reference checks, equal-revision idempotency,
409 STALE_REVISION and 500 KB_BUILD_FAILED with retained previous revision and retry.
Fault injection is a trusted Python constructor argument only; HTTP cannot enable it.
Index fixtures verify 401 authentication, 400 validation, 422 INVALID_FILE/NO_TEXT,
200 indexing/deletion and 404 NOT_FOUND. Spring accepts deletion 404 as idempotent;
those Java mappings/fencing/retry paths were pending in this initial preparation.
They subsequently passed the separately recorded 33-case Spring/stub E2E above; real NLP remains unverified.

Only synthetic bytes `%PDF-infra-text` and `%PDF-infra-no-text` select the positive/no-text
fixture branches. They are deliberately not real PDF files: this does not test PDF parsing,
page extraction, embeddings or chunking. Positive counts 1 page/1 chunk are fixed fixture data.
The fixture retains IDs, revision and counts in memory, never PDF/KB payloads or service tokens in logs.
Restart resets this ephemeral state. Runtime NLP persistence is a separate service concern.

Run `python -B -m unittest discover -s tests/infra -p 'test_nlp_management_stub.py' -v`
for loopback HTTP contract checks without Docker, DB, actual Spring or models.
Existing network probes still exercise ask/health only; new management coverage is in these
loopback tests, not a claim of a completed Docker/Spring management E2E.

---

# Updated fixture scope

Historical response-contract update baseline: integration HEAD b2681f07.
Current integration is 1c73d0e; bounded Content-Length/chunked transport has 28 additional regressions. Local fixture tests do
not execute Spring, models, Docker or the latest-main application. The older
transport trial below is historical and has not been rerun for this response change.
Common response fields are status, intent, confidence, answer, candidates, intents,
masked_query, context_used and guide. QA/DOC/SCREEN share type, label, text,
doc_title, page, quote, doc_id, path, qa_key, intent and score. DOC has no passages
wrapper. QA citations respect both allowlists; SCREEN remains independent of them.
candidate_selected=true is an answered acknowledgement with answer=null and empty
candidates/intents. Combining it with none_selected returns VALIDATION_ERROR.
A legacy intent request field is ignored by current application behavior.
Empty, whitespace-only and over-500-character queries return 400 VALIDATION_ERROR
with code/message/fieldErrors, matching the current NLP query validation messages.
The fixture does not reimplement real PII detection.
Guides (more/rephrase/contact) and context_used fixtures do not simulate inference.
Authentication still requires X-Service-Token except /health; failures are 401
NLP_UNAUTHORIZED with code/message/fieldErrors. Loopback tests validate those
contracts without actual Spring-to-NLP E2E.

# Docker-internal NLP fixture test: scope and execution guide

Historical Docker-internal test baseline: branch feat/infra/docker-compose-integration,
HEAD 516de6617d9f6200cda0375946dbef0305bab55b.
This documentation edit did not execute tests or change Docker resources.

A separately approved historical AMD64 run (project ax-nlp-stub-c8341cc213ca)
passed stub health, API-image DNS/TCP/HTTP and token checks, and JSON contracts.
That run is not a Spring-client test or a rerun at this HEAD.
Any new container execution must be scoped and authorized separately.

The API/web/DB trial ff98da963346 passed HTTP 11/11 and Flyway V1~V5 with all three
services healthy. It excluded NLP and does not prove Spring-to-NLP integration.
See [the web guide](react-spring-postgres-compose.md) for that trial's scope.
Actual NLP model startup, Spring Boot-to-real-NLP E2E and ARM64 remain unverified.
Spring-to-repository-stub E2E is separately verified above.

## Why this is a standalone test overlay

infra/compose/nlp-stub-test.yaml is deliberately NOT combined with compose.yaml,
application.yaml, ci.yaml or nlp.yaml. Merging with the application stack could
select existing DB mounts or replace an actual NLP service. This standalone file
contains no web, DB, Spring application startup, model cache or document storage.
Keep all other infrastructure work and actual environment files unchanged.

A NEW random Compose project scopes all test resources:
- nlp: runs the existing standard-library HTTP fixture on internal port 8000.
- api-probe: reuses the already-built API image and its user, overrides its Java
  entrypoint with Bash transport checks. Spring, Java and Flyway do NOT run.
- contract-probe: uses a Python image for full JSON fixture checks.
- One project-scoped internal bridge network: <project>_stub.
- No host ports, named volumes, external networks, DB credentials, docker.sock,
  model directories or writable host mounts. Each script mount is read-only.
- Container filesystems are read-only with private temporary /tmp tmpfs mounts.
- pull_policy=never and no build entries: missing local images fail, not download.
- The three 128 MiB limits are test budgets, not measured model sizing guidance.

This proves transport from the API IMAGE, not from the currently running API
container or the Spring HTTP client. Existing service containers are neither
recreated nor connected to the test network. Shared Docker VM CPU/memory can
still be affected by new workloads; stop if resources are inadequate.

## Preparation checks runnable now without containers

From the integration worktree:

python -B -m unittest discover -s tests/infra -p test_nlp_stub_compose.py -v

The tests parse Compose using NUL (/dev/null on Linux) and dummy process-only
variables, check isolated resources/mounts/entrypoints/required variables, parse
the Bash script without running it, and exercise the new Python contract probe
against a loopback fixture on an ephemeral host port. No image or model is
needed. Loopback success is NOT a Docker DNS, API-image or Spring test.

## Separate approval scope for actual execution

Before running any of the commands below, obtain explicit approval for:
1. Starting a NEW fixture container and two temporary probe containers.
2. Creating exactly one NEW project-scoped internal network.
3. Removing only those new containers and that new network after testing.
No model download/loading, image build/pull, DB startup, database access,
development environment-file edit or existing resource modification is included.

If either required local image is missing, report it and request separate image
preparation approval. Do not automatically pull/build. The API image must provide
Bash, getent and timeout. The Python image needs Python 3.10+ standard library,
not torch, FastAPI or NLP dependencies. Native AMD64/ARM64 behavior must be
reported separately; no platform override is configured.

## Procedure for a separately authorized new execution

Run from the integration worktree. PowerShell templates below change only new
test-specific process variables after runtime approval, never a real .env file.
First ensure NLP_STUB_API_IMAGE, NLP_STUB_PYTHON_IMAGE and NLP_STUB_TEST_TOKEN are
not already set in the current shell; otherwise stop and preserve them.

Select already-existing local image IDs/tags after read-only inspection:

docker image inspect --format '{{.Id}} {{.Architecture}} {{.Size}}' automation-portal-api:local
docker image inspect --format '{{.Id}} {{.Architecture}} {{.Size}}' python:3.12-slim

If present and appropriate, future process-only settings can be:

$nlpStubProject = "ax-nlp-stub-" + [guid]::NewGuid().ToString("N").Substring(0, 10)
$env:NLP_STUB_API_IMAGE = "automation-portal-api:local"
$env:NLP_STUB_PYTHON_IMAGE = "python:3.12-slim"
$env:NLP_STUB_TEST_TOKEN = python -B -c "import secrets; print(secrets.token_urlsafe(32))"

The token command assigns stdout to the variable; do not echo it or use shell
tracing. Use a NEW token for these fixtures, never the real service token.
Snapshot the selected image IDs/architecture without printing inspect environment.
Prefer those image IDs as variable values if tags could change during the test.
Use only the unique project name generated above. Before creating resources,
confirm no container or network already has that project's Compose label:

docker ps -a --filter "label=com.docker.compose.project=$nlpStubProject" --format '{{.ID}}'
docker network ls --filter "label=com.docker.compose.project=$nlpStubProject" --format '{{.ID}}'

Both outputs must be empty; otherwise select another new project and recheck.

1. Static parse without printing expanded token values:

docker compose --project-directory . --project-name "$nlpStubProject" --env-file NUL -f infra/compose/nlp-stub-test.yaml --profile nlp-stub-test config --quiet

2. AFTER APPROVAL ONLY, start just the fixture and wait for its actual health:

docker compose --project-directory . --project-name "$nlpStubProject" --env-file NUL -f infra/compose/nlp-stub-test.yaml --profile nlp-stub-test up --wait --wait-timeout 45 nlp

The healthcheck verifies the exact infra-stub-not-a-model fingerprint. A real NLP
service or incomplete startup is not accepted as fixture readiness.

3. Run the API-image transport probe. --no-deps prevents it starting other
services implicitly; the explicitly started fixture must already be healthy:

docker compose --project-directory . --project-name "$nlpStubProject" --env-file NUL -f infra/compose/nlp-stub-test.yaml --profile nlp-stub-test run --rm --no-deps api-probe

The Bash probe checks getent DNS, TCP and GET /health, then POST /v1/ask with
missing and mismatched tokens (401 NLP_UNAUTHORIZED) and a valid token (200).
It has a total 35-second bound and five-second response-read bounds. It prints
only fixed PASS/FAIL descriptions, not tokens, response bodies or questions.
This basic API-image check is not a full JSON parser or a Spring-client test.

4. Run the separate Python JSON-contract probe:

docker compose --project-directory . --project-name "$nlpStubProject" --env-file NUL -f infra/compose/nlp-stub-test.yaml --profile nlp-stub-test run --rm --no-deps contract-probe

It verifies:
- Token-free health with the fixture fingerprint.
- Missing/wrong token: HTTP 401, NLP_UNAUTHORIZED, fieldErrors=[].
- Valid-token answered, clarify, no_answer and pii_warning responses.
- masked_query on every status; canned synthetic email masking only.
- QA/DOC/SCREEN common evidence fields, clarification candidates and QA/DOC empty-list denial; SCREEN is independent.
- Validation-error body {code,message,fieldErrors}.
- No requirement for matched_question (still proposed in the API contract).

Fixtures use only fixture:* queries, fixture@example.invalid, QA-STUB and DOC-STUB.
No real PII is sent. Probe code suppresses raw responses and authenticated URLs.
A mismatch returns a nonzero exit; do not ignore failure or continue as success.

5. If a stage fails, record its exit code and only this project's ps/logs, without
container environment inspection, verbose HTTP headers or request-body logging.
Do not change the existing application to make this transport fixture pass.
Do not run full compose config without --quiet when real test secrets are set.

6. AFTER CLEANUP APPROVAL, remove only this unique project's test resources:

docker compose --project-directory . --project-name "$nlpStubProject" --env-file NUL -f infra/compose/nlp-stub-test.yaml --profile nlp-stub-test down

No --volumes, --rmi, prune, or global cleanup. Existing services/networks/volumes
must remain untouched. Clear only the three test variables you created, then
confirm existing application resource IDs/states were not changed. Do not keep
the test token in Git, screenshots, output files or real environment files.

On WSL/Linux use /dev/null instead of NUL and shell-appropriate temporary
variables. Never fall back to the repository .env.

## What each stage actually proves

| Stage | Result can establish | Cannot establish |
| --- | --- | --- |
| Preparation tests | YAML/static isolation, loopback HTTP fixture contract, shell syntax | Docker network, local image tools or actual API process |
| api-probe after approval | DNS/TCP/HTTP from the API image on the new network | Spring startup/client, sessions, user authorization |
| contract-probe after approval | JSON contracts over Docker-internal HTTP to the fixture | Real PII rules, model quality, Spring DB/history writes |
| Later Spring client tests | Actual headers, timeouts/error mapping, allowed lists, masked_query storage | Real-model behavior unless separately approved |

At that historical preparation HEAD no Spring NLP HTTP client was found. Main 1c73d0e now includes ask, knowledge and document clients; they have not been executed against this new management fixture. Later actual Spring integration needs
a separately approved isolated API+DB environment, finalized client behavior and
synthetic accounts/data; it must not reuse the development database.
The current frontend uses same-origin /api/auth requests; Nginx preserves /api.
Browser authentication is independent of this server-side fixture.
Real model inference and M1 ARM64 hardware verification remain separate tasks.

## PR #50 compatibility boundary (2026-11-16)

The isolated main baseline is 2b0bc6032e4685b5baa210c3d0f622dd8320dd01.
The management/ask routes and existing JSON fields are unchanged. The actual
Spring Qa DTO and NLP KbQa still omit similar_questions, although nlp-kb.md now
contains its future semantics. The model-free stub intentionally keeps the
implemented contract; it does not simulate unsupported list replacement/deletion,
expected-question retrieval, threshold quality, or NLP model behavior.
Historical Spring E2E 33/33 and web smoke 17/17 above were not rerun for PR #50.
For this infrastructure PR only, infrastructure generated the source manifest
under the team-approved bootstrap exception, preserving all integrity rules.
After merge, NLP owner regenerates/reviews it and owns subsequent source/lock
and manifest changes. Actual model E2E is still unverified: no reviewed local NLP
image or verified runtime model-cache path is available in this environment.
