# 의존성 취약점 검사 운영 준비

## 현재 상태와 기준

최초 구현 기준 소스는 main `d4dde78ec46a79c8956a92af1ae3081fe974b56f`이다.
최초 구현 시 PR #142는 OPEN·미병합이었다. 최신 검토 결과는 아래 보완 이력을 따른다. 본 작업은 해당 PR이나
Web CI·N12·F19 변경을 가져오지 않는다.

**구현 완료 범위는 오프라인 입력 준비·결과 정규화·합성 테스트다.**
신규 Workflow의 Job은 상수 false로 차단되어 있다. 실제 취약점 검사,
공유 러너 동작, 취약점 존재 여부는 미확인이다. skipped는 검사 성공이 아니다.
자동 다운로드·설치·취약점 DB 조회·패키지 수정·Gradle 실행 기능은 없다.

## 저장소 조사 결과

| 영역 | 확인된 구조 | 검사 입력과 한계 |
|---|---|---|
| Backend | Java 21, Gradle Wrapper 9.9.1, Spring Boot 4.1.2, dependency-management 1.1.7 | `build.gradle` 선언만으로 전이 버전 확정 불가 |
| Backend BOM | Boot 관리 버전 및 Jackson BOM 재정의 | 실제 선택 결과를 세 configuration 그래프로 확인해야 함 |
| Backend 잠금/SBOM | 조사 범위에 Version Catalog·dependency locking·SBOM 생성 task 없음 | 새 Gradle 플러그인 추가하지 않음 |
| Web | lockfile v3, 패키지 경로 287개, 직접 운영 7개·개발 14개 | 설치 환경의 고유 패키지 수와 다름 |
| Web 도구 | Dockerfile Node 22, 별도 Web CI는 Node 22.22.0 | 본 작업은 어느 파일도 수정하지 않음 |
| NLP | Python 3.12, uv가 생성한 universal lock 고정 항목 54개 | 해시 없음, 환경 마커 항목 포함 |
| NLP torch | Dockerfile에서 CPU 인덱스 torch 2.15.0 별도 설치 | lock에는 torch 없음, 개발 핀은 별도 후보 |
| 기존 검사 | main에 PostgreSQL·NLP·Integrity·비활성 N12 Workflow | 조사 범위에 취약점 검사·Dependabot 설정 없음 |

N12는 그래프·배포 JAR·라이선스 증거를 다룬다. 본 작업은 알려진 취약점
매칭 입력/결과만 다루며 LICENSE·NOTICE 검증을 완료하지 않는다.
N12 원본 ZIP은 변경하거나 새 source SHA의 결과로 재사용하지 않는다.

## 도구 비교와 선정

| 후보 | 입력·직접/전이 범위 | 실행·네트워크·비용 | ARM64·라이선스·판정 |
|---|---|---|---|
| npm audit | npm lock/tree, 운영·개발 의존성; 플랫폼/omit 설정 확인 필요 | audit-only는 설치를 줄일 수 있으나 registry로 패키지 정보를 보냄. fix는 설치/변경을 수행하므로 금지 | Node ARM64 가능. npm 자체 Artistic-2.0; 별도 도입하지 않음 |
| pip-audit | 환경/requirements; 실제 해석 없이는 전이 완전성 제한 | 기본 해석은 pip 사용 가능. no-deps/disable-pip 모드는 미기록 전이를 보충하지 않음. PyPI/OSV 접근 | Python 기반, 패키지 설치와 플랫폼 의존성은 별도 검토. Apache-2.0; 별도 도입하지 않음 |
| OSV-Scanner | npm lock, pinned requirements, Gradle lock/SBOM 및 custom inventory | 준비한 정확한 버전만 매칭. 이 설계는 dependency resolve/call analysis/라이선스 기능을 사용하지 않음. OSV 통신 승인 필요 | 공식 Linux ARM64 배포 있음, Apache-2.0. **공통 엔진으로 선정** |
| OWASP Dependency-Check | JVM artifact/Gradle 중심 분석 | Gradle 플러그인/의존성 해결 및 NVD 로컬 데이터·업데이트 비용. API key·속도 제한 검토 필요 | JVM 기반, 선택한 배포 구성의 ARM64 실동작 미검증. Apache-2.0. 이번 단계 제외 |

후보의 자원 비교는 정성적 판단이며 RAM·시간 실측이 아니다.
선택하지 않은 도구의 버전·배포물 해시는 미확인이다.
단일 OSV 엔진도 OS 패키지·네이티브 번들·모델 가중치·악성 패키지·새로운
미공개 취약점까지 완전하게 검사한다는 뜻이 아니다.

공식 근거:

- [OSV 입력 형식](https://google.github.io/osv-scanner/supported-languages-and-lockfiles/)
- [OSV 출력 및 종료 코드](https://google.github.io/osv-scanner/output/)
- [OSV all-packages 옵션](https://github.com/google/osv-scanner/blob/v2.7.1/docs/usage.md)
- [npm audit](https://docs.npmjs.com/cli/v10/commands/npm-audit/)
- [npm 라이선스](https://github.com/npm/cli/blob/v10.9.4/LICENSE)
- [pip-audit 옵션·종료 코드·라이선스](https://github.com/pypa/pip-audit)
- [Dependency-Check NVD 설정](https://dependency-check.github.io/DependencyCheck/dependency-check-gradle/configuration.html)
- [Dependency-Check 라이선스](https://github.com/dependency-check/DependencyCheck/blob/main/LICENSE.txt)

## 고정 도구와 무결성

선정 버전은 **OSV-Scanner 2.7.1 / Apache-2.0**이다.
공식 [v2.7.1 릴리스](https://github.com/google/osv-scanner/releases/tag/v2.7.1)의
GitHub API asset metadata에서 확인한 Linux ARM64 배포물:

- 파일명: `osv-scanner_linux_arm64`
- SHA-256: `983d22fbad9724514e3fcc6acc83b5fa64c5ffa6b0d9f510028f22c1b223ff81`

이번에는 배포물을 다운로드하거나 실행하지 않았다.
향후 승인 후 고정 릴리스에서 수령하여 위 digest, 실행 버전,
공식 SLSA provenance의 source tag를 대조한다.
[공식 검증 절차](https://google.github.io/osv-scanner/installation/)를 적용하되
예시의 amd64 파일명을 그대로 쓰지 않고 ARM64 배포물을 검증해야 한다.
검증 도구 설치 자체도 별도 승인 사항이다. 릴리스 metadata 비교만으로
바이너리 실행 무결성을 검증했다고 표현하지 않는다.

## 오프라인 CLI

기존 설치 Python 표준 라이브러리만 사용한다. 출력 경로의 부모는 운영자가
지정한 새 scratch여야 하며, 기존 파일은 덮어쓰지 않는다. 설정/토큰은 읽지 않는다.
아래 `SOURCE_SHA`는 검사할 checkout의 40자리 전체 HEAD로 명시한다.
자동으로 최신 main이나 예전 N12 SHA로 바꾸지 않는다.

```bash
python3 -I -B ops/dependency_security.py prepare \
  --root . --service web --source-sha "$SOURCE_SHA" --output prepared-web.json

python3 -I -B ops/dependency_security.py prepare \
  --root . --service nlp --source-sha "$SOURCE_SHA" --output prepared-nlp.json
```

prepare는 git HEAD와 각 입력 파일의 해당 commit blob을 비교한다.
준비 전후 동일 비교를 하며 SHA·파일이 바뀌면 실패한다.
출력에는 고정 상대 경로와 입력 해시만 남긴다. `scan_input`은 OSV custom
inventory 형식이며 같은 좌표는 한 번만 query한다. occurrence/환경/configuration은
`packages`에 별도로 유지한다. prepare 성공은 검사 성공이 아니다.
Git의 autocrlf로 생기는 CRLF/LF 차이만 소스 내용 비교에서 정규화한다. 입력 SHA-256은 실제 읽은 바이트로 계산하므로 Windows·Linux 입력 해시가 다를 수 있으며 receipt는 해당 실행의 원본 해시를 사용해야 한다.


Backend에는 별도 승인으로 수집된 세 그래프가 필요하다.

```bash
python3 -I -B ops/dependency_security.py prepare \
  --root . --service backend --source-sha "$SOURCE_SHA" \
  --evidence "$REVIEWED_GRAPH_DIR" --output prepared-backend.json
```

그래프 디렉터리는 `runtimeClasspath.json`, `compileClasspath.json`,
`testRuntimeClasspath.json`, `scope.json`을 포함해야 한다.
기존 `n12_audit.validate_graph`를 재사용하며 새 Gradle task를 만들지 않는다.
모듈·constraint/BOM·직접 edge 구분을 보존한다. BOM은 검사 후보 컴포넌트일 수
있으나 배포 JAR 수에 포함됐다고 주장하지 않는다.

Backend scope 계약:

```json
{
  "source_commit": "<40-character source SHA>",
  "tool_commit": "<40-character collector SHA>",
  "task": "n12ExportGraphs",
  "source_inputs": {
    "apps/api/build.gradle": "<sha256>",
    "apps/api/settings.gradle": "<sha256>",
    "apps/api/gradle/wrapper/gradle-wrapper.properties": "<sha256>"
  },
  "graphs": {
    "runtimeClasspath": "<JSON file sha256>",
    "compileClasspath": "<JSON file sha256>",
    "testRuntimeClasspath": "<JSON file sha256>"
  }
}
```

이 계약은 기존 N12 ZIP에 이미 들어 있다고 가정하지 않는다.
기존 증거의 collector/source/입력 hash를 독립 검토한 경우에만 새 scope를
생성할 수 있다. SHA-256은 진본성 서명이 아니다.
현재 main용 증거는 확보하지 않았으며 Backend는 **입력 미확보** 상태다.
unresolved edge가 있으면 부분 검사로만 처리한다.

## 서비스별 범위

- **Web:** lock의 모든 registry 패키지 경로를 읽으며 직접/전이, dev,
  optional, cpu/os 목록을 보존한다. 로컬 링크·비표준 registry·미확정 버전은
  조용히 제외하지 않고 실패한다. all-platform inventory와 실제 Linux ARM64
  설치 트리는 다르다. npm lifecycle은 실행하지 않는다.
- **NLP:** requirements.lock 고정 항목, Dockerfile의 별도 torch pin,
  requirements-dev의 명시적 고정 버전을 후보로 수집한다. 마커는 실행 환경에
  맞게 평가하지 않고 union으로 포함한다. runtime/dev override는 별도 occurrence다.
  개발 의존성의 미기록 전이, native wheel 구성, CPU wheel 로컬 버전 매핑,
  모델은 미검증이므로 항상 **partial**, 종료 코드 2다.
- **Backend:** source와 연결된 세 configuration의 실제 선택 버전만 사용한다.
  개발·annotationProcessor 등 세 configuration 밖 범위는 제외된다.
  실제 배포 JAR/bootJar 비교는 N12의 별도 승인 작업이다.

## 승인 후 실제 검사 설계 — 이번에는 실행하지 않음

다음은 공식 v2 명령 계약을 기반으로 한 **미실행 예시**다.
실제 등록 전 승인된 고정 도구로 도움말·출력 호환성 검증이 필요하다.

1. 운영자가 승인된 tool/source SHA, 격리 환경, egress 범위를 확정한다.
2. prepare 결과의 `scan_input`을 canonical UTF-8 JSON으로 새
   `osv-scanner.json`에 기록하고 해시를 대조한다.
3. 서비스별 순차 실행한다. 전역 cache/home을 공유하지 않는다.

```bash
osv-scanner scan source --no-resolve --all-packages --format=json \
  --lockfile osv-scanner:osv-scanner.json > raw-result.json
```

설정에 의해 advisory/package가 숨겨지지 않도록 새 작업 디렉터리에서
명시한 입력만 검사한다. 임의 repo config·call analysis·license scan을 사용하지 않는다.
OSV exit 0/1을 저장하되 결과 JSON과 일치하는지 확인한다.
127은 일반 오류, 128은 패키지 미발견이다. 다른 코드를 성공으로 취급하지 않는다.
네트워크·DB 오류 구분은 고정 오류 증거를 보고 운영자가 기록하며,
stderr 원문에서 비밀값을 결과물로 복사하지 않는다.

승인된 실행 제어기가 생성해야 할 receipt:

```json
{
  "outcome": "completed",
  "source_commit": "<same source SHA>",
  "prepared_sha256": "<canonical prepared JSON sha256>",
  "raw_sha256": "<raw output bytes sha256>",
  "tool_version": "2.7.1",
  "started_at": "2026-01-01T00:00:00Z",
  "ended_at": "2026-01-01T00:01:00Z",
  "exit_code": 0
}
```

해시는 원본 bytes와 canonical JSON을 혼동하지 않는다.
prepared hash는 `dependency_security.canonical`의 바이트에 대해 계산한다.
예시는 필드 설명이며 실제 실행 증거가 아니다.
실패 시 outcome은 아래 상태 모델의 오류 상태를 기록한다.
receipt는 인증된 원격 증명이 아니며 도구 hash·승인 내역·실행 로그를
독립 확인해야 한다. `source_hash_linkage_verified`만 내부 source/hash 연결을 뜻하며 `provenance_verified`는 false로 유지한다.

```bash
python3 -I -B ops/dependency_security.py normalize \
  --prepared prepared-web.json --raw raw-result.json \
  --receipt receipt.json --output security-result.json
```

현재 normalize는 이미 확보된 파일만 읽는다. 실행 제어기·도구 downloader·
egress 승인·자원 모니터는 구현하지 않았으며 Workflow를 해제하기 위한 선행 조건이다.

## 결과 계약과 실패 정책

| status | 의미 | CLI 종료 코드 |
|---|---|---|
| no_findings | 완전 조회가 별도 입증된 경우의 예약 상태; 현재 import에서 생성하지 않음 | 0 |
| findings | 완전 조회가 별도 입증된 경우의 예약 상태; 현재 import에서 생성하지 않음 | 0 |
| partial | 선언/미해결 의존성 또는 조회 완전성·실행 출처 제한이 남음 | 2 |
| input_missing | 입력 미확보/도구가 패키지 미발견 | 2 |
| tool_failed | 도구 오류/해석하지 않은 종료 코드 | 2 |
| network_failed / database_failed | 운영자가 구분한 전송/DB 실패 | 2 |
| parse_failed | JSON/결과 계약 오류 | 2 |
| scope_unknown | 범위 또는 source/hash/종료 코드-결과 불일치 | 2 |
| not_run | 검사 미실행 | 2 |

오류 입력 자체가 유효하지 않으면 CLI는 고정 error_code·status JSON과 non-zero로 종료한다.
입력 미확보는 input_missing으로 기록하며, 인자 값·예외 원문은 출력하지 않는다.
검사 결과를 파싱할 수 없거나 범위를 확인할 수 없으면 정상/취약점 없음으로
전환하지 않는다. 미완성 입력·파일 누락은 재준비 대상이며 성공 결과물이 아니다.

결과는 서비스·도구 버전·source/input hash·scope·시각·exit code·occurrence와
확인된 advisory ID/alias, CVSS 원문, 해당 package의 fixed event 버전을 포함한다.
CVSS 원문을 임의로 High/Low로 환산하지 않는다. severity label은 unknown,
fix 후보의 적용 가능성은 unverified다. 공통 ID/alias가 있는 경우에만
같은 package/version 안에서 합치며, 다른 advisory를 제목으로 병합하지 않는다.
확인되지 않은 직접/전이 관계는 unknown이다.

`--all-packages` 결과와 준비 목록 전체를 대조하지만, 이것만으로 모든 조회 성공을 입증하지 않는다. 누락·추가·중복 package,
지원하는 profile 안에서 결과와 exit 코드 불일치를 거부한다. 원본 summary·reference·절대 source path는
출력하지 않는다. JSON 필드 allowlist·식별자 검증을 사용하지만, 승인된 입력
자체에 조직 기밀 패키지명이 포함되는지는 운영자의 별도 검토 사항이다.
결과는 항상 `license_review_complete=false`다.

## CI·ARM64·보안·운영 승인

신규 Workflow는 main PR path filter와 workflow_dispatch만 등록한다.
Push 이벤트를 추가하지 않아 기존 경량 CI와 중복하지 않는다.
모든 Job은 공통 `[self-hosted, linux, automation]`을 사용한다.
조건은 `false && pull_request && base_ref == main`으로 항상 차단한다.
수동 실행해도 Job은 실행되지 않으며, 이 차단을 단순히 제거해서는 안 된다.
최소 권한 contents:read, persist-credentials:false, timeout 15분,
공지사항의 workflow/ref concurrency와 cancel-in-progress를 설정했다.
경로 필터 때문에 관련 없는 PR에서 필수 체크가 Pending일 수 있으므로
활성화 전 Branch Protection에 무조건 필수로 등록하지 않는다.

Python 표준 라이브러리는 ARM64 의존 바이너리를 추가하지 않는다.
OSV의 Linux ARM64 배포 존재는 확인했지만 runner 실제 아키텍처·glibc·도구
버전·가용 메모리는 미확인이다. Web Rolldown/Oxide/Lightning CSS ARM64
선택 항목은 기록만 읽으며 실행하지 않는다. amd64 전용 도구는 추가하지 않았다.

공통 러너 라벨, read-only token, credential 제거는 OS 격리가 아니다.
PR Python 코드 자체, Gradle, npm/Python lifecycle, 이전 작업 잔여물,
공유 파일·계정·인증정보·Docker socket 접근을 별도 통제해야 한다.
N12 실행 제한을 완화하거나 우회하지 않는다.

외부 전송 후보는 npm/Maven/PyPI 패키지명·버전 및 OSV 조회 정보다.
private registry URL·토큰·env·DB 데이터·소스코드는 custom inventory에서 제외한다.
도구 다운로드는 GitHub release, 조회는 OSV API/관련 서비스에 접근할 수 있어
정확한 endpoint와 전송 필드를 고정 버전 실측 후 승인해야 한다.
npm audit 대안은 bulk advisory 및 fallback endpoint로 정보 전송이 발생할 수 있다.

실제 도입 시 순차 검사, 전용 HOME/cache/scratch, 프로세스 그룹, timeout,
메모리·디스크 사전/실행 중 감시, 취소 후 소유 프로세스·경로만 정리를 구현한다.
초기 제안 예산은 단일 scanner, GOMEMLIMIT=512MiB·GOMAXPROCS=1,
단계 5분·Job 15분이다. 안전 한도로 검증된 값이 아니며 강제 메모리 상한도 아니다.
DB 전체 다운로드·전역 캐시 삭제·자동 재시도는 사용하지 않는다.
1~2분 경량 목표와 실제 검사 시간은 실측하지 않았다.

## 재검증·대응 절차

```bash
python3 -I -B -m unittest discover -s tests/infra -p 'test_dependency_security.py' -v
```

합성 결과는 실제 취약점 결과가 아니다. 도구 업그레이드 시 JSON/종료 코드와
ARM64 artifact digest를 다시 검토한다. 취약점 발견 시 runtime/dev·범위·
고정 버전 적용 가능성을 담당자에게 전달하고 별도 수정 PR로 처리한다.
오류·네트워크 실패 시 범위를 성공으로 줄이지 말고 원인을 확인한다.
취약점 심각도별 Merge 차단 임계값·예외 승인·재검사 주기는 팀 합의 전 미확정이다.


## Commit 전 최종 검토 보완 이력

이번 검토 시 최신 원격 main은 `72627f2b1d3c5ed1002820d6fa1fb7afec811db1`이고,
PR #142는 2026-11-24 10:54:35 UTC에 병합됐다. 본 브랜치 HEAD는
`d4dde78ec46a79c8956a92af1ae3081fe974b56f` 그대로다. 원격 compare에는
Web package.json/lock, 백엔드 종료 정책, 기존 CI 등의 변경이 있으나
이 신규 파일 4개와 N12 인터페이스 변경은 없다. fetch·merge·rebase하지 않았다.
287/286 및 59/58 집계는 **이전 기준 소스**의 입력 준비 결과이며,
최신 main의 검사 결과나 집계로 사용할 수 없다.

### 정확한 2.7.1 인터페이스 근거

최신 홈페이지 설명에만 의존하지 않고 다음 고정 태그 소스를 확인했다.

- [custom extractor, 49~83행](https://github.com/google/osv-scanner/blob/v2.7.1/internal/scalibrextract/language/osv/osvscannerjson/extractor.go#L49)
- [생태계 매핑, 86~137행](https://github.com/google/osv-scanner/blob/v2.7.1/internal/scalibrextract/language/osv/osvscannerjson/extractor.go#L86)
- [공식 custom fixture](https://github.com/google/osv-scanner/tree/v2.7.1/internal/scalibrextract/language/osv/osvscannerjson/testdata)
- [JSON 모델·omitempty·group·package](https://github.com/google/osv-scanner/blob/v2.7.1/pkg/models/results.go#L194)
- [소스 명령의 오류/출력 처리, 151~171행](https://github.com/google/osv-scanner/blob/v2.7.1/cmd/osv-scanner/scan/source/command.go#L151)
- [종료 코드 및 logger 오류 처리, 110~138행](https://github.com/google/osv-scanner/blob/v2.7.1/cmd/osv-scanner/internal/cmd/run.go#L110)
- [all-packages 조회 불가 항목 재포함, 160~164행](https://github.com/google/osv-scanner/blob/v2.7.1/pkg/osvscanner/osvscanner.go#L160)
- [vulnerability 판단과 suppression, 401~436행](https://github.com/google/osv-scanner/blob/v2.7.1/pkg/osvscanner/osvscanner.go#L401)
- [고정 버전 라이선스](https://github.com/google/osv-scanner/blob/v2.7.1/LICENSE)

입력은 results[].packages[].package의 name/version/ecosystem이다.
npm·PyPI·Maven 식별자를 사용하며 Maven 이름은 groupId:artifactId다.
Go struct의 source는 생략 시 zero value지만, 실제 스캐너 왕복은 미검증이다.
출력은 같은 package 구조 아래 vulnerabilities, groups를 가지며
빈 vulnerabilities/groups는 omitempty로 생략될 수 있다.
테스트의 버전 표기 fixture는 이 구조를 기반으로 패키지명을 바꾼 합성 자료다.
CVSS 원문·aliases·해당 package의 ECOSYSTEM/SEMVER fixed event를 처리한다.
GIT fixed commit을 배포 버전으로 잘못 보고하지 않는다.
지원하는 버전 표기 부분집합 밖 입력은 조용히 누락하지 않고 실패한다.

정확한 종료 코드는 0 정상 반환, 1 취약점/기타 finding, 127 일반/기록 오류,
128 패키지 없음, 129 API 오류, 130 잘못된 config다.
ErrAPIFailed는 소스에 미사용 TODO가 있어 실제 네트워크 오류가 반드시
129라고 가정하지 않는다. 127/129의 network/DB 세부 구분은 별도 증거가 필요하다.
1은 license/deprecation도 포함할 수 있으므로 취약점 없는 exit 1은 지원 profile
범위 불명으로 거부한다. uncalled/unimportant group만 있으면 취약점이 있어도
exit 0일 수 있으며, 명시적 experimental_analysis가 있을 때만 수용한다.
그 외 exit와 JSON 불일치는 여전히 실패한다.

### 보수적인 결과 판정 보완

**입력 목록 일치 + OSV exit 0/1 + 사용자가 작성한 receipt만으로
모든 package 조회 성공 또는 승인된 실행 출처가 입증되지 않는다.**
all-packages는 재포함된 조회 불가 항목도 포함할 수 있다.
또한 오류 기록과 finding이 함께 있으면 run.go의 finding 분기가 먼저 반환할 수 있다.
따라서 현재 구현은 파싱 가능한 결과도 다음처럼 분리한다.

| 필드 | 현재 판정 |
|---|---|
| execution_status | reported_completed: receipt의 실행 완료 보고를 파싱함; 인증된 실제 실행 증거는 아님 |
| source_hash_linkage_verified | source 및 파일 해시 연결이 맞으면 true |
| provenance_verified | 항상 false: 승인된 collector/실행 진본성 검증 미구현 |
| coverage_status | query_unverified: per-package 조회 성공 ledger 없음 |
| finding_status | found 또는 none_reported; 미발견 확정 의미가 아님 |
| policy_status | blocked_incomplete |
| status / CLI | partial / 2 |

오류 outcome은 오류 상태를 유지하고 finding_status=unverified로 둔다.
원본 JSON을 삭제하지 않는다. 결과에 없는 조회 성공 건수를 생성하지 않는다.
완전한 범위를 별도로 입증하는 실행 제어기는 이번 범위에 포함하지 않았다.
no_findings/findings의 기존 일반 정책(0)은 미래 검증된 완전 결과를 위한
상태 모델로 남아 있으나, **현재 OSV import는 이 상태로 승격하지 않는다.**
팀의 승인 없이 partial을 exit 0으로 바꾸지 않는다.
NLP뿐 아니라 Web·Backend도 현재 import만으로는 최종 CI 성공이 되지 않는다.

Backend의 Tool SHA는 형식·기록만 확인하며 승인 allowlist/서명/실행 인증을
검증한 것이 아니다. 세 configuration 키를 정확히 요구하고 각 graph hash와
configuration·source 입력 hash를 검증하지만, scope와 graph를 함께 조작할 수
있는 공격자의 진본성은 hash로 증명할 수 없다. 현재 결과는 이를 미확인으로 기록한다.
내부 project component는 외부 Maven 좌표로 만들지 않으며 BOM/constraint와
선택된 module 버전만 후보로 사용한다. classpath에 미해결 항목이 있으면
입력 범위도 partial이다. 오래된 증거는 source/hash가 다르면 거부한다.

### 추가 결함 수정과 남은 경계

- Web alias의 실제 package name과 요청 slot을 분리했다. 직접 여부는 slot으로
  판단하며 lock_path와 requested_name을 occurrence에 보존한다.
  다른 버전은 ecosystem/name/version 키가 다르므로 query에서 합쳐지지 않는다.
  registry URL의 package prefix가 좌표와 다르면 실패한다.
  alias 실제 이름을 확인할 수 없으면 추정하지 않고 거부한다.
- NLP torch는 distribution_source=pytorch-cpu, coordinate_status=candidate다.
  일반 PyPI 좌표의 취약점 조회가 CPU wheel 자체의 완전 검증은 아니다.
  서로 다른 runtime/dev 버전은 별도 occurrence로 보존한다.
  lock 안에 같은 정규화 이름의 서로 다른 marker별 버전이 있으면 명시적
  CONFLICTING_PIN으로 거부한다. marker grammar 전체 지원은 미구현이다.
- 읽기는 8MiB+1로 제한하고 JSON 깊이 64·구조 토큰 150,000 상한을 둔다.
  읽기 전후 파일 identity/크기/mtime을 비교한다.
- 기존 심볼릭 링크·상위 링크·Windows reparse flag를 거부하고,
  POSIX에서는 가능한 경우 O_NOFOLLOW를 사용한다. 출력은 O_EXCL·0600으로
  생성하며 기존 파일을 덮어쓰지 않는다. CLI 인자 오류는 고정 진단으로 바꿨다.
- CVSS 기본 metric·prefix·중복 metric과 수정 버전 표기를 검증한다.
  withdrawn advisory 및 지원하지 않는 범위/표기는 확인된 finding으로 확정하지 않는다.

경로 검사는 공유 파일시스템을 강제로 격리하는 기능이 아니다.
상위 디렉터리를 동시에 바꾸는 적대적 writer에 대한 완전한 race 방어,
Windows ACL/handle 기반 격리는 미검증이며 승인된 전용 디렉터리가 전제다.
현재 상수 false는 현재 Workflow 버전의 차단일 뿐이다. PR 작성자가 Workflow를
바꿀 수 있으므로 runner 접근 제어·승인·격리는 관리자 측 통제가 필요하다.
실제 실행 제어기의 timeout·자원 상한·취소 시 프로세스 그룹 종료·소유 경로 정리,
바이너리 digest/SLSA 검증·외부 전송 허용 목록은 계속 후속 승인 조건이다.

팀에서 결정할 사항은 partial의 보고/필수 체크 정책, 완전 조회 증거 계약,
승인된 source/tool SHA 검증 방식, 취약점 severity별 차단 임계값이다.
이번에는 보수적 non-zero를 유지했으며 Workflow를 활성화하지 않았다.


공식 Maven 좌표는 [v2.7.1 junit fixture](https://github.com/google/osv-scanner/blob/v2.7.1/cmd/osv-scanner/internal/testcmd/testdata/offline-dbs/Maven/GHSA-269g-pwp5-87pp.json)의 Maven / junit:junit 형식으로 재확인했다.
완전한 PEP 440·npm·Maven 버전/마커 해석기를 새로 구현한 것은 아니다.
지원 표기 부분집합 밖 입력은 실패로 남기며 스캐너 실동작 검증 전까지 성공 범위를 넓히지 않는다.
실제 전체 OSV JSON 크기도 미측정이다. 8MiB·JSON 복잡도 상한 초과는 명시적 실패이며 결과를 잘라서 정상 처리하지 않는다.

## lockfile 변화에 대한 회귀 검증

최초 기준 `d4dde78ec46a79c8956a92af1ae3081fe974b56f`의 Web occurrence 287 / coordinate 286과 NLP 59 / 58은 과거 측정 이력이다. 테스트 통과 조건으로 고정하지 않는다.

최신 main `72627f2b1d3c5ed1002820d6fa1fb7afec811db1` 통합 검증에서 Web occurrence 288 / coordinate 287을 확인했다. 이는 해당 SHA의 오프라인 lockfile 후보 목록이며 설치 환경 또는 취약점 검사 결과가 아니다. NLP는 occurrence 59 / coordinate 58이며 환경 marker는 평가하지 않았다.

repository lockfile 테스트는 표준 json 모듈로 원본 packages를 독립적으로 읽고 root 항목만 제외한다. production inventory 함수나 변환 helper로 기대값을 만들지 않는다. 전체 경로 집합, occurrence 개수, 중복 경로, 경로별 생태계·실제 package명·버전, 고유 coordinate 개수를 비교한다. alias의 실제 name과 nested 경로도 원본 기록을 기준으로 확인한다.

고정 합성 fixture의 명확한 기대값은 유지한다. 추가·제거·버전 변경, 같은 coordinate의 복수 경로, 누락·중복·예상 밖 경로·root 포함·좌표 변조와 빈/손상 lockfile을 별도로 검증한다. 기존 alias·scoped/nested·optional/platform·link 및 비표준 registry의 지원/거부 정책을 변경하지 않는다.

초기 통합 검증의 실패는 테스트의 고정 기대값 287과 최신 lockfile 288의 차이였다. scanner 운영 활성화, 새로운 조회 증거 또는 production 파서 변경으로 해결한 것이 아니다.
