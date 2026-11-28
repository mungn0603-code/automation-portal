# N12 ResolutionResult·bootJar 후속 검증 준비

이 문서는 기존 증적과 실행 계획이다. 새 Gradle 실행·bootJar 빌드·Actions 실행 결과가 아니다.
기준 main: `93cf9f150d66020b1d70865e30cf1deb369a1523`.
PR #134는 조사 시 OPEN, HEAD는 `2a189b4804a0b44df435478da42c5a9ab0be8a0f`다.
기존 N12 문서·Workflow는 변경하지 않았다.

## 원본 artifact

[실행 45100137473](https://github.com/mungn0603-code/automation-portal/actions/runs/45100137473)

- ZIP SHA-256: `672e911ce6aa8c0d55176a7ec17818f115ffe83b89d4d46689b82aa15171b0a1`
- 검사 merge commit: `e564bb627a589fca209c7ab17ff68f2a5834ea9d`
- PR head: `2a189b4804a0b44df435478da42c5a9ab0be8a0f`
- CRC 정상. 보고서 3개, 미해결 JSON 3개, scope.json, result.json 총 8개.
- 원본 ZIP은 추출·수정·저장소 복사하지 않았다.

| Configuration | 기존 성공 | 미해결 | 시간 | 최소 관측 가용 RAM | 최대 관측 scratch |
| --- | --- | --- | --- | --- | --- |
| runtimeClasspath | true | 0 | 62.8초 | 3106MiB | 272MiB |
| compileClasspath | true | 0 | 25.5초 | 3309MiB | 201MiB |
| testRuntimeClasspath | true | 0 | 28.1초 | 3319MiB | 202MiB |

scratch는 샘플링 관측치이며 정확한 피크·다운로드 총량이 아니다. bootJar 예산으로 재사용하지 않는다.
기존 직접 목록의 관측 버전은 모두 후보값과 일치한다: Boot 4.1.2, springdoc 3.2.0,
Lombok 1.18.48, PostgreSQL JDBC 42.7.14, Flyway PostgreSQL 12.4.0, JUnit launcher 6.0.3.
Logback classic/core 1.5.38, Jackson core/databind 2.21.8, commons-logging 1.3.6 등은
기존 직접 목록에 없어 후속 조사 대상이다. 직접 목록에 전이 항목이 없다는 것만으로 기존 문서 오류는 아니다.
텍스트의 중복·constraint 관측을 정확한 component 수·전이 개수·배포 JAR 개수로 사용하지 않는다.

## 도구 계약

- `infra/scripts/n12-resolution.init.gradle`: build.gradle 수정 없는 임시 init script.
- `infra/scripts/n12-graph.schema.json`: configuration별 JSON Schema 2020-12.
- `infra/scripts/n12_audit.py`: 표준 라이브러리 기반 오프라인 ZIP·집계·bootJar 도구.
- `tests/infra/test_n12_audit.py`: 합성 그래프·JAR·ZIP 회귀 테스트.

JSON은 schema/configuration/root/components/edges를 기록한다.
component: id/kind/group/name/version. edge: from/requested/selected/direct/constraint/failure.
module/project/unknown을 구분하고 모르는 ID의 좌표는 만들지 않는다.
실패 예외 클래스만 기록하며 URL·원본 예외·환경변수·캐시 절대 경로를 내보내지 않는다.
정확한 root variant에서 시작해 resolved variant별로 순회한다. 순환·반복 방문을 제한한다.
component ID와 동일 edge는 중복 제거한다. configuration별 module 수와 전체 합집합은 별도다.
constraint는 일반 직접/전이 edge 수에서 제외해 별도 집계한다.
직접이면서 전이 경로도 있는 module과 전이 전용 module을 구분한다.
미해결 edge는 JSON에 남기고 Gradle task·Python summary를 실패시킨다.
JSON Schema 외에 Python validator가 정확한 int schema=1, ID·참조·direct flag·해결/미해결 배타성을 검사한다.

[ResolutionResult](https://docs.gradle.org/current/javadoc/org/gradle/api/artifacts/result/ResolutionResult.html),
[variant별 의존성](https://docs.gradle.org/current/javadoc/org/gradle/api/artifacts/result/ResolvedComponentResult.html),
[resolved variant](https://docs.gradle.org/current/javadoc/org/gradle/api/artifacts/result/ResolvedDependencyResult.html)를 검토했다.
현재 공식 문서는 9.9.2이며 9.9.1 고정 문서는 조회하지 못했다.
사용 API는 문서상 9.9.1 이전 도입됐지만 **9.9.1 Groovy 컴파일·실행 호환성은 미검증**이다.

## 승인 후 그래프 실행 — 이번에는 미실행

별도 API 소스 복사본, HOME/GRADLE_USER_HOME/TMPDIR/project-cache를 사용한다.
자식 프로세스 환경은 PATH·JAVA_HOME·고정 locale 등 허용 목록으로 제한한다. DB·토큰·웹훅은 전달하지 않는다.
아래 자리표시자는 실행자가 준비한 절대 경로다. 출력은 저장소 밖 새 디렉터리이며 기존 보고서는 덮어쓰지 않는다.

```bash
cd <isolated-source>/apps/api
bash ./gradlew --no-daemon --max-workers=1 --no-parallel \
  --no-build-cache --no-configuration-cache --console=plain \
  --project-cache-dir <private-project-cache> \
  '-Dorg.gradle.jvmargs=-Xmx512m -XX:MaxMetaspaceSize=256m' \
  -I <source>/infra/scripts/n12-resolution.init.gradle \
  -Pn12OutputDir=<external-graph-dir> n12ExportGraphs
python3 -B <source>/infra/scripts/n12_audit.py summary \
  <external-graph-dir>/runtimeClasspath.json \
  <external-graph-dir>/compileClasspath.json \
  <external-graph-dir>/testRuntimeClasspath.json
```

ResolutionResult는 메타데이터 해결이다. Wrapper·플러그인 JAR·POM/module 다운로드는 발생할 수 있으나 모든 runtime JAR 다운로드와는 다르다.
원본 Gradle 로그는 artifact에 무조건 포함하지 않는다. 커밋·실행 ID·init script 해시를 별도 scope.json에 기록한다.

## bootJar 대조 — 별도 승인 필요

`n12RuntimeArtifacts` task는 실제 runtime 파일을 다운로드하고 component와 SHA-256 매핑을 만든다.
위 init script에 `-Pn12OutputDir=<external-artifact-dir> n12RuntimeArtifacts`를 별도 실행한다.
동일 커밋 bootJar가 있으면 재빌드하지 않는다. 없으면 승인 후 독립 환경에서 `bootJar`만 실행한다.

```bash
python3 -B <source>/infra/scripts/n12_audit.py bootjar <app.jar> \
  --runtime <external-graph-dir>/runtimeClasspath.json \
  --artifact-map <external-artifact-dir>/runtime-artifacts.json \
  --inventory <source>/docs/licenses/backend-direct.csv
```

우선순위: 실제 runtime artifact SHA-256 매핑 → 단일하고 일관된 META-INF/maven/.../pom.properties.
파일명만으로 좌표를 확정하지 않는다. 복수 좌표의 shaded JAR은 매핑 없으면 미확인이다.
매핑과 Maven metadata 모순은 거부한다. properties escape·continuation은 보수적으로 미확인 처리한다.
runtime/bootJar 교집합·runtime 전용·bootJar 전용·기존 직접 목록 누락·좌표 미확인을 구분한다.
runtime 전용에는 BOM/platform·좌표 미확인으로 대조 못한 JAR도 포함될 수 있어 자동 패키징 오류로 판정하지 않는다.
BOOT-INF/lib 밖 Boot loader·application classes·shaded native/code·OS 패키지는 별도 검토한다.
컴파일·압축·JAR 다운로드는 메타데이터 수집보다 자원 사용이 커진다. 기존 3GiB RAM/6GiB 디스크 기준을 bootJar 승인값으로 재사용하지 않는다.
공유 러너 담당자가 별도 예산·timeout을 정하고 가용 메모리·디스크·작업 경로 증가를 감시해야 한다. 실측 전 필요량은 미확인이다.

## LICENSE·NOTICE

근거 우선순위: 실제 artifact 원문 → 공식 저장소/릴리스 → 공식 POM → 기존 N12 문서.
도구는 LICENSE/NOTICE/COPYING/COPYRIGHT 후보의 경로·SHA-256·크기를 기록한다. 원문 존재는 법적 검토 완료가 아니다.
후보가 없어도 고지 의무 없음으로 판정하지 않는다. 기존 SPDX는 선언 정보이며 새 버전의 SPDX·이중 라이선스·고지 범위는 미확인이다.
원문은 별도 고지 패키지에 보관하고 담당자가 저작권·수정 표시·재배포 조건을 확인한다.
기존 notice-requirements.csv는 삭제·덮어쓰지 않고 후속 수정안을 검토한다.

## Actions 설계·안전한 후속 순서

이번에는 Workflow를 추가하거나 수정하지 않았다. 권장안은 #134 결과와 Workflow를 보존하고 별도 임시 n12-resolution-audit.yaml을 후속 PR에 추가하는 것이다.
bootJar는 별도 Job/단계로 나누어 명시적 승인 후 실행한다. 기존 PostgreSQL/NLP CI는 변경하지 않는다.
기존 N12 Workflow 확장은 이번 첫 실행에서 선택하지 않는다. 공유 러너 직접 실행은 별도 접근 권한·승인·증적 수집 절차가 있을 때만 대안이다.
새 수동 Workflow는 default branch 등록 조건을 확인한다. #134 Workflow는 PR paths 조건만 지원한다.

- Java 21/Wrapper 9.9.1/contents:read/persist-credentials:false와 독립 캐시를 유지한다.
- 시간·JVM·자원 감시·소유권 검사·자동 재시도 금지를 유지한다.
- 해당 실행이 소유한 경로·프로세스만 정리한다. shared cache·전체 Docker 정리는 금지한다.
- 같은 PR concurrency는 다른 PostgreSQL CI·다른 팀 Job의 동시 실행을 막지 못한다.
- 기존 관측 RAM은 예약 자원이 아니다. 공유 러너 실행 시간을 조율한다.

1. 도구·API 계약 리뷰 후 Commit/Push/PR/실행을 별도 승인한다.
2. 실제 9.9.1에서 init script를 처음 검증하고 그래프 JSON을 스키마 및 Python validator로 확인한다.
3. 그래프 3개·summary.json·unresolved.json·scope.json·validation-result.json을 artifact로 보관한다.
4. 별도 승인된 artifact 다운로드/bootJar 단계에서 SHA 매핑·JAR 대조·고지 후보 증적을 보관한다.
5. 실패 시 부분 결과를 보존하고 자동 재시도하지 않는다. 소유권이 확인된 실행 경로만 정리한다.
6. 성공 후 실행별 새 디렉터리로 artifact를 받아 입력 해시·커밋을 비교하고 N12 문서 갱신 PR을 별도 준비한다.

ZIP은 추출하지 않는다. 경로 탈출·역슬래시·드라이브 경로·중복·symlink·암호화·CRC·크기/팽창 한도를 검사한다.
기본 한도는 entry 128MiB, 전체 512MiB, 20,000 entries, 팽창 1000배다.
정상 배포물이 초과하면 한도를 무조건 제거하지 말고 실제 크기·자원 예산을 검토한다.


## Python 정확성 보완과 첫 ResolutionResult CI

전체 감사 `summary`는 빈 입력·누락·중복·예상 밖 configuration을 거부한다.
입력 파일은 configuration과 같은 basename의 JSON이어야 하며 내부 선언과 대조한다.
부분 분석은 `summary --partial`로만 허용하며 출력 audit_mode=partial로 표시한다.
root에서 resolved edge(constraint 포함)를 따라 도달성을 검사하고 orphan은 실패한다. 순환은 방문 집합으로 종료한다.
artifact-map은 객체/필수 키/schema/배열/entry/component/해시 타입을 검증한다. CLI는 고정된 안전 오류를 출력하고 비정상 종료한다.
bootJar 및 원본 ZIP 해시는 64KiB 청크로 계산한다. 내부 JAR 파싱의 기존 크기 제한은 유지한다.

이 JSON은 component-level 집계다. 순회 자체는 variant별이지만 edge 결과에는 variant ID/attributes/capabilities가 없다.
동일 component-level edge는 합쳐지므로 완전한 variant별 edge 목록으로 사용하지 않는다.
rich version constraint의 모든 조건을 재현하는 형식도 아니다. 첫 실행에서는 component ID·선택 버전·직접/전이·constraint 정확성을 확인한다.

### 별도 임시 Workflow

파일: `.github/workflows/n12-resolution-audit.yaml`.
동일 저장소 PR만 실행하고 fork는 Job 조건으로 거부한다. paths는 Workflow·init script·schema·Python 도구·테스트다.
main Push와 수동 실행 이벤트는 없다. 해당 파일들이 포함된 PR에서 최초 실행을 요청할 수 있으며 default branch 수동 등록은 필요하지 않다.
PR 생성 자체가 기존 PostgreSQL 2개 Job과 NLP 무결성 Job도 실행할 수 있다. NLP pytest는 해당 paths 변경이 없으면 대상이 아니다.
기존 Workflow와 concurrency가 다르므로 다른 CI와의 동시 실행을 막지 못한다. 러너 현황·안전 시간대는 미확인이다.

Java 21, Python 3.12, Wrapper 9.9.1, contents:read, persist-credentials:false를 사용한다.
독립 소스/HOME/Gradle cache/project cache/venv와 소유권 마커를 사용하며 기존 shared cache는 삭제하지 않는다.
최초 가용 RAM 3GiB·디스크 6GiB, 실행 중 RAM 1.5GiB·디스크 3GiB 및 scratch 3GiB 감시를 적용한다.
이 값은 이전 그래프 수집을 참고한 보수적 중단 기준이며 예약 자원·프로세스 hard limit·bootJar 승인값은 아니다.
Gradle 힙 512MiB/Metaspace 256MiB, Wrapper 힙 128MiB, worker 1, Job 20분/주 단계 15분/Gradle 6분 제한이다.
Gradle task는 n12ExportGraphs 한 개다. n12RuntimeArtifacts/bootJar/build/test/bootRun은 호출하지 않는다.

### 스키마 검증기 설치

Job 전용 venv에 wheel만 설치하며 버전은 다음과 같이 고정한다.

- jsonschema 4.25.1
- attrs 25.4.0
- jsonschema-specifications 2023.12.1
- referencing 0.36.2
- rpds-py 0.27.1
- typing-extensions 4.15.0

PyPI HTTPS 및 files.pythonhosted.org 접근이 필요하다. no-deps/no-cache-dir/only-binary/retries=0을 사용한다.
버전 고정은 배포 파일 해시 고정과는 다르다. 해당 wheel 조합의 실제 설치는 이번 작업에서 실행하지 않았다.
설치 실패 시 Job 실패와 단계 상태만 남기고 스키마 검증 성공으로 표시하지 않는다.
로컬 기존 WSL 검증기는 jsonschema 4.19.2이므로 CI 예정 버전 4.25.1 설치 검증과 구분한다.

JSON Schema 단계는 Draft202012Validator.check_schema와 3개 그래프의 구조 검사를 수행한다.
이어 별도 Python 의미 단계에서 파일명·3종 완전성·정확한 int schema·ID·edge·root 도달성을 검사한다.
스키마 형식 검사를 실행하지 않았거나 설치가 실패하면 의미 검사만으로 전체 성공 처리하지 않는다.

### Artifact와 실패 처리

성공 artifact는 그래프 3개, summary.json, unresolved.json, scope.json, validation-result.json의 7개 파일이다.
scope는 실제 GITHUB_SHA, PR HEAD, Wrapper, 실제 Java 버전, 도구 SHA-256, 실행 ID/attempt를 기록한다.
JSON에 URL·개인 경로 패턴이 있으면 업로드 대상으로 복사하지 않는다. 원본 Gradle/pip 진단 로그·전체 환경변수는 업로드하지 않는다.
실패 시 가능한 단계·exit code·guard·오류 타입·자원 관측을 validation-result.json에 남긴다.
Gradle이 실패하면 부분 그래프가 있더라도 구조 검증을 통과하지 않은 원본 JSON은 업로드하지 않는다.
따라서 실제 미해결 edge 원문이 항상 실패 artifact에 남는다고 보장하지 않는다.
artifact 업로드 실패는 Job 실패이며 이후 always 정리를 시도한다. 강제 종료/러너 장애 시 정리 보장은 없다.
해당 run ID/attempt와 실제 scratch 경로 소유권을 확인한 뒤 그 경로만 운영 담당자가 정리한다. 자동 재시도·전역 정리는 금지한다.

첫 실제 Gradle 9.9.1 실행과 Groovy API 동작은 여전히 미검증이다.
결과와 입력 해시를 보존한 뒤 임시 Workflow는 후속 승인 변경으로 제거하거나 범위를 재검토한다.
N12 전체 완료 및 bootJar/LICENSE/NOTICE 검증 완료로 처리하지 않는다.


## 3단계 구현 기록 — runtime artifact와 bootJar 비교 준비

이 절은 앞선 미실행 계획을 보완한 최신 상태다. 위의 최초 실행 미검증·구버전 CLI 설명은
당시 이력으로 보존한다. 실제 runtime artifact 수집·bootJar 빌드·LICENSE/NOTICE 감사는 여전히 미실행이다.

### 확인된 ResolutionResult 증적과 기준 커밋

[실행 45106066204, 성공 attempt 5](https://github.com/mungn0603-code/automation-portal/actions/runs/45106066204/attempts/5)의
원본 `n12-resolution-45106066204-5.zip`은 SHA-256
`4cf5f657af0c44f72625180f5fb17ea2bf5688f1e31bf0b697f39d3d8ecd1b30`이며 CRC 정상이다.
그래프 3개, summary.json, unresolved.json, scope.json, validation-result.json 총 7개다.
검사 소스 merge commit은 `989a991a14c90f90333bb9641cc744df75590691`, PR HEAD는
`7abfbd9c31c3cbb4cfb73d51e3b8049ea16aa1e9`, Gradle 9.9.1 / Java 21.0.13이다.

| 구성 | module component 수 | unresolved |
| --- | ---: | ---: |
| runtimeClasspath | 99 | 0 |
| compileClasspath | 95 | 0 |
| testRuntimeClasspath | 136 | 0 |
| 세 구성 고유 모듈 합집합 | 143 | 0 |

143은 선택된 GAV 모듈의 합집합이다. 실제 다운로드 파일 수, 배포 JAR 수, 검증된 라이선스 수가 아니다.
기존 텍스트 보고서와 configuration별 선택 GAV 집합은 일치한다. 기존 직접 의존성 목록에 없는
131개 합집합 모듈은 후속 조사 대상이며 131개 배포 라이브러리라는 뜻은 아니다.
`license_review_complete=false`를 유지한다.

이 작업의 원격 main 확인값은 `5c098f7f60cebbb4adca761b06c4bea88cd0c988`이다.
기존 작업 기준 `93cf9f150d66020b1d70865e30cf1deb369a1523` 이후 업무 코드 등 변경이 있으므로
옛 그래프 결과를 최신 main의 배포물 검증 결과로 확대하지 않는다. 실제 실행 전 하나의 immutable
소스 커밋을 선택하고 그 소스에서 그래프·artifact-map·bootJar를 함께 확보한다. 이 작업에서 병합하지 않았다.

### 구현된 추출·검증 계약

`n12ExportGraphs` 본문과 그래프 schema 1은 보존했다. `n12RuntimeArtifacts`만 schema 2로 확장했다.
각 파일에 component ID/GAV, filename, size, SHA-256, artifact_id, type, classifier, variant를 기록한다.
동일 component의 여러 파일을 삭제하거나 GAV 집합으로 축약하지 않는다. artifact_id는 정렬된 레코드와
발생 순번을 해시한 보고서 내 식별자이며 Gradle의 영구 artifact ID라고 주장하지 않는다.
variant.id는 displayName의 해시이며 전역 고유 variant ID가 아니다. 허용 목록의 variant attributes만 출력한다.
type은 `artifactType` attribute가 있을 때만 기록한다. classifier는 공개 ResolvedArtifactResult에서
직접 확인하지 못하므로 null이며 파일명으로 추정하지 않는다. 캐시 절대 경로·원본 displayName은 내보내지 않는다.

[ResolvedArtifactResult](https://docs.gradle.org/current/javadoc/org/gradle/api/artifacts/result/ResolvedArtifactResult.html)와
[ResolvedVariantResult](https://docs.gradle.org/current/javadoc/org/gradle/api/artifacts/result/ResolvedVariantResult.html)의
공개 API를 검토했다. 문서 조회 버전은 9.9.2이며 새 runtime task의 9.9.1 컴파일·실행은 **미검증**이다.
앞선 성공 증적은 기존 n12ExportGraphs만 실행한 결과다.

runtime task는 기존 옵션에 다음 필수 속성을 추가로 요구한다. 아래는 승인 후 사용 계약이며 이번에는 실행하지 않는다.

- `-Pn12SourceCommit=<40자리 소스 SHA>`
- `-Pn12RuntimeGraph=<runtimeClasspath.json 절대 경로>`
- `-Pn12GraphScope=<새 graph-scope.json 절대 경로>`
- `-Pn12OutputDir=<새 외부 출력 디렉터리>`

새 graph-scope.json은 `commit`, `runtime_graph_sha256`을 포함한다. 후자는 실제 그래프 파일 바이트의 SHA-256이다.
runtime-artifacts.json의 provenance에는 같은 commit, runtime_graph_sha256, gradle_version을 기록한다.
수집 task는 그래프 구성명·scope 커밋·그래프 해시를 먼저 검사하며 기존 출력 파일을 덮어쓰지 않는다.
기존 scope.json에는 이 그래프 해시가 없으므로 그대로 최신 검증 완료 증적으로 사용할 수 없다.

새 bootjar-scope.json은 `commit`, `runtime_graph_sha256`, `artifact_map_sha256`, `bootjar_sha256`을 포함한다.
실행자는 고정 소스 checkout을 확인한 신뢰된 CI에서 scope를 생성해야 한다. scope는 서명이나 소스 빌드 증명이 아니다.
도구는 입력 파일의 실제 SHA-256, scope 간 커밋, 그래프 내 component와 artifact-map component를 대조한다.
누락된 연결 정보는 unverified, 서로 다른 커밋·해시·component는 입력 오류로 실패한다.
Git blob LF 바이트와 Windows CRLF 작업 사본의 도구 해시가 다를 수 있으므로 소스 바이트 기준도 기록한다.

```bash
python3 -B <source>/infra/scripts/n12_audit.py bootjar <app.jar> \
  --runtime <graph-dir>/runtimeClasspath.json \
  --artifact-map <artifact-dir>/runtime-artifacts.json \
  --graph-scope <evidence-dir>/graph-scope.json \
  --bootjar-scope <evidence-dir>/bootjar-scope.json \
  --inventory <source>/docs/licenses/backend-direct.csv
```

출력은 JSON이다. runtime artifact 수, 고유 artifact component 수, runtime graph module 수,
BOOT-INF/lib JAR 수는 각각 집계한다. 좌표·파일명·해시 중복 목록도 각각 보관한다.
`both/runtime_only/bootjar_only` 호환 필드는 `coordinate_sets_only=true`인 좌표 집합일 뿐 파일 일치 증명이 아니다.
파일별 comparison_status와 runtime_only_artifacts/bootjar_only_jars를 우선 사용한다.

- 동일 GAV와 SHA-256(크기 포함)이 유일한 미사용 레코드와 일치해야 파일 비교가 통과한다. 파일명은 식별 근거가 아니다.
- GAV가 같아도 해시가 다르면 coordinate_match_hash_mismatch, 최종 mismatch다.
- 다른 바이트의 복수 artifact는 개별 비교한다. 동일 GAV·동일 해시의 복수 후보를 식별할 수 없으면 ambiguous_runtime_artifacts/unverified다.
- 같은 runtime 레코드를 여러 boot JAR에 중복 대응시키면 duplicate_bootjar_artifact/mismatch다.
- Maven metadata가 없더라도 artifact-map의 유일한 바이트 해시 매핑은 좌표 근거가 될 수 있다.
- 복수 후보·불명확한 Maven metadata는 unknown_coordinate다. filename만으로 확정하지 않는다.
- 그래프에는 있지만 전체 artifact-map에 파일이 없는 component는 별도 목록으로 기록한다. constraint나 이름만 보고 BOM으로 단정하지 않는다.
- schema 1의 구형 map은 읽을 수 있지만 provenance와 파일 메타데이터가 부족하므로 verified로 처리하지 않는다.
- unknown, unmatched runtime artifact, 누락 출처가 있으면 최종 verified가 아니며 CLI는 종료 코드 1이다.
- verified는 이 범위의 파일 대응만 의미한다. LICENSE/NOTICE·애플리케이션 코드·Boot loader·OS 패키지 감사는 완료가 아니다.

outer JAR 해시, ZIP CRC, nested JAR 및 고지 후보 해시는 64KiB 청크로 처리한다.
내부 JAR는 seek 가능한 ZipExtFile로 읽고 전체 outer/nested JAR를 bytes로 올리지 않는다.
Maven properties는 1MiB 이하만 읽는다. 기존 ZIP 경로·중복 entry·symlink·암호화·크기/팽창 한도는 유지한다.
빈 BOOT-INF/lib, 손상 ZIP, 미해결 그래프, 잘못된 map은 실패한다.

### 비활성 bootJar Workflow 설계안 — 문서만, 실행 파일 없음

기존 PostgreSQL·NLP·N12 Workflow는 변경하지 않았다. PR 생성으로 bootJar를 실행하는 Workflow도 추가하지 않았다.
실행 구현은 별도 승인이 필요하며 다음 조건을 충족해야 한다.

1. 그래프 성공 증적과 다른 신규 수동 승인 Job/Workflow를 사용하고 고정된 소스 SHA를 검증한다.
   workflow_dispatch는 기본 브랜치 등록 조건도 확인한다. 임시 PR push 트리거를 임의로 추가하지 않는다.
2. Java 21/Wrapper 9.9.1, contents:read, persist-credentials:false를 유지한다.
   `n12ExportGraphs`, `n12RuntimeArtifacts`, `bootJar`만 명시적으로 계획하고 build/test/bootRun은 실행하지 않는다.
   실제 task dependency도 첫 실행 전에 확인한다. runtime JAR 다운로드와 bootJar 생성은 각각 자원 사용을 기록한다.
3. 실행마다 전용 source/HOME/Gradle cache/project cache/TMPDIR/scratch와 소유권 마커를 준비한다.
   DB·NLP·웹훅 비밀값을 전달하지 않는다. 공유 캐시 및 시스템 경로는 정리하지 않는다.
4. worker 1, no-daemon/no-parallel/no-build-cache/no-configuration-cache, JVM 힙·Metaspace 상한과
   Wrapper JVM 상한을 설정한다. 시작 예산은 승인 전 확정하지 않는다. 기존 시작 RAM 3GiB/디스크 6GiB를
   낮추지 않으며, 이 값이 bootJar에 충분하다는 증거는 없다. 운영자와 동시 실행 회피 시간대를 합의한다.
5. 단계별 timeout과 전체 Job timeout을 두고 가용 RAM·디스크·scratch 증가를 실행 중 감시한다.
   임계치 위반 시 해당 작업 프로세스 그룹만 종료한다. Gradle JVM 제한은 공유 러너 전체 hard limit이 아니다.
6. 자동 재시도하지 않는다. 실패 상태·exit code·guard와 부분 증적을 남기고 소유권이 확인된 해당 실행 경로만 정리한다.
   강제 종료·러너 장애 시 정리는 보장되지 않으므로 운영자 확인 절차를 둔다.
7. 기본 artifact는 scope들, graph JSON, runtime-artifacts.json, 비교 JSON, 정규화한 비교 CSV, 자원 측정 결과다.
   CSV 변환기는 아직 구현하지 않았으며 JSON을 기준 증적으로 사용한다. bootJar 전체 업로드는 기본 비활성이다.
   원본 Gradle 로그·환경변수·토큰·캐시 경로·절대 경로를 업로드하지 않는다.
8. 결과 파일 allowlist·크기·민감정보 검사를 통과한 뒤에만 업로드한다. artifact 업로드 실패도 전체 실패로 처리한다.

### LICENSE/NOTICE 후속 감사와 잔여 작업

실제 배포 artifact별 GAV/해시를 기존 backend-direct.csv와 비교해 목록 누락·버전 불일치를 우선 분리한다.
직접 목록에 없다는 사실은 라이선스 위반 증명이 아니다. 고지 후보가 없어도 고지 의무 없음으로 판단하지 않는다.
원문 후보의 경로/크기/해시는 확보할 수 있지만, 공식 릴리스/POM/저장소 LICENSE·NOTICE와의 비교,
SPDX 확인, 재배포·저작권·수정 표시·이중 라이선스 적용 판단은 담당자의 후속 작업이다.
현재 최종 배포 JAR 개수·실제 artifact API 동작·bootJar 패키징 옵션·배포물 전체 라이선스는 미확인이다.

이번 검증은 합성 JAR/ZIP과 Python 회귀 및 정적 검사다. 실제 Gradle, bootJar, GitHub Actions,
Docker, DB, 외부 다운로드는 실행하지 않았다. Commit/Push/실행은 결과 검토 후 별도 승인한다.


### 이번 로컬 검증 결과

- Windows Python: N12 합성 회귀 60/60 통과, 실패·skip 0.
- WSL Linux Python: N12 합성 회귀 60/60 통과, 실패·skip 0.
- Python 구문 검사: 수정한 Python 파일 2개 통과, bytecode 파일을 생성하지 않았다.
- 기존 그래프 JSON Schema 3개 및 저장된 summary 재계산 일치. 두 원본 ZIP SHA-256·CRC 정상.
- 기존 텍스트와 그래프의 configuration별 선택 GAV 집합 3개 일치.
- n12ExportGraphs 본문·그래프 schema·모든 기존 Workflow 변경 없음. git diff --check 통과.
- 위 결과는 전체 인프라 회귀 또는 실제 Gradle/bootJar/운영 라이선스 감사 결과가 아니다.
