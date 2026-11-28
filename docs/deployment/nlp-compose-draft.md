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

> API creation: use [the PDF storage preflight entrypoint](api-document-storage-preflight.md).
> Direct Compose up/run/start/restart commands below are historical or low-level
> examples and bypass the mandatory official launch checks. For deployment use
> application_compose.py up/create/run (with --nlp for the NLP overlay).
> create_host_path=false alone did not prevent missing-path creation in the
> observed WSL/Desktop environment; do not rely on it as a preflight.

## main 1c73d0e 통합 구성 변경 (실행 결과와 구분)

- 기본 `application.yaml`은 `NLP_KNOWLEDGE_SYNC_ENABLED=false`, `DOCUMENT_INDEX_ENABLED=false`입니다.
- `nlp.yaml`을 추가하면 두 값이 기본 true이고 `NLP_BASE_URL=http://nlp:8000`,
  Spring/NLP 양쪽에 동일한 `NLP_SERVICE_TOKEN`을 전달합니다. NLP 서비스 선택은 `--profile nlp`가 필요합니다.
  오버레이만 로드해도 API worker 설정은 적용되므로 NLP 준비 전에는 오버레이를 제외하세요.
- timeout은 실제 Spring 환경변수로 connect 3s, ask 10s, document 60s, knowledge 30s를 전달합니다.
  document/knowledge는 Spring client의 최소 30s 검증 조건을 지켜야 합니다.
- API PDF `/data/documents`는 필수 `API_DOCUMENTS_HOST_DIR`의 별도 영속 bind입니다.
  NLP `/data/docs`는 색인 데이터이고 원본 PDF 대체물이 아닙니다. `/data/kb`는 지식 revision 데이터입니다.
- PostgreSQL dump와 API 원본 PDF, NLP `/data/docs`·`/data/kb`를 같은 쓰기 중지 구간에서 보존합니다.
  복원 후 Spring DB revision과 `/health`의 `kb_revision`을 비교한 뒤 worker를 재개하세요.
  `/models`의 기존 검증·삭제 금지 정책은 유지합니다.
- UID 10001 권한 준비와 상세 일관성 절차는 [Spring/PostgreSQL 문서](spring-postgres-compose.md)를 참고하세요.
  이번 작업에서는 디렉터리 초기화·chown·실제 서비스 실행을 하지 않았습니다.
- 최신 관리 API fixture는 PUT /v1/kb, multipart POST /v1/index, DELETE /v1/index/{doc_id}를 지원합니다.
  fixture 코드 추가만으로 실행을 증명하지 않습니다. 이후 Spring 스텁 E2E·DB 결과는 상단 이력을 참조하고, 실제 모델·ARM64는 미검증입니다.
  아래 성공 기록은 당시 HEAD에만 해당합니다.

# Optional NLP Compose overlay (models pinned; real-model runtime not validated)

## Isolated real-model handoff

Use [the NLP execution test guide](nlp-isolated-runtime-test.md) for the official
launcher, resource gates, token checks and staged Spring/full-stack testing.
`NLP_MODELS_READ_ONLY` controls only the runtime `/models` bind: unset/`false`
preserves writable behavior, `true` mounts the complete cache read-only. `/kb`
remains read-only and `/data` writable. The separate cache initializer still
needs a NEW writable empty cache directory; this flag does not affect it.
Offline mode does not itself make a filesystem read-only. Full dependency/model
startup with a read-only cache remains a runtime test, not a static guarantee.


## Status and scope

Historical source-manifest generation baseline: b2681f07239dc3e50d2f94d57f5d57c9b59c041d.
Current integration/main is 1c73d0e; the NLP source tree is identical, so the existing content manifest matches.
See [the source policy](nlp-source-integrity.md). Runtime preflight checks exact
content equality for app/**/*.py and requirements.lock, without approval-state metadata.
The manifest is synchronized for that source under the team's 2026-11-15 authorization.
This is not an image build, real-model startup or deployment approval.
Models and revisions remain unchanged.
Historical trial ff98da963346 (before this source update) passed API/web/DB health, Flyway V1~V5 and HTTP 11/11
without NLP. That runtime trial was not repeated in this source-only change;
current unit/static results are reported separately.
Actual NLP model startup and Spring Boot-to-real-NLP E2E remain unverified.
The separately approved Spring/stub E2E passed 33/33; see the current-history section above.
See [the web guide](react-spring-postgres-compose.md) for current HTTP coverage and
[the fixture guide](nlp-stub-docker-test.md) for stub-only scope.

This overlay only prepares container configuration. The final embedding and
reranker models and revisions remain pinned in the section below.
NLP PostgreSQL/pgvector migration is not part of this configuration. The main Spring
HTTP clients already exist and their management flows passed the model-free stub E2E;
actual FastAPI/model execution remains unverified. Environment injection itself does not implement a client. Do not start real models on the current 3.78 GiB Docker
memory allocation. No image build, model download, container start, or database
change is part of static validation.

The source-policy update did not require Spring/NLP application changes. Current
application/PDF infrastructure changes are described in the current section above.
Nginx proxy_read_timeout remains 60 seconds; use the official preflight entrypoint
for current API creation rather than assuming historical direct-Compose commands enforce it.

## Contract and responsibility

Spring receives NLP_BASE_URL=http://nlp:8000 and NLP_SERVICE_TOKEN. The same
NLP_SERVICE_TOKEN is supplied to NLP, which checks X-Service-Token for POST
/v1/ask. Spring calculates user permissions, allowed_doc_ids and allowed_qa_keys
and stores masked_query. NLP owns personal-information masking. Do not add a
browser-facing /v1 proxy, VITE token, or browser-held service credential.

The overlay uses the project's existing default network. This provides internal
DNS nlp:8000, but is not an API-only network firewall: other containers on that
network can also reach NLP. No NLP host port is published. expose is metadata,
not access control. No PostgreSQL credentials or new schemas are added to NLP.

## Separate environment file: required values

Do not edit the development .env. Keep the new environment file outside the
repository and restrict access. Use it together with the existing isolated
application test settings, project name, and a distinct POSTGRES_DATA_DIR.

| Variable | Purpose |
| --- | --- |
| NLP_SERVICE_TOKEN | New random, server-only secret, shared by API and NLP; no checked-in default |
| NLP_IMAGE | Approved, already-built local image tag; architecture must match the test host |
| NLP_MODELS_HOST_DIR | Existing absolute directory for the complete model cache, mounted at /models |
| NLP_DATA_HOST_DIR | Separate existing absolute directory for /data/docs and /data/kb, mounted at /data |
| NLP_KB_HOST_DIR | Existing absolute CSV knowledge directory, mounted read-only at /kb |
| NLP_MEMORY_LIMIT | Approved memory budget; not determined by this draft |
| NLP_CPU_LIMIT | Approved CPU budget; not determined by this draft |
| NLP_HEALTH_START_PERIOD | Startup allowance measured after final model selection |

These three NLP directories must be distinct from each other, the repository,
and POSTGRES_DATA_DIR. create_host_path=false requests no directory creation; the observed Desktop/WSL
environment did not reliably honor it. It does not validate directory contents.
Prepare only new test directories after approval. Do not change existing mounts
or permissions. On WSL use absolute Linux paths accessible to its Docker engine;
on Windows use absolute paths shared with Docker Desktop.

NLP_IMAGE uses pull_policy=never and there is no build entry. Missing local images
fail instead of triggering an expensive pull/build. HF_HUB_OFFLINE=1 prevents
Hugging Face Hub downloads, and HF_HOME=/models persists its cache. Cache
preparation is now a separate initialization command documented below. Model names,
revisions and E5 prefix are pinned in the overlay; thresholds remain owned by NLP.
The runtime preflight refuses an old NLP image and an incomplete cache. Offline mode is NOT a model-free execution mode; an
incomplete cache fails startup. Do not start this draft until the selected image
and complete cache have been checked. HF_HOME may also contain Hub credentials;
do not commit or distribute them with cache archives.

/kb is read-only initial CSV knowledge and optional intent_definitions.yaml.
Latest main includes seed/dummy-pack/07_물어보기/intent_definitions.yaml.
Presence in /kb enables the current optional loader; absence or ASK_RULES_FILE=""
disables it. Do not copy a draft automatically or add an on/off variable.
PUT /v1/kb does not transfer this file.
/data/docs persists extracted document JSON, not original PDFs.
/data/kb persists runtime knowledge revisions and current.json received through
PUT /v1/kb; it is separate from the initial /kb. /models is the persistent model
cache, not a document or knowledge-revision store. Re-embedding may still occur
at startup without weight downloads. PostgreSQL integration remains a future task.

### NLP data backup and restore boundary

Back up /data/docs and /data/kb together, including the revision directory and
/data/kb/current.json pointer. PostgreSQL pg_dump does not include these files.
Use an application-consistent snapshot or separately approved quiesced backup;
a live partial copy may mix revisions or documents. Preserve initial /kb files
as versioned deployment inputs and manage /models separately. Never delete or
re-download an existing model cache just because source approval changes.

Restore NLP data into a separate approved path, then compare GET /health
kb_revision with the Spring DB revision. Null/older NLP revision requires the
Spring client to resend current knowledge. Equal revisions need no reload.
A newer NLP revision requires operator investigation; do not automatically delete
/data/kb, overwrite the DB revision, or force synchronization. Spring revision synchronization requires separate execution verification;
environment injection alone does not prove it.

## Selection and static checking

Commands below are templates only, not an instruction to start models now.
Run from the repository root using a separate environment file. Replace the
UPPERCASE environment-file path with a real external path, not a repository .env.

```sh
docker compose --env-file /ABSOLUTE/PATH/isolated-application.env \
  --project-name ax-nlp-isolated \
  -f compose.yaml -f infra/compose/application.yaml \
  -f infra/compose/nlp.yaml --profile nlp config --quiet
```

For a future isolated test without the fixed database host port, insert
`-f infra/compose/ci.yaml` immediately after `-f compose.yaml`. That existing
file removes the DB host port; it does not isolate the bind-mounted data. Always
set a new POSTGRES_DATA_DIR as well as a unique project name. Do not use these
commands against existing development containers or data.

Without --profile nlp the NLP service is not started by default. API has no
NLP depends_on, so absent/unhealthy NLP does not block API, web, or DB startup.
Even when the profile is disabled, Compose may interpolate required NLP values;
use the baseline files without this overlay when NLP settings are unavailable.
Explicitly targeting the nlp service also activates that service's profile.

After separate runtime approval, `up -d` with the same file list and --profile nlp
would start it; this has NOT been executed. Adding API environment variables
may recreate the API container during a future up, potentially losing in-memory
login sessions. Schedule that separately. Shared VM memory/CPU/disk exhaustion
can still affect other services despite the lack of startup dependencies.

The healthcheck uses the image's standard-library Python to request /health.
It checks status=ok and a nonempty config_fingerprint after the application's
startup model load. It does not prove retrieval quality or Spring integration.
Start period is intentionally required; interval/timeout/retries are draft values.
No auto-restart loop is configured. A future Spring client must handle NLP
unavailability and timeouts; this overlay cannot add that application behavior.

Never print full `docker compose config`, container inspect environment, request
auth headers, or expanded shell commands containing secrets. Prefer config
--quiet; automation should capture parsed config in memory and print assertions
only. Environment variables are still visible to Docker administrators. Do not
include the external environment file, cache, data, logs, or secrets in Git.

## Validation stages

1. Static: parse with disposable placeholder values, compare unchanged baseline
   services, verify shared token/internal URL/no host NLP port/separate mounts,
   healthcheck syntax, optional profile, and missing-variable failures. This
   does not require an image, mounted directories, a model, or a running engine.
2. Model-free transport: after approval use a clearly labelled separate stub or
   test fixture for network and token/error contracts. Existing in-process NLP
   unit-test fakes are not a running model-free server. Do not disable or replace
   one of the real models to make this test pass.
3. Spring HTTP integration: requires its implemented NLP client, timeout/error
   handling, allowed-list calculation, and the finalized response/masking
   contract. Verify service header, fail-closed empty lists, and masked_query
   handling. DNS or curl checks alone are not Spring integration.
4. Real models and M1: separately approve image build, complete model cache and
   adequate RAM/disk; test both model loads, cold/warm startup, offline cache,
   indexing/restart persistence, query behavior and peak RSS with all services.
   Validate native ARM64 Python 3.12 wheels/imports (PyTorch CPU, Kiwi, NumPy,
   scikit-learn and transitive native dependencies). Current code uses CPU,
   not M1 GPU/MPS. AMD64 success does not certify ARM64; M1 hardware testing
   remains unavailable. Do not force platform linux/amd64 as an ARM64 validation.

## Source content policy, pinned cache and HTTP fixture

The source manifest covers app/**/*.py and requirements.lock; Dockerfile is excluded.
Complete sorted paths, individual hashes and bundle hashes must match.
PR review/merge is source approval; CI verifies content only. See
[nlp-source-integrity.md](nlp-source-integrity.md) for owner-managed updates and
the synchronized manifest. It contains no approval-state fields.

Use the reviewed image built with the original nlp/Dockerfile; no derivative is needed.
Only /srv/app/**/*.py and /srv/requirements.lock are checked at runtime.
No image build, model startup or final approval was performed here.
Dockerfile digest pinning is separate NLP-owner work.
Source verification is not full image/build-provenance verification.

Runtime checks full source inventory and hashes, pinned model environment,
nonempty token and complete cache integrity before replacing itself with uvicorn.
There is no online fallback. Do not overwrite sources from a remote branch or
delete/redownload models to make a source mismatch disappear.

Pinned model/revision pairs:
- dragonkue/multilingual-e5-small-ko-v2:
  fcfc26bf355882620c48df58be112275bd756f50
- cross-encoder/mmarco-mMiniLMv2-L12-H384-v1:
  1427fd652930e4ba29e8149678df786c240d8825
- EMBEDDING_PREFIX is exactly "query: " including its trailing space.

### Initial cache download: only when a valid approved cache is unavailable

This section documents a future one-time operation, not a step performed by the
source-pin update. Reuse a valid pinned cache after its offline integrity check.
Do not initialize, delete, overwrite, or re-download any existing cache now.

The new infra/compose/nlp-cache-init.yaml is a STANDALONE Compose configuration.
Never add it to the application file list. It has only one initialization service:
no DB, API, application dependencies, host ports, document mounts or service token.
Its explicit profile, local-image-only policy and lack of build prevent accidental
image downloads/builds. It uses the same Python/dependency image as normal NLP,
but replaces its entrypoint to run the download script without importing/loading
either model or creating the FastAPI application.

1. Check free disk and the approved local image architecture first. The NLP owner
   reports approximately 0.94 GB of weights and 2.5 GiB RSS; these are NOT local
   measurements or complete image/cache/workload capacity requirements. Include
   tokenizer/config files, image/layers, temporary downloads, document data and
   free-space margin in the disk budget. No size guarantee is imposed here.
2. Prepare a NEW existing empty host directory outside the repository and all
   development data paths. Keep the previous cache untouched; do not reuse it.
   The examples intentionally require replacement, not real host defaults.
3. Copy infra/compose/nlp.env.example outside the repository and fill the
   initialization image/path fields. Keep the actual token only in the external
   application environment file. Ensure runtime data/DB/cache paths do not overlap.
4. From the repository root, validate without printing expanded secrets:

   docker compose --project-directory . --project-name ax-nlp-cache-UNIQUE --env-file /ABSOLUTE/PATH/cache.env -f infra/compose/nlp-cache-init.yaml --profile nlp-cache-init config --quiet

5. After separate download authorization, execute exactly the initializer:

   docker compose --project-directory . --project-name ax-nlp-cache-UNIQUE --env-file /ABSOLUTE/PATH/cache.env -f infra/compose/nlp-cache-init.yaml --profile nlp-cache-init run --rm --no-deps nlp-cache-init

   This run is documented only; it has NOT been executed. It changes only the
   newly created test container/project and NEW cache directory. The --rm flag
   removes that new one-off container, not its bind-mounted cache.

6. Check the finished cache without network or model loading:

   docker compose --project-directory . --project-name ax-nlp-cache-UNIQUE --env-file /ABSOLUTE/PATH/cache.env -f infra/compose/nlp-cache-init.yaml --profile nlp-cache-init run --rm --no-deps -e HF_HUB_OFFLINE=1 nlp-cache-init check

7. Only after success, set NLP_MODELS_HOST_DIR in the separate application env
   file to the new completed directory. Never rename/overwrite the old cache.

The initializer fixes both revisions and an explicit 15-file allow-list verified
against HF repository metadata. Only safetensors weights are selected; duplicate
pytorch_model.bin, ONNX, OpenVINO and training code are excluded. It disables
implicit HF credentials and passes token=False for these public repositories.
HF_HOME=/models; only initialization has HF_HUB_OFFLINE=0. Normal execution has
HF_HUB_OFFLINE=1 and no online fallback.

Nonempty directories (including successfully initialized caches) are refused.
An atomic claim prevents concurrent initializers. Failure leaves partial files
and the claim in the NEW directory without a completion marker; no automatic
cleanup/resume/overwrite occurs. Diagnose network, permissions and free disk,
then separately authorize any cleanup or use another new empty directory.
Do not rerun initialization on the completed directory.

The completion manifest records pinned models, sizes and SHA-256 of all required
files. check and normal startup verify those hashes without importing torch or
huggingface_hub. This proves file presence/integrity against the initialization
manifest, not successful tokenizer/model loading or externally signed provenance.
Use original HF cache layout, not a flat copy of weight files.

### Model-free HTTP fixture and tests

tests/infra/nlp_http_stub.py is a standard-library deterministic HTTP fixture.
It is NOT the real NLP app, a PII detector, or a search engine. It has no model
imports, DB, file storage or request logging. It binds loopback by default;
HTTP tests choose an ephemeral port and a random process-local token. Do not
connect it to real users or deploy it as production NLP.

Run from the repository root (Python 3.10+; no dependency installation needed):

python -B -m unittest discover -s tests/infra -p "test_nlp_http_stub.py" -v
python -B -m unittest discover -s tests/infra -p "test_nlp_cache_init.py" -v
python -B -m unittest discover -s tests/infra -p "test_nlp_compose_config.py" -v

For a future manual HTTP fixture, inject a new temporary NLP_SERVICE_TOKEN into
only the process and run:

python -B tests/infra/nlp_http_stub.py --host 127.0.0.1 --port 8000

Use synthetic query values fixture:qa, fixture:doc, fixture:screen,
fixture:clarify, fixture:none, or fixture@example.invalid. Permit QA-STUB or
DOC-STUB only in fixture requests. The exact email is a canned PII fixture,
not a claim of generic PII detection. Never use real PII or real service tokens.
No request-body selector/test header is added to the production API contract.
The unit tests above prove loopback HTTP, not Docker DNS or Spring HTTP calls.
A separate historical AMD64 fixture run verified Docker DNS/TCP/HTTP from the
API image and fixture contracts; see nlp-stub-docker-test.md. It did not execute
Spring or real models. New Docker runs need authorization and isolated resources.

Coverage includes the four statuses and masked_query in each, QA/DOC/SCREEN
structure, fail-closed empty allow-lists, clarification intent round trips,
missing/wrong tokens, empty-token startup refusal, validation/unknown-intent
errors and no raw query/token echo in errors/logs. matched_question is still a
proposal, so it is not a required field. Latest main permits DOC with non-null
intent and optional rerank metadata; Spring must preserve returned passage order.
The fixture cannot validate actual model quality, real PII masking, Spring user
permissions, masked_query DB persistence or browser integration.

### Memory measurement: future actual-model approval required

Keep the existing Nginx proxy_read_timeout at 60 seconds. Agree on a shorter
Spring NLP timeout separately; the infra fixture does not implement it.

On an adequately resourced host, record Docker VM allocation, architecture,
image IDs/source, model revisions, corpus size and concurrent request count.
Use a unique isolated application project and distinct new DB/document paths.
Measure:
1. Idle React/API/DB baseline without NLP.
2. NLP startup with a complete cache; elapsed time until GET /health first
   succeeds. Distinguish cache hashing, model loading and index rebuilding.
3. Warm startup after container recreation with the same isolated cache/data.
4. Single/parallel synthetic asks, document indexing and the full stack idle.

List only this project's container IDs; never inspect their environment:

docker compose --project-name ax-nlp-isolated --env-file /ABSOLUTE/PATH/isolated-application.env -f compose.yaml -f infra/compose/ci.yaml -f infra/compose/application.yaml -f infra/compose/nlp.yaml --profile nlp ps --quiet

Substitute those IDs into:

docker stats --no-stream --format '{{.Name}} {{.MemUsage}} {{.MemPerc}} {{.CPUPerc}}' WEB_ID API_ID DB_ID NLP_ID

Sample repeatedly (for example once per second) during all phases, record elapsed
time and request latency, and save only metrics outside Git. An isolated --no-stream
sample is not a peak measurement. Docker container memory is not process RSS.
Where cgroup v2 exposes memory.peak, inspect it read-only inside the NEW test
container as an additional high-water mark; do not reset existing counters.
Observe host/VM available memory and OOM events too. Do not simply sum reported
RSS and assume VM capacity. Set memory/CPU/health start period only after cold,
warm and peak measurements plus agreed margin.

Current Docker allocation is approximately 3.78 GiB; the 2.5 GiB owner RSS report
does not establish that all services fit. No real models have been run here.
AMD64 fixture/static success does not validate native ARM64 dependencies or M1
runtime. M1 hardware testing and full model load/retrieval remain unverified.

## Updated fixture contract (code review, not model execution)

The model-free HTTP fixture follows latest-main common fields: status, intent,
confidence, answer, candidates, intents, masked_query, context_used and guide.
QA/DOC/SCREEN use the common evidence object, including doc_title/page/quote.
candidate_selected acknowledges selection with answer=null; it is not a second
model answer. Fixture conversation guides are deterministic test state, not
proof of real inference/context behavior. See the stub guide for execution limits.

## PR #50 expected-question compatibility (2026-11-16)

This isolated review uses main `2b0bc6032e4685b5baa210c3d0f622dd8320dd01`.
The historical current-source statements above describe 1c73d0e only. For this
infrastructure PR only, the team authorized infrastructure to generate the content
manifest using the existing candidate command against this new main. Source/lock
and bundle verification must pass. After merge, NLP owner regenerates/reviews it
on main and owns every later source/lock plus manifest update. No verifier bypass
or candidate/approved runtime state was added. Real model runtime is unverified.

Source CSV: seed/dummy-pack/07_물어보기/expected_questions.csv. The original NLP
Dockerfile copies app and requirements.lock only; it does not package seed CSVs.
The existing read-only NLP_KB_HOST_DIR -> /kb directory bind can supply this CSV
as /kb/expected_questions.csv. No additional file mount or new volume is needed.
This is optional: main.py checks file existence; absent means expansions disabled.
ASK_EXPANSIONS_FILE="" explicitly disables it in the actual container environment.
An explicit nonempty path is not checked for existence during selection; Engine
will read it later, so a nonexistent/unreadable CSV can fail startup.

The overlay intentionally does NOT set ASK_EXPANSIONS_FILE or either confidence
threshold: it preserves the application's automatic behavior. A host .env field
alone is not forwarded to a container. Explicit overrides, if needed, require a
reviewed deployment overlay; do not add an empty default to this overlay.
With no overrides, thresholds are 0.76/0.52 when expansions are enabled and
0.64/0.44 when disabled. These are source defaults, not infrastructure tuning.
NLP_MODEL revisions, offline mode, /models, /data/docs and /data/kb are unchanged.
The current image defaults to root (no USER instruction); /kb must still be
readable and /data writable by the actual runtime UID/GID. A hardened non-root
image needs separate permissions validation. No permissions were changed here.

qa[].similar_questions is documented as draft/awaiting confirmation in nlp-kb.md.
The actual Spring NlpKnowledgeRequest.Qa and NLP KbQa do not declare this field.
Omitted-field requests remain compatible; [] deletion, list replacement, 30-item /
200-character limits and de-duplication are NOT implemented end to end here.
Do not claim them from the contract draft, and do not make the stub enforce them.
POST /v1/ask, PUT /v1/kb, POST /v1/index, DELETE /v1/index/{doc_id}, and /health
routes/authentication are unchanged by this PR. Source/stub checks are not an
actual FastAPI/model or Spring-to-model E2E run.
