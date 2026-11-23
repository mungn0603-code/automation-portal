# 조사 방법과 재검증 절차

## 이번 수행 방법

1. 최신 원격 main SHA를 조회하고 별도 브랜치·worktree를 만들었다. 기존 개발 worktree를 사용하지 않았다.
2. 소스·lock·Dockerfile을 UTF-8로 읽었다. Python 표준 라이브러리만 사용한 임시 조사 스크립트로 CSV를 만들었다. 도구/패키지 설치, Gradle 실행, Docker 실행, 모델 다운로드는 하지 않았다.
3. npm `packages`의 루트 항목을 제외하고 모든 설치 위치를 열거했다. `dev`, `optional`, 직접 의존성과 전이 의존성을 구분했다. 고유 이름+버전별 registry 메타데이터의 license와 lock을 비교했다.
4. NLP lock의 모든 `name==version ; marker`를 수집하고 Dockerfile의 별도 CPU torch를 합쳤다. 개발 requirements의 새 항목만 추가하고 같은 이름+버전은 중복 집계하지 않았다. marker는 버리지 않았다.
5. PyPI 버전 JSON의 license_expression을 우선 사용했다. 모호한 BSD classifier와 저작권 문구는 라이선스로 확정하지 않고 버전별 upstream LICENSE를 추가 확인했다. SPDX AND/OR와 native 번들의 추가 조건은 유지했다.
6. Backend 직접 선언은 build.gradle과 Boot/JUnit BOM, 버전별 POM을 비교했다. 부모에서 상속한 라이선스도 확인했다. Jackson BOM 재정의를 기록하되 실제 전체 그래프를 해석한 것으로 표현하지 않았다.
7. 모델 API revision 응답 SHA·카드·라이선스 파일 유무를 확인했다. 모델 가중치를 읽지 않았다. 학습 데이터 조건은 별도 문서로 구분했다.
8. Docker Hub tag/platform digest만 조회했다. 이를 현재 배포 이미지 또는 이미지 전체 라이선스/SBOM으로 취급하지 않았다.
9. 입력 SHA-256과 조회 URL·HTTP 상태·응답 SHA-256을 저장했다. HTTP 200은 접근 성공일 뿐 모든 법적 조건을 검증했다는 뜻이 아니다.

현재 입력 hash는 `inventory-summary.json`에 있다. hash 또는 기준 commit이 달라지면 해당 범위를 다시 조사한다. 버전 문자열만 같아도 배포 digest가 바뀌면 이미지 내부 검사는 별도로 갱신한다.

## Backend 전체 그래프 보완 — 이번에는 미실행

JDK 21과 해당 Wrapper가 준비된 격리 CI/빌드 환경에서 수행한다. 의존성 다운로드·Gradle 캐시는 승인된 격리 위치를 사용하고 운영 DB/컨테이너는 사용하지 않는다.

```sh
cd apps/api
./gradlew --no-daemon dependencies --configuration compileClasspath
./gradlew --no-daemon dependencies --configuration runtimeClasspath
./gradlew --no-daemon dependencies --configuration testRuntimeClasspath
./gradlew --no-daemon dependencies --configuration annotationProcessor
./gradlew --no-daemon dependencies --configuration testAnnotationProcessor
./gradlew --no-daemon buildEnvironment
```

Windows는 `gradlew.bat`을 사용한다. 충돌·BOM override·누락·platform constraint와 선택 버전을 확인하고 compileOnly/testCompileOnly, JaCoCo agent/Ant 등 도구 구성도 누락 없이 추출한다. 문제 좌표는 `dependencyInsight --dependency <name> --configuration runtimeClasspath`로 조사한다. 버전/플러그인을 이 문서 작업에서 추가하거나 변경하지 않는다.

그 결과를 실제 `bootJar`의 `BOOT-INF/lib`와 대조하고, 선택된 JAR의 LICENSE/NOTICE/POM과 재배포 조건을 수집한다. `backend-pom-edges.csv`를 그대로 최종 그래프로 승격하지 않는다. [Gradle 공식 의존성 보고 안내](https://docs.gradle.org/current/userguide/viewing_debugging_dependencies.html).

## Web/NLP 재검증

- `package-lock.json` 항목별 name/version/license/resolved/integrity와 registry의 해당 버전 JSON을 다시 비교한다. registry의 latest 버전을 사용하지 않는다.
- Web은 build-only 도구와 최종 dist에 들어간 코드/데이터를 구분한다. npm ci/build는 이번 조사에서 수행하지 않았다.
- `requirements.lock`과 Dockerfile의 torch CPU pin, requirements-dev.txt를 함께 확인한다. 실제 CPU/OS/아키텍처별 설치 결과를 확보한 후 wheel 내부 METADATA·LICENSES 및 native 종속성을 추가 점검한다.
- PyPI metadata와 wheel 내용의 라이선스가 다르면 둘 다 보존하고 upstream 근거를 확인한다. raw 문자열을 임의로 MIT 등으로 바꾸지 않는다.
- 모델 revision·모델 카드·기반 모델·학습 데이터 조건을 별도로 재확인한다. 문서 수정을 위해 모델을 로딩하거나 재다운로드할 필요는 없다.

## 이미지 및 자동화

- 배포 이미지 digest를 먼저 확정한 뒤 승인된 별도 환경에서 SBOM/OS 패키지 목록과 라이선스를 생성한다. Syft 등 추가 도구는 설치·실행 위치와 이미지 접근 영향을 먼저 검토한다. 이번에는 설치하지 않았다.
- SBOM을 생성해도 라이선스 고지·소스 제공 의무 이행이 자동 완료되는 것은 아니다.
- 소스 저장소의 CI Action checkout/setup-python/upload-artifact 및 그 실행 환경 전체의 전이 구성은 이번 4개 도구 표의 범위 밖이다. 배포에 포함되는 소프트웨어와 CI 플랫폼 자체를 혼동하지 않는다.
- 이미지 source tag와 조사 시점 digest가 일치하는지 재조회한다. Compose의 외부 `NLP_IMAGE`, `N07_PROXY_IMAGE`를 실제 배포값으로 확인해야 최종 목록이 완성된다.

## 문서 검증

- CSV 항목 수와 lock/configuration 원본 대조, 모델 revision 일치, marker 보존, 로컬 Markdown 링크, 입력 hash를 검사한다.
- 신규 파일은 untracked 상태에서 `git diff --check`에 포함되지 않으므로 별도로 UTF-8·공백·개행을 검사한다.
- 메타데이터 조회 기록에는 최초 LICENSE 경로의 404 2건과 대체한 공식 POM 성공 기록을 함께 남겼다. 최종 고지 근거는 유효한 POM/상위 POM 링크다.
- 작성일은 2026-11-22(Asia/Seoul)이다. 과거 NLP 2026-11-12 조사 결과를 이번의 배포물 실사 결과로 확장하지 않는다.

후속 환경 점검: 번들 Java 21은 발견했으나 자원 여유 때문에 실제 Gradle은 미실행이다. 기존 캐시를 바꾸지 않는 사본·임시 GRADLE_USER_HOME 절차와 재개 조건은 [Backend 실행 상태](backend-resolution-status.md)를 따른다. 단일 dependency report가 실패/미해석 항목을 포함하면 전체 그래프 성공으로 기록하지 않는다.
