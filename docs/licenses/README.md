# N12 의존성 라이선스 조사 목록

- 조사 기준: `16dad3d68bc8276b52c7be392fdcd48ac912c75b` (2026-11-22 조회한 최신 원격 main).
- 대상 이슈: [#98 [N12] 의존성 라이선스 목록](https://github.com/mungn0603-code/automation-portal/issues/98).
- 상태: **검토용 목록 작성 완료, 최종 배포물 전체 라이선스 확인은 미완료**.
- 기존 [NLP 직접 의존성·모델 문서](../../nlp/docs/licenses.md)를 대체하지 않고 전이 패키지·Web·Backend·이미지 범위를 확장한다. 기존 NLP 문서는 수정하지 않았다.
- 이 문서는 라이선스 근거와 잔여 작업을 정리한 조사 결과다. 법적 적합성 인증이나 모든 구성요소의 재배포 허가를 뜻하지 않는다.

## 범위와 개수

| 영역 | 조사한 목록 | 집계 단위·한계 |
| --- | --- | --- |
| Web | 287개 lock 항목, 고유 이름+버전 286개 | 직접 운영 7개, 직접 개발 14개, 나머지 전이 266항목. 개발 표시 212항목, runtime graph 75항목. optional 50항목은 앞 숫자와 중첩 |
| NLP Python | 58개 이름+버전 | runtime lock 54개 + 별도 CPU torch 1개 + 개발 전용 추가 3개. OS marker 포함 후보 목록이며 단일 플랫폼 설치 개수가 아님 |
| Backend | 직접 선언 15개 / 고유 좌표 12개 | Lombok이 여러 configuration에 반복. BOM으로 버전을 확인했으나 Gradle 실제 해석 결과는 미확인 |
| Backend POM 관계 | 41개 선언 관계 | 직접 POM의 dependency 항목. 중복·optional·미해석 property를 포함하며 전체 전이 그래프 또는 패키지 개수로 세지 않음 |
| 모델 | 2개 | Compose의 고정 revision 기준. 가중치를 내려받지 않음 |
| Docker | 공식 이미지 tag 6개 | 태그 관측 digest·Linux 플랫폼 digest 기록. 이미지 내부 OS 패키지 개수는 미확인 |
| 빌드 도구 | 4개 | Gradle, Spring Boot plugin, dependency-management plugin, JaCoCo. 각 도구의 전이 구성은 미확인 |

패키지별 **이름·버전·용도·라이선스·출처**는 다음 CSV를 참조한다. 다른 생태계·scope·이미지에 같은 소프트웨어가 중복될 수 있어 하나의 전체 고유 개수로 합산하지 않는다.

- [Web 전체 목록](web-packages.csv): lock 설치 위치, 직접/전이, dev/runtime, optional, lock 라이선스, npm 버전 메타데이터와 일치 여부, tarball 주소와 integrity.
- [NLP Python 전체 목록](nlp-packages.csv): 버전, OS marker, 직접/전이·개발 구분, 선언 라이선스와 원문 근거. `runtime-lock`은 직접 requirements에 없는 전이 pin을 뜻한다.
- [Backend 직접 선언](backend-direct.csv), [POM 선언 관계](backend-pom-edges.csv), [빌드 도구](build-tools.csv).
- [모델](nlp-models.csv), [Docker 이미지](docker-images.csv).
- [조회 증적](source-checks.csv), [집계·입력 SHA-256](inventory-summary.json).
- [검토 필요 항목](review-required.md), [배포 고지 체크리스트](release-checklist.md), [조사·재검증 절차](regeneration.md).

## Web: 버전·분포와 배포 범위

`apps/web/package-lock.json` lockfileVersion 3을 기준으로 287개 항목을 열거했다. 버전 범위는 `package.json`, 실제 고정 버전은 lock을 사용했다. 286개 고유 이름+버전의 공식 npm 메타데이터를 조회했으며, lock과 라이선스 불일치 및 라이선스 누락은 0개다.

| lock의 라이선스 선언 | 항목 수 |
| --- | ---: |
| MIT | 227 |
| Apache-2.0 | 15 |
| MPL-2.0 | 24 |
| ISC | 11 |
| CC-BY-4.0 | 1 |
| BSD-2-Clause | 6 |
| BSD-3-Clause | 2 |
| BlueOak-1.0.0 | 1 |

`dev=true`가 없다는 것은 runtime 의존성 그래프라는 뜻이지, 해당 패키지의 모든 코드가 최종 JS에 포함됐다는 뜻이 아니다. 반대로 개발 도구가 제공하는 helper·폰트·데이터 등이 배포 산출물에 포함되는지도 별도 확인해야 한다. 플랫폼 optional 항목을 전부 설치했다고 보지 않는다.

MPL 24항목은 Lightning CSS 두 버전(1.32.0/1.33.0)과 플랫폼 패키지이며 모두 dev 표시다. 개발 도구를 사용해 생성한 CSS만으로 서비스 전체가 MPL이 된다고 판단하지 않는다. 실제 라이브러리 코드 또는 도구 바이너리를 재배포하는지는 배포물 검사로 확인한다.

## NLP: Python과 모델은 별개

`requirements.lock` 54개에는 플랫폼 조건부 항목도 포함된다. Dockerfile은 `torch==2.15.0`을 공식 CPU 인덱스에서 따로 설치하므로 lock에 없어도 목록에 포함했다. 개발 추가 항목은 pytest 9.2.0, httpx 0.28.1, psutil 7.2.2다. `scikit-learn==1.9.1`은 개발 파일에도 직접 적혀 있지만 이미 runtime lock에 있어 중복 집계하지 않았다.

| 선언 또는 버전별 LICENSE 근거 | 항목 수 |
| --- | ---: |
| MIT | 18 |
| BSD-3-Clause | 20 |
| Apache-2.0 | 10 |
| BSD-3-Clause AND 0BSD AND MIT AND Zlib AND CC0-1.0 | 1 |
| Apache-2.0 OR BSD-2-Clause | 1 |
| BSD-2-Clause | 1 |
| Apache-2.0 AND CNRI-Python | 1 |
| BSD-3-Clause (project; wheel bundled notices require review) | 1 |
| ISC | 1 |
| BSD-3-Clause (primary; additional notices require review) | 1 |
| MPL-2.0 AND MIT | 1 |
| PSF-2.0 | 1 |
| Apache-2.0 AND Apache-2.0 WITH LLVM-exception AND BSD-2-Clause AND BSD-3-Clause AND BSL-1.0 AND ISC AND MIT AND Zlib | 1 |

`AND`는 함께 검토할 조건, `OR`는 선택 가능한 조건의 선언이며 단순 문자열을 하나의 허가로 뭉개지 않는다. PyTorch·NumPy·SciPy의 native wheel 구성요소와 SymPy 추가 고지는 별도 점검 대상이다. 전체 wheel 파일의 고지 검사는 수행하지 않았다.

두 실행 모델의 고정 revision 메타데이터는 모두 `apache-2.0`이며 요청 revision과 응답 SHA가 일치한다. 고정 revision에 별도 LICENSE 파일은 없고 모델 카드·API 선언을 확인했다. 이 사실을 미허가로 단정하지는 않지만 모델을 재배포할 때 동봉할 라이선스·저작권·고지를 준비해야 한다. 기반 모델과 학습 데이터 조건은 [추가 검토 문서](review-required.md)를 따른다.

## Backend: 확인 범위와 명확한 공백

[build.gradle](../../apps/api/build.gradle)의 직접 선언 15개와 [settings.gradle](../../apps/api/settings.gradle), Gradle Wrapper 9.9.1을 확인했다. Spring Boot 4.1.2 BOM 및 JUnit BOM과 각 버전별 공식 POM을 조회했다. 직접 선언의 POM 라이선스는 Apache 계열 9행, MIT 4행(Lombok 반복), BSD-2-Clause 1행(PostgreSQL JDBC), EPL-2.0 1행(JUnit launcher)이다. 실제 고유 제품 수와 다르다.

예: Lombok 1.18.48, PostgreSQL JDBC 42.7.14, Flyway PostgreSQL 12.4.0, JUnit launcher 6.0.3은 BOM 메타데이터 기준 버전이다. **현재 빌드에서 선택된 버전으로 최종 확정한 것은 아니다.** 프로젝트에는 의존성 lockfile이 없고 기본 PATH에는 JDK가 없었으나 후속 점검에서 기존 IDE 번들 Java 21을 확인했다. 관측 가용 RAM 1,072MiB로 실제 Gradle 실행은 보류했다. [실행 환경과 재개 조건](backend-resolution-status.md)을 참고한다. JDK/Gradle 설치나 Docker 실행은 하지 않았다.

전체 `runtimeClasspath`, `compileClasspath`, `testRuntimeClasspath`, annotation processor 및 plugin 전이 그래프는 **미확인**이다. POM의 41개 선언 관계를 Gradle 최종 그래프라고 부르지 않는다. 부모/플랫폼/BOM, 제외 규칙, 충돌 해결, Jackson BOM 2.21.8/3.1.8 재정의도 실제 해석에 반영해 검증해야 한다. 이 공백은 #98 최종 완료 전 해결해야 한다.

## Docker: 소프트웨어 라이선스와 이미지 전체의 차이

PostgreSQL 17, Temurin 21 JDK/JRE, Node 22-bookworm-slim, Nginx stable-alpine, Python 3.12-slim의 registry 메타데이터를 조사했다. CSV의 digest는 조사 시점 관측값이며 소스에서 digest로 고정한 값이 아니다. 이미지는 다운로드하지 않았다.

- PostgreSQL 서버: PostgreSQL License. JDBC 드라이버는 별도 BSD-2-Clause 항목이다.
- Temurin OpenJDK: GPLv2 + Classpath exception. 예외가 있다는 사실로 배포 JRE 자체의 고지·소스 관련 의무가 사라지지 않는다.
- Node: MIT와 동봉 third-party 고지. Python: PSF·역사적 고지. Nginx: BSD-2-Clause.
- 각 이미지의 Debian/Alpine 등 OS 패키지·native 라이브러리는 별도 라이선스다. 이미지 이름 하나에 위 라이선스 하나만 적용된다고 보지 않는다.
- `API_IMAGE`, `WEB_IMAGE`의 로컬 기본 태그와 `NLP_IMAGE`, `N07_PROXY_IMAGE`의 외부 선택값은 실제 배포 digest가 아니다. 최종 이미지 digest·아키텍처별 SBOM/고지를 확보해야 한다.

## 검증과 완료 상태

소스 파일과 버전 목록, 메타데이터 라이선스, 고정 모델 revision, 입력 SHA-256을 비교했다. 링크 조회 기록에는 HTTP 상태와 응답 SHA-256이 있다. 빌드 도구 LICENSE 경로 탐색 중 발생한 404 2건은 접근 가능한 공식 POM으로 대체했으며, 실패 시도도 지우지 않고 기록했다.

문서·CSV는 검토 가능한 초안이다. 최종 배포물 고지 수집, Backend 전이 그래프, native/OS 패키지, 모델 학습 데이터 관련 검토가 남아 있어 **#98 전체 완료 또는 배포 법적 검토 완료로 표시하지 않는다**. 기능 코드·버전·기존 NLP 문서는 변경하지 않았다.

## 후속 보완: 고지 요구사항·식별자·실행 환경

기존 13개 파일을 유지하면서 [Backend 실행 상태](backend-resolution-status.md), [LICENSE/NOTICE 요구사항](notice-requirements.md), [항목별 요구사항 366행](notice-requirements.csv)을 추가했다. CSV의 SPDX 식별자는 공식 목록으로 재검증했고 실제 아티팩트 NOTICE·저작권 수집은 미확인으로 유지한다. 현재 전체 그래프와 기존 POM의 차이를 확정할 증거는 없다.
