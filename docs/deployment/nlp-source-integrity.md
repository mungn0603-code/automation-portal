## 현재 통합 기준과 검증 기록 — 2026-11-16

현재 통합 worktree HEAD와 이번 조회의 원격 main은 `9ea9782dd0494a648f602eb76b8ba9b3bc7936f0`입니다.
아래의 `ceac6258`, `597405eb`, `da651861`, `6e07ad8` 등은 각 변경/시험 당시의 이력이며 현재 기준으로 일괄 치환하지 않습니다.

- **과거 완료 검증:** 이 통합 소스에서 PostgreSQL 17 Flyway V1~V17 적용·복원, Spring build/JUnit **1,094/1,094**, 저장소 스텁 기반 Spring E2E **33/33**, WSL 회귀 **233/233**, Windows **226 통과·Linux 전용 7 skip**. 이번 문서 작업에서 재실행하지 않았습니다.
- **이번 신규 검증:** 현재 소스로 웹 이미지를 빌드하고 격리 DB/API/web에서 `nginx -t` 및 HTTP **17/17** smoke 통과. 실행 ID `c527d872489f4525978b6a86f9658de8`. 페이지·SPA·정적 asset·프록시·쿠키·CORS·API 경로의 11m 초과 413을 확인했습니다. 브라우저 UI 자동화·ACTIVE 권한 전체·업무 기능 검증은 아닙니다.
HTTP smoke는 WSL/Linux AMD64 host의 loopback에서 실행했습니다. Windows 브라우저 렌더링·자동화 결과가 아닙니다.

- **미검증 유지:** 실제 NLP FastAPI E2E, NLP 검색 품질, 실제 NLP index 영속 복구, ARM64, 운영 환경. 스텁의 HTTP 성공을 실제 모델 검증으로 확대하지 않습니다.

manifest는 `ceac6258` 소스 기준에서 생성한 `app/**/*.py`와 `requirements.lock`의 내용/목록·개별·bundle SHA를 검사합니다. 해당 NLP tree는 현재 `9ea9782`와 동일하며 이번에 manifest를 생성/갱신하지 않았습니다. Git HEAD, 원격 main, 당시 시험 HEAD 및 내용 manifest의 해시는 서로 다른 식별자입니다.

첫 smoke 시도는 external internal-network 구성에서 호스트 연결이 거부됐습니다. 서비스 health/`nginx -t` 성공과 별개인 시험망 문제로 기록을 보존했고, 새 일반 bridge/subnet·새 DB/PDF 경로로 바로잡아 위 17개 검사를 수행했습니다. 기능 코드·Compose를 수정하거나 기존 시험 DB를 재사용하지 않았습니다.

---

# NLP source integrity and PR review policy

## Policy and current compatibility

PR review and merge are the agreed source approval process. After this infrastructure
PR is merged, NLP owner maintains this manifest in the same PR as each source or
lock change. The one-time bootstrap exception below applies only to this PR.
Infrastructure CI verifies
content only; CI success is not deployment approval. There is no candidate/approved
runtime state, approved_by requirement or approval reference requirement.

The content manifest was synchronized on 2026-11-15 under the team's explicit
scope-change authorization, using integration HEAD ceac6258f3a26865df24d1d3e5a7e3110f565bbb.
It covers the four current app Python files and requirements.lock, with individual
and bundle SHA-256 hashes. No approval metadata or source_commit is required.
After this infrastructure PR is merged, future source or lock updates remain the
NLP owner's responsibility in the same PR.

Current integration HEAD/main 9ea9782dd0494a648f602eb76b8ba9b3bc7936f0 includes
the backend/frontend changes and has the same nlp Git tree as the historical manifest
generation baseline. Matching hashes certify source content, not a built image or
other services. Their separate API/JUnit/stub/web smoke evidence is summarized above.
No actual model startup or cache download was performed for this policy update.

## Scope and algorithm

- Recursively collect every case-sensitive *.py below nlp/app, including __init__.py
  and future subdirectories. Add nlp/requirements.lock. Dockerfile is outside runtime scope.
- Runtime paths are /srv/app/**/*.py and /srv/requirements.lock.
  Inventory paths in the manifest are relative: app/..., requirements.lock.
- Reject symlinks in the source tree and required artifacts; never follow them.
- Require valid UTF-8 without BOM. Convert CRLF to LF before hashing. Reject lone
  CR. Preserve every other byte, whitespace and final newline.
- Sort POSIX relative paths lexicographically. Compute SHA-256 for each normalized
  file. Compare the complete actual path list and every digest with the manifest.
  New/deleted Python files and changed requirements all fail.
- Bundle SHA-256 is over the sorted records encoded as canonical JSON:
  json.dumps(records, sort_keys=True, ensure_ascii=True, separators=(',', ':')).
- Reject duplicate/unsorted entries, duplicate JSON keys, unsafe paths, unexpected
  scope/schema/normalization, and a mismatched bundle digest.
- Non-Python data, model files, CSV, intent definitions and installed dependency
  binaries are outside this source policy. Their lifecycle is separate.

requirements.txt remains the developer-facing list of direct dependencies. The NLP
owner regenerates requirements.lock when changing that list; Docker installs the
lock, and runtime verifies /srv/requirements.lock. requirements.txt is not required
inside the runtime image and is not part of this integrity inventory.

## One-time infrastructure bootstrap exception

For this infrastructure integration PR only, infrastructure generates the manifest
from latest reviewed main 1b3c9032305697eacb6ae006c7b39785eff6dc78 and runs
check-candidate before submission. This is the explicit team-approved bootstrap
exception, not an automatic CI update or a continuing infrastructure responsibility.
After this PR is merged, the NLP owner regenerates/reviews the manifest against
main; thereafter source/lock and manifest updates belong in the same NLP PR.
The legacy candidate command does not introduce candidate/approved state fields.
PR review/merge and content verification remain separate procedures.

## Owner-managed manifest lifecycle

When changing a model name or revision, review and update all three configuration
locations together in the same PR:

- nlp/app/main.py: model and revision defaults (and the source manifest for this change).
- infra/compose/nlp.yaml: the corresponding container environment values.
- infra/scripts/nlp_cache_init.py: both MODELS (cache repository/revision inputs)
  and ENVIRONMENT (runtime expected values).

This is a source/configuration synchronization review. It is distinct from
verify_runtime(): that preflight verifies source content, the running environment
against ENVIRONMENT, offline/HF_HOME settings and a nonempty service token. It
does not parse and compare all three declarations or migrate an existing cache.
Keep revisions pinned, initialize/check a separate new cache when a reviewed model
change requires it, and preserve existing caches. verify_cache() is the separate
full cache-content check; neither check proves model quality or cross-file intent.


From a checkout containing the intended NLP source, the NLP owner manually creates
a NEW file, reviews every path/hash and the bundle, then includes it in the source PR:

```sh
python -B infra/scripts/nlp_source_integrity.py candidate --source-root nlp --output /ABSOLUTE/NEW/nlp_source_manifest.json
python -B infra/scripts/nlp_source_integrity.py check-candidate --source-root nlp --manifest /ABSOLUTE/NEW/nlp_source_manifest.json
```

`candidate` and `check-candidate` are retained CLI names for compatibility; neither
creates an approval state. Existing output files are refused. Optional
`--source-commit` records a known source revision only. Do not force a future merge
Commit or invent a PR URL. CI and runtime never generate/update the manifest.
Generate only from the exact checkout being reviewed; never conceal a source mismatch.

Runtime serve calls verify_source before cache validation and uvicorn. Matching
content is allowed without approval metadata; malformed manifests, file-list,
individual-hash or bundle mismatches refuse startup. Token, model revision,
full cache verification and offline requirements remain unchanged. No bypass
variable exists. Running the original image's default command directly bypasses
the infrastructure wrapper; deployments must enforce the reviewed Compose command.

The verifier/manifest are reviewed trusted inputs, mounted read-only. SHA-256 is
not a signature: replacement of both can change what is accepted. This is runtime
file integrity, not image provenance. The original nlp/Dockerfile remains the
build input; no derivative image is needed. Runtime checks app/**/*.py and
requirements.lock, not Dockerfile, installed wheels or base-image bytes. Image
digest pinning/build provenance is separate NLP-owner work.

## Independent CI and shared-runner boundaries

.github/workflows/nlp-integrity-ci.yaml remains unchanged: workflow_dispatch,
every pull_request, and main push, without paths filters. Job "NLP source integrity"
uses self-hosted, linux, automation, Python 3.12, contents: read and checkout
persist-credentials: false. It runs check-candidate and integrity unittest with
standard library only. No Secrets, pip, Docker, DB, model download, manifest
writing or approval automation is introduced. Failure must fail the Job.
PostgreSQL CI retains Docker/Flyway/Gradle coverage; NLP CI retains application
pytest. Existing broad PostgreSQL discovery may also run these small unit tests.

The NLP owner reports a dedicated Ubuntu CI VM, separate from portal, development
DB and operational Mac files/keys, with no operational data/secrets. Seven teams
share it. Full cross-team isolation is NOT established. Runner-admin confirmation
is still needed for workspace permissions, network access, tool-cache ownership,
forced-termination leftovers and temporary-file sanitization. Reported Job Docker
cleanup does not establish VM recreation or filesystem sanitization.

PR verifier/tests are untrusted executable code. Read-only token settings and
Python -I -B reduce persistence/injection but are not a host sandbox. Do not expose
other teams' credentials or data. This Job uses relative checkout paths and unique
TemporaryDirectory fixtures with ordinary-exit cleanup. It creates no Docker
resources and must not prune/delete global caches or other teams' resources.
No secret files or environment dumps should be written. No remote run is triggered
by these local edits. The historical b19d4e0 Actions #1 success covered the prior
policy; this policy update has not run in GitHub Actions.

## Review, merge and traceability

NLP owner reviews source plus manifest; infrastructure reviews verifier/workflow
changes. PR approval and merge are the team approval record. Record PR URL/number,
PR head, actual CI checkout SHA (which can be a synthetic merge), final merge SHA,
manifest bundle SHA-256, deployment image digest and Actions URL in release records.
Git/GitHub history links these records; do not embed an unknown merge SHA in a PR
manifest. CI passing alone does not authorize direct deployment or auto-approve code.

For the team's GitHub Free private repository, protected-branch enforcement is not
available under that plan. Required reviews/checks and direct-push restrictions
therefore remain TEAM RULES, not guarantees provided by this code. Administrators
must confirm plan/settings and review access/bypass privileges. If a suitable plan
is adopted, configure code-owner review, required NLP integrity checks, fresh
reviews after changes, restricted direct/force pushes and workflow/verifier owners.
See https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-protected-branches/about-protected-branches .

Do not create CODEOWNERS with guessed identities. Proposed ownership patterns:
/nlp/app/, /nlp/requirements.txt, /nlp/requirements.lock, /nlp/Dockerfile, /infra/scripts/nlp_source_integrity.py,
/infra/scripts/nlp_source_manifest.json, /infra/scripts/nlp_cache_init.py,
/infra/compose/nlp*, /tests/infra/test_nlp*, /.github/workflows/, /.github/CODEOWNERS.
Multiple owners on one pattern do not by themselves require both approvals.
Branch settings/CODEOWNERS are not changed here.

## Cache verification timing plan (not executed)

Keep full SHA-256 verification of every pinned model cache file, about 0.94 GB.
No size/mtime-only shortcut or sampling is introduced. Never initialize an existing
cache again, clear OS caches, delete models, or download them for this measurement.

After separate permission to read the prepared cache, time only the existing
verify_cache function, using the same Python/runtime and bind filesystem as NLP.
One host-side template, run from repository root (no model imports or downloads):

    import importlib.util
    from pathlib import Path
    from time import perf_counter
    spec = importlib.util.spec_from_file_location("cache", "infra/scripts/nlp_cache_init.py")
    cache = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(cache)
    root = Path("/ABSOLUTE/APPROVED/EXISTING/CACHE")
    start = perf_counter()
    manifest = cache.verify_cache(root)
    seconds = perf_counter() - start
    total = sum(row["bytes"] for row in manifest["files"])
    print({"seconds": round(seconds, 3), "files": len(manifest["files"]),
           "bytes": total, "MiB_per_second": total / (1024**2) / max(seconds, 1e-9)})

Record first observed read and several subsequent reads separately; do not call
the first read truly cold unless that is independently known. Record CPU/arch,
RAM budget, disk/filesystem, Docker bind type, OS/Python version and cache bytes.
On a later authorized container trial, time cache preflight separately from model
load, then sample docker stats for NLP and total services during load and queries.
Do not print tokens, cache contents or private host paths in shared results.
No AMD64 timing or M1 timing was measured here; performance policy remains unchanged.

## Optional definitions and data

Latest main provides seed/dummy-pack/07_물어보기/intent_definitions.yaml.
NLP optionally loads /kb/intent_definitions.yaml via its existing selection logic:
file present enables definitions, absent disables them, ASK_RULES_FILE="" disables
them. No new on/off variable, forced override or draft auto-copy is added.
The former draft path and intent_rules.yaml are not required or recreated.
PUT /v1/kb does not transfer definition files. /kb is read-only versioned initial
knowledge, outside Python source hashing. Back up /data/docs and /data/kb together;
compare restored kb_revision with Spring DB revision before resuming service.
Keep /models and fixed revisions unchanged; no deletion/redownload is justified
by a source-policy transition.

## Validation scope

Tests use temporary source manifests and model-free HTTP fixtures, never real
application imports. Latest-main API responses were inspected as code/contracts;
the local snapshot's manifest match is distinct from that newer-source check.
Real models, Spring NLP E2E, ARM64, runtime image provenance and this updated
workflow's actual GitHub execution are not verified by local unit tests.

## PR #50 compatibility review (2026-11-16)

Isolated source baseline: main `1b3c9032305697eacb6ae006c7b39785eff6dc78`.
The historical 9ea9782 results above are not tests of this new NLP source.
PR #50 changes app/main.py and app/engine.py. Under the explicitly approved
one-time bootstrap exception, infrastructure generated a new content manifest
from this exact main baseline using the existing candidate command. All five
source/lock entries and the bundle now match; no hash or scope rule was bypassed.
The previous mismatch remains documented in the external validation history.

expected_questions.csv is knowledge data, outside app/**/*.py + requirements.lock.
Do not silently extend source SCOPE or treat source hashes as data/quality approval.
Keep the reviewed knowledge snapshot and its checksum in deployment/backup records;
preserve it with the other /kb inputs. File readability and actual model startup
still require a separately prepared deployment environment.
