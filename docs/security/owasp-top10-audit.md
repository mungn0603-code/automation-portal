# #95 [N09] OWASP Top 10:2021 보안 점검 보고서

## 1. 점검 개요 및 범위

- 점검일: 2026-11-20 (Asia/Seoul).
- 최초 점검 기준: main `991949e8d107658caeb3ad050ee218b73a581c02` (기존 결과 보존).
- PR125 추가 점검 기준: 최신 원격 main/병합 Commit `db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370`.
  2026-11-20 PR125 병합을 확인하고 변경 코드·테스트를 Git 객체에서 직접 대조했다.
  문서 브랜치에는 main을 merge/rebase하지 않았으며 코드·DB·배포 설정은 변경하지 않았다.
- 문서 작업 브랜치: `docs/infra-owasp-security-audit`. 기존 개발/PR 브랜치는 변경하지 않는다.
- 범위: Spring 인증·권한·세션·문서/NLP 클라이언트·오류 처리, Web/Edge 프록시,
  PostgreSQL/NLP Compose·환경변수·이미지, 소스/캐시 무결성 및 GitHub Actions.
- 제외: 실제 서비스/NLP 모델 기동, 운영 DB·Docker 자원 접근, 실환경 침투·부하 시험,
  실제 인증정보/사용자 데이터 열람, 전체 Git 이력 비밀정보 검사, 외부 취약점 DB 대조.
- 대상 이슈: [#95](https://github.com/mungn0603-code/automation-portal/issues/95).
  원문 요구는 “OWASP Top 10 기준 점검 결과”이며 이 문서는 그 정적 결과다.

**결론 요약:** 기존 통제는 다수 존재하지만 운영 보안 검증 완료나 무취약성을 선언하지 않는다.
이번 점검에서 악용 재현으로 확정한 신규 취약점은 없다. 확인된 설정/검증 공백과 조건부
위험을 기록한다. 구현·검사 존재, 과거 CI 성공, 실제 운영 안전성은 각각 다른 증거다.

## 2. 점검 기준 및 방법

기준 분류는 [OWASP 공식 Top 10:2021](https://owasp.org/Top10/2021/)의 A01~A10이다.
OWASP 분류는 점검 매핑에 사용하며 인증/공인 적합성 판정으로 사용하지 않는다.

1. GitHub 원격 main SHA, PR #118·#124·#125 상태와 CI 메타데이터를 읽기 전용 확인.
2. 고정 main 소스와 테스트 정의를 대조하고 아래 E/T 근거에 실제 파일·줄 번호 연결.
3. 선택한 SQL·파일·외부 HTTP 경로를 표본 분석한다. 전체 코드의 부재/안전을 증명하지 않는다.
4. 세 workflow에서 전용 비밀정보·취약점 스캔 단계 유무를 확인한다.
5. 문서의 경로/위치·로컬 링크·공백·변경 범위와 제한된 비밀정보 패턴을 검사한다.

상태 정의: **정적 통제 확인**은 코드가 존재함, **확인된 공백**은 저장소에서 설정/절차가
부족함, **조건부 위험**은 특정 배포/입력/권한 조건에서 영향 가능, **미검증**은 실행 증거가 없음.
위험도는 운영 전 조치 우선순위이며 CVSS 점수가 아니다. 높음은 운영 노출 전 해소 또는
책임자 인수가 필요하며, 중간은 운영 전 검증/보완, 낮음은 운영 절차로 추적한다.

이번에는 애플리케이션·단위 테스트·CI를 새로 실행하지 않았다. 아래 T 표시는 테스트
정의가 존재한다는 뜻이며 이번 통과를 뜻하지 않는다. 과거 CI 증거는 7절의 SHA에만 한정한다.

## 3. OWASP A01~A10 결과 표

| 분류·점검 항목 | 현재 통제·코드 근거 | 기존 테스트·증거 | 확인된 위험/추가 검증 | 위험도·권고·담당 |
|---|---|---|---|---|
| A01 Broken Access Control — 인증·사업/자료/파일 권한 | [E01](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/global/config/WebMvcConfig.java#L50), [E02](../../apps/api/src/main/java/com/team1/portal/domain/auth/interceptor/AuthenticationInterceptor.java#L30), [E07](../../apps/api/src/main/java/com/team1/portal/domain/nlp/service/QuestionService.java#L32), [E15](../../apps/api/src/main/java/com/team1/portal/domain/nlp/repository/NlpKnowledgeRepository.java#L69), [E33](../../infra/postgres/nlp-permissions.sql#L168); 업무 API interceptor, 승인/역할·활성 사업·서버 계산 허용 자료, 응답 근거 재검증, D-03 권한 SQL. | [T03](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/test/java/com/team1/portal/global/config/CorsConfigTest.java#L57), [T04](../../apps/api/src/test/java/com/team1/portal/domain/nlp/service/QuestionServiceTest.java#L132), [T07](../../apps/api/src/test/java/com/team1/portal/domain/document/storage/DocumentFileStorageTest.java#L150), [T13](../../tests/infra/test_d03_permissions.py#L12); P13/P118(7절). | [I01](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/global/config/WebMvcConfig.java#L50), [I04](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/interceptor/IntegrationAuthenticationInterceptor.java#L21), [I05](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/service/CourseSummaryService.java#L45), [I06](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/repository/CourseSummaryRepository.java#L61) 및 [U03](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/test/java/com/team1/portal/acceptance/common/access/CommonTaskAccessTest.java#L40), [U04](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/test/java/com/team1/portal/acceptance/common/access/CommonTaskAccessTest.java#L107): 요약 두 경로만 Bearer로 인증하고 일반 API는 세션 보호 유지, 사업 범위 차단 확인. 모든 endpoint 전수·실환경 권한 시험은 미수행. 실제 역할 조합·수평/수직 권한 우회, 파일 Range, 직접 API 경로는 미검증. | 중간·R03/R06. 전수 권한 매트릭스와 실제 세션 시험. 백엔드/인프라. |
| A02 Cryptographic Failures — 전송·쿠키·비밀값 | [E03](../../apps/api/src/main/java/com/team1/portal/domain/auth/service/TestLoginAuthenticator.java#L21), [E06](../../apps/api/src/main/resources/application.yaml#L28), [E09](../../apps/api/src/main/java/com/team1/portal/global/config/NlpClientConfig.java#L55), [E10](../../nlp/app/main.py#L153), [E22](../../infra/proxy/edge-compose.yaml#L9), [E23](../../infra/proxy/render_n07.py#L70); Edge TLS1.2/1.3, Secure/HttpOnly/SameSite, 토큰 비교·HTTP 헤더 전달. | [T01](../../apps/api/src/test/java/com/team1/portal/domain/auth/controller/AuthControllerTest.java#L49), [T02](../../apps/api/src/test/java/com/team1/portal/domain/auth/service/TestLoginAuthenticatorTest.java#L39), [T09](../../tests/infra/test_n07_proxy.py#L167); P118. | 내부 Spring↔NLP는 HTTP이며 토큰은 환경변수/헤더 평문 형태로 취급된다. [I02](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/service/ApiClientService.java#L42), [I03](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/repository/ApiClientRepository.java#L18), [I07](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/controller/ApiClientController.java#L28), [I08](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/dto/IssuedApiClientResponse.java#L21), [I11](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/resources/db/migration/V32__add_integration_api_clients.sql#L1): 외부 연동 토큰은 난수 32바이트·SHA-256 해시만 DB 저장, 발급 응답 1회/no-store·toString 비노출. 이는 암호화 저장이 아니며 TLS·외부 클라이언트 보관·회전/자동 만료는 별도 검증. | 조건부 높음/중간·R02/R06. 신뢰 네트워크·운영 비밀 관리·TLS 정책 검증. 운영/인프라/백엔드/NLP. |
| A03 Injection — SQL·경로·업로드·설정 입력 | [E13](../../apps/api/src/main/java/com/team1/portal/domain/document/storage/DocumentFileStorage.java#L51), [E14](../../apps/api/src/main/java/com/team1/portal/domain/document/service/DocumentService.java#L273), [E15](../../apps/api/src/main/java/com/team1/portal/domain/nlp/repository/NlpKnowledgeRepository.java#L69), [E23](../../infra/proxy/render_n07.py#L70), [E25](../../infra/scripts/check_document_storage.py#L71); 표본 named parameter SQL, 생성 PDF 키/헤더/크기, 링크 scheme 검사, 프록시 입력 검증. | [T07](../../apps/api/src/test/java/com/team1/portal/domain/document/storage/DocumentFileStorageTest.java#L150), [T09](../../tests/infra/test_n07_proxy.py#L167), [T10](../../tests/infra/test_document_storage.py#L195); P118. | 표본 통제 확인. 전체 동적 SQL·XSS·PDF parser 악성 입력 검사는 미수행. PDF 헤더 검사 자체는 악성코드/완전한 PDF 안전성 검사가 아니다. | 중간·부정 입력·동적 SQL·XSS·parser 범위 확장. 백엔드/프론트/NLP/인프라. |
| A04 Insecure Design — 권한 실패·자원/재시도·데이터 설계 | [E07](../../apps/api/src/main/java/com/team1/portal/domain/nlp/service/QuestionService.java#L32), [E08](../../apps/api/src/main/java/com/team1/portal/domain/nlp/client/NlpAskClient.java#L32), [E17](../../infra/compose/application.yaml#L7), [E18](../../infra/compose/nlp.yaml#L12), [E25](../../infra/scripts/check_document_storage.py#L71); 허용 목록 fail-closed, 질문 자동 재전송 없음, timeout·서비스별 메모리/CPU 제한, 저장소 보호. | [T04](../../apps/api/src/test/java/com/team1/portal/domain/nlp/service/QuestionServiceTest.java#L132), [T05](../../apps/api/src/test/java/com/team1/portal/domain/nlp/client/NlpAskClientTest.java#L166), [T10](../../tests/infra/test_document_storage.py#L195); 실제 모델·부하 증거는 없음. | 명시적 전체 위협 모델·동시성/호출량 예산은 미확인. 자원 제한이 전체 호스트 고갈을 막는 보장은 아니다. 질문 처리 후 DB 기록 실패의 동작 확인 필요. | 중간·R11. 모델 피크/동시성·실패 설계 시험, 업무별 위협 모델 합의. 공동. |
| A05 Security Misconfiguration — 포트·사용자·volume·HTTPS | [E16](../../compose.yaml#L10), [E17](../../infra/compose/application.yaml#L7), [E18](../../infra/compose/nlp.yaml#L12), [E19](../../nlp/Dockerfile#L1), [E20](../../apps/api/Dockerfile#L16), [E21](../../apps/web/Dockerfile#L18), [E22](../../infra/proxy/edge-compose.yaml#L9), [E38](../../infra/compose/application.env.example#L16), [E39](../../infra/compose/ci.yaml#L5); loopback 포트, NLP host port 없음, API/Web/Edge 비root, Edge RO/cap 제거, /kb RO. | [T09](../../tests/infra/test_n07_proxy.py#L167), [T10](../../tests/infra/test_document_storage.py#L195); P118/P124. | AUTH_MODE=test 예제, NLP USER 미선언·/models RW, 전달 헤더 전략 미명시. [I01](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/global/config/WebMvcConfig.java#L50), [I04](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/interceptor/IntegrationAuthenticationInterceptor.java#L21): 기존 API 포트에서 요약 두 경로만 세션 예외 후 별도 토큰 인증, 관리자 발급·폐기는 세션/Origin 통제 유지. PR125는 Compose/포트/비밀 env를 추가하지 않음. runtime 방화벽·UID·TLS는 미검증. | 조건부 높음/중간·R01/R03/R04/R06. 운영 설정 게이트·PR124 재검증. 운영/인프라/백엔드/NLP. |
| A06 Vulnerable and Outdated Components — 의존성·이미지 | [E19](../../nlp/Dockerfile#L1), [E20](../../apps/api/Dockerfile#L16), [E21](../../apps/web/Dockerfile#L18), [E29](../../.github/workflows/postgresql-ci.yaml#L9), [E30](../../.github/workflows/nlp-ci.yaml#L18), [E34](../../apps/api/build.gradle#L28), [E35](../../apps/web/package-lock.json#L4), [E36](../../nlp/requirements.lock#L5); lock/npm ci·고정 torch, Jackson 버전 재정의, JUnit/pytest. | P44/P118/P124/P125; [T14](../../nlp/tests/test_api.py#L57). 빌드 성공은 CVE 검증이 아니다. | 전용 CVE/이미지 스캔 CI는 확인되지 않음. lock은 무취약성 보장이 아니며 기존 보안 패치 주석만으로 현재 안전하다고 판단하지 않는다. | 중간·R05/R08. 해석된 의존성/이미지 목록과 스캔·예외 수명 관리. 각 앱/인프라. |
| A07 Identification and Authentication Failures — 로그인·세션·토큰 | [E02](../../apps/api/src/main/java/com/team1/portal/domain/auth/interceptor/AuthenticationInterceptor.java#L30), [E03](../../apps/api/src/main/java/com/team1/portal/domain/auth/service/TestLoginAuthenticator.java#L21), [E04](../../apps/api/src/main/java/com/team1/portal/domain/auth/session/AuthSession.java#L23), [E05](../../apps/api/src/main/java/com/team1/portal/domain/auth/controller/AuthController.java#L70), [E10](../../nlp/app/main.py#L153); test 모드 명시·빈 비밀번호 거부, 비교 함수, 세션 교체·4h/12h·logout, NLP 토큰 검사. | [T01](../../apps/api/src/test/java/com/team1/portal/domain/auth/controller/AuthControllerTest.java#L49), [T02](../../apps/api/src/test/java/com/team1/portal/domain/auth/service/TestLoginAuthenticatorTest.java#L39), [T03](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/test/java/com/team1/portal/global/config/CorsConfigTest.java#L57), [T14](../../nlp/tests/test_api.py#L57); 실제 브라우저 시험과 구분. | 공통 시험 비밀번호는 개인별 운영 인증 대체가 아니다. 점검한 auth/proxy 경로에 명시적 로그인 rate-limit/잠금은 확인되지 않음. [I02](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/service/ApiClientService.java#L42), [I04](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/interceptor/IntegrationAuthenticationInterceptor.java#L21), [I07](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/controller/ApiClientController.java#L28) 및 [U01](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/test/java/com/team1/portal/domain/integration/service/ApiClientServiceTest.java#L42), [U03](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/test/java/com/team1/portal/acceptance/common/access/CommonTaskAccessTest.java#L40), [U04](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/test/java/com/team1/portal/acceptance/common/access/CommonTaskAccessTest.java#L107): 관리자 발급·폐기, 단일 Bearer 헤더·형식/해시/폐기/scope 검증, 세션/Bearer 혼용 차단 확인. 연동 토큰 자동 만료 로직은 없고 운영 회전·유출 대응은 미검증. | 조건부 높음·R01/R02. 운영 인증·시도 제한 정책 합의, 세션 실제 검증. 백엔드/운영/인프라. |
| A08 Software and Data Integrity Failures — 소스·캐시·CI 공급망 | [E24](../../infra/scripts/application_compose.py#L50), [E26](../../infra/scripts/nlp_source_integrity.py#L122), [E27](../../infra/scripts/nlp_cache_init.py#L106), [E29](../../.github/workflows/postgresql-ci.yaml#L9), [E30](../../.github/workflows/nlp-ci.yaml#L18), [E31](../../.github/workflows/nlp-integrity-ci.yaml#L10); 파일 목록·개별/bundle SHA, schema·개행 검사, serve 전 캐시 확인; contents:read/persist-credentials:false. | [T10](../../tests/infra/test_document_storage.py#L195), [T11](../../tests/infra/test_nlp_source_integrity.py#L36), [T12](../../tests/infra/test_nlp_cache_init.py#L19); P118/P124/P125 source check 성공. | [I11](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/resources/db/migration/V32__add_integration_api_clients.sql#L1), [I12](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/resources/db/migration/V33__add_integration_call_logs.sql#L1): V32/V33에서 해시·scope·FK·로그 필드 제약 확인, PR125 리뷰 승인·병합과 PR 기준 CI 성공 확인. 병합 후 CI는 아래 P125-main과 구분. 소스와 manifest 동시 변경의 정당성은 해시가 판단하지 않는다. PR 승인/보호 설정 확인 불가. 이미지 출처·OS층·빌드 도구는 소스 SCOPE 밖, 태그 mutable·공용 runner 격리 미검증. | 조건부 높음/중간·R05/R10. 리뷰 책임·배포 digest·job 격리 증거 확보. NLP/인프라/관리자. |
| A09 Security Logging and Monitoring Failures — 마스킹·감사·탐지 | [E08](../../apps/api/src/main/java/com/team1/portal/domain/nlp/client/NlpAskClient.java#L32), [E10](../../nlp/app/main.py#L153), [E11](../../nlp/app/engine.py#L48), [E12](../../apps/api/src/main/java/com/team1/portal/domain/nlp/service/QuestionLogService.java#L101), [E28](../../apps/api/src/main/java/com/team1/portal/global/exception/GlobalExceptionHandler.java#L116); 외부 오류 본문 비노출, 고정 오류, masked_query 저장, NLP 상태/시간 로그. | [T05](../../apps/api/src/test/java/com/team1/portal/domain/nlp/client/NlpAskClientTest.java#L166), [T08](../../apps/api/src/test/java/com/team1/portal/global/exception/GlobalExceptionHandlerTest.java#L28), [T14](../../nlp/tests/test_api.py#L57); 운영 탐지/알림 성공 증거 없음. | 정규식 마스킹은 모든 개인정보를 보장하지 않는다. 일반 예외 handler는 내부 내용을 응답하지 않지만 이 코드에는 상세 예외 기록/상관 ID가 없다. [I09](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/interceptor/IntegrationCallLogInterceptor.java#L37), [I10](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/repository/IntegrationCallLogRepository.java#L15), [I12](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/resources/db/migration/V33__add_integration_call_logs.sql#L1) 및 [U02](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/test/java/com/team1/portal/domain/integration/interceptor/IntegrationCallLogInterceptorTest.java#L31), [U03](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/test/java/com/team1/portal/acceptance/common/access/CommonTaskAccessTest.java#L40): 요약 GET/HEAD의 시각·식별 ID·경로 종류·상태만 기록, 토큰/헤더/외부키/쿼리/본문 미저장, 저장 실패는 조회 응답 유지. 중앙 경보·보존/접근 정책은 여전히 미확인. | 중간·R07/R09. 합성 PII·예외 경로, 탐지·추적·접근/보존 정책 검증. 백엔드/NLP/운영. |
| A10 Server Side Request Forgery (SSRF) — 외부 HTTP 목적지 | [E09](../../apps/api/src/main/java/com/team1/portal/global/config/NlpClientConfig.java#L55), [E14](../../apps/api/src/main/java/com/team1/portal/domain/document/service/DocumentService.java#L273); NLP 주소는 배포 설정, HTTP(S)/userinfo/query/fragment 검사·redirect NEVER. 문서 링크는 검증 후 등록. | [T06](../../apps/api/src/test/java/com/team1/portal/global/config/NlpClientConfigTest.java#L79); 동적 SSRF 시험 없음. | 확인한 문서 링크 등록 경로에서 서버 측 URL fetch는 발견하지 못했다. 전체 SSRF 부재 증명은 아님. NLP URL에는 목적지 allow-list가 없어 배포 설정 변조 시 내부 접근/토큰 전송 위험. | 중간(설정 신뢰가 전제)·배포 권한·고정 목적지·egress 확인. 백엔드/인프라. 사용자 URL을 향후 fetch하면 재점검. |

## 4. 확인된 위험 및 심각도

아래는 확인된 **설정 사실/검증 공백**과 악용 조건을 구분한 목록이다. 현재 운영에 해당
설정이 실제 적용됐는지는 조사하지 않았다. 재현 없는 항목을 확정 취약점으로 표시하지 않는다.

| ID | 근거·사실 | 분류/심각도와 발생 조건 | 조치 권고·책임 |
|---|---|---|---|
| R01 | E03/E38: 시험 env 예제는 AUTH_MODE=test; 기본 application 설정은 disabled. 시험 인증은 공통 비밀번호 사용. | 조건부 **높음**: 공개 운영에서 test 인증을 개인별 인증으로 사용하거나 시험 비밀번호를 재사용하는 경우. | 공개 전 운영 인증 결정·시험 endpoint 차단/비활성 및 기존 세션 처리. 백엔드/운영. 기본 disabled를 바꾸는 구현은 하지 않음. |
| R02 | E09/E10/E18: NLP_SERVICE_TOKEN을 양쪽 env와 X-Service-Token으로 공유. NLP는 누락/불일치 거부, API는 빈 토큰이면 헤더 생략. | 조건부 높음/중간: env·Docker 관리자 접근·신뢰하지 않는 내부 네트워크·토큰 유출. 정적 공유 토큰이며 회전/만료 절차는 미확인. | 새 배포별 난수 토큰·최소 env 접근·동시 회전/복구 절차, 내부 HTTP 위협 모델 확인. PR125의 연동 API 토큰은 별개이며 이를 대체하지 않음. 공동. |
| R03 | E16/E17/E18/E22/E39: DB 기본 127.0.0.1:5432, API/Web loopback, NLP expose만, 시험 ci overlay는 DB ports 제거. Edge 공개 여부는 별도 bind 변수. | 정적 통제 확인/조건부 중간: 다른 override·직접 API·호스트 재노출·불신 Docker peer. loopback은 호스트 관리자까지 격리하지 않음. | 실제 배포 config·방화벽·연결 네트워크·직접 경로 확인. TLS edge를 우회할 수 없도록 배포 정책. 인프라/운영. |
| R04 | E18/E19: NLP USER 미선언(기본 root); main /models에는 read_only 없음. /kb는 RO, /data는 RW. E20/E21: API/Web는 비root. | 확인된 설정/중간: NLP 프로세스 침해·잘못된 쓰기가 cache bind에 영향 가능. 악용은 재현하지 않음. | **PR124 재사용**하여 runtime RO 선택·실제 로딩 확인. 비root 변경은 NLP 담당 별도 UID/권한 시험 후 결정. Docker/캐시 권한을 지금 변경하지 않음. |
| R05 | Docker FROM과 Actions uses는 태그, manifest SCOPE는 app/**/*.py+requirements.lock만. | 확인된 재현성 공백/중간: 태그가 이동하거나 빌드 입력·상위 이미지가 바뀔 때 공급망 변동. | 검토된 이미지 digest/Actions SHA 정책·업데이트 책임 확정. Dockerfile 고정은 NLP 담당 별도 범위. 소스 hash 검사를 출처 증명으로 표현하지 않음. |
| R06 | E06/E23/E37: server.forward-headers-strategy 미명시; Edge/Web은 신뢰 peer·Proto/Host/Port/Prefix·쿠키/Location 보정. | 미검증/중간: 실제 Spring 외부 스킴 인식·직접 접근·중복 prefix·로그아웃 쿠키 차이. 즉시 오동작이 확정된 것은 아님. | #93 후속 실제 HTTPS Spring/브라우저 시험, 정확한 Origin와 Secure=true, 방화벽·인증서 갱신·신뢰 proxy 확인. 백엔드/인프라/운영. |
| R07 | E08/E10/E11/E12: 요청 원문을 NLP로 보내고 지원 패턴을 가린 masked_query를 DB에 저장; 프로세스에는 일시적으로 원문 존재. | 조건부 높음/중간: 감지 밖 개인정보·문서 내용·debug/접근 로그·덤프·아티팩트. 현재 유출 증거는 없음. | 합성 데이터로 누락 패턴·성공/실패/후속 질문 검사. 원문 로그/실제 개인정보 반입 금지, 기록·백업 접근/보존·삭제 정책 확인. NLP/백엔드/운영. |
| R08 | E29~E31: 현재 workflow에 전용 secrets/CVE/image scanner 단계 없음. 코드/회귀/무결성 CI는 존재. | 확인된 검증 공백/중간. 기존 gitignore나 lock·CI SUCCESS로 비밀값/CVE 없음 판단 불가. | 제한된 패턴 검사와 별개로 전체 이력/아티팩트 범위·취약점 검사·예외 승인/기한·도구 도입 합의. 실행/설치는 별도 승인. 공동. |
| R09 | E28: 고정 500 응답, handler 자체 상세 예외/상관 ID 기록 없음. Web access_log off. 운영 중앙 로그·보안 경보 설정은 미확인. | 확인된 코드/관측 미검증·중간: 공격·비정상 요청·반복 실패 조사 지연 가능. 로깅이 시스템 전체에 없다고 단정하지 않음. | 원문/토큰 없이 요청 추적·보안 이벤트·보관/경보/접근 통제 설계. 합성 실패로 알림 검증. 백엔드/운영/인프라. |
| R10 | E29~E31: self-hosted,linux,automation에서 PR 코드를 실행. NLP 담당자는 CI 전용 Ubuntu VM·운영/개발 DB/Mac 비밀 분리·7팀 공유·job 자원 정리를 안내함. | 담당자 설명과 별개로 팀 간 완전 격리·host/Docker 권한·잔여 workspace/cache·untrusted PR 통제는 미검증. 조건부 높음. | 관리자에게 job/팀 간 파일·소켓·자원 격리와 정리 소유권 증거 확인. 별도 Secrets는 추가하지 않음. runner 조건을 임의 변경하지 않음. 관리자/인프라. |
| R11 | E08/E17/E18: timeout/메모리·CPU 제한 있음. 점검한 auth/proxy 경로에 명시적 로그인 시도 제한은 확인되지 않음. | 조건부 중간: 로그인 반복·대형 PDF/동시 NLP 추론으로 서비스 저하. 실제 피크·운영 8GB M1+CI 동시 부하는 미검증. | #87 자원·동시성/장애 회복 시험, 로그인/업무 호출량 정책 협의. 기존 서비스를 중지하거나 자원 설정을 임의 변경하지 않음. 공동. |

`AUTH_MODE=test`의 운영 사용, 비밀값 노출, 실제 외부 직접 접근, OOM 등의 조건이 확인되면
공개/후속 시험보다 해당 위험 해소를 우선한다. 현재 그 운영 상태를 확인한 것은 아니다.

## 5. 운영 환경 적용 전 확인사항

- [ ] 운영 인증 방식과 시험 로그인 비활성화, 사용자 승인·역할별 접근 매트릭스 확인.
- [ ] 호스트/컨테이너 공개 포트와 Edge 우회 경로, Docker socket·네트워크 관리자 범위 확인.
- [ ] TLS 인증서/개인키 저장·접근 권한·만료/갱신, 실제 HTTPS Origin/Secure/쿠키 Path 확인.
- [ ] 서비스별 비밀값을 Git 밖에서 최소 권한 관리. 값·쿠키·전체 config/inspect env·shell xtrace 출력 금지.
- [ ] NLP 토큰을 Spring/NLP에서 동일하게 배포하고 회전 시 중단/오류·복구를 검증.
- [ ] PDF UID 10001 및 모델·데이터·초기 지식 bind의 존재/접근/중첩 검증; 운영 경로에 임의 chmod/chown 금지.
- [ ] PR124 반영 후 /models RO 실제 실행, /data RW·/kb RO·캐시 무결성 유지 확인.
- [ ] 이미지·의존성·Actions 식별자/취약점 점검·승인 절차와 책임자 확정.
- [ ] 중앙 로그/보안 이벤트/알림/보존·삭제·백업 접근 정책과 합성 테스트 확인.
- [ ] PR 코드를 실행하는 공유 CI runner 격리·쓰기 토큰/Secrets·Docker 권한·정리 정책 확인.
- [ ] 운영 M1/ARM64 및 전체 서비스+CI 부하·세션/복구·데이터 보존 시험 결과 확보.

## 6. 미검증 항목 및 후속 작업

| 작업 | 최소 검증·증적 | 담당·의존성 | 완료 조건 |
|---|---|---|---|
| 권한/로그인 | ACTIVE/PENDING/비활성/역할·사업·문서 조합, Origin·쿠키 발급/로그아웃·만료 | 백엔드; #93 실제 HTTPS | 기대 HTTP·권한 결과와 마스킹된 기록, 우회 없음 |
| 실제 NLP/비밀 관리 | 잘못된 토큰·오프라인 RO cache·질문/색인·실패·회전 | NLP/인프라/백엔드; #87/#124 | 실제 모델 기반 결과·peak·무결성·권한·민감정보 미노출 |
| 공급망/취약점 | 실제 해석 dependency/OS image와 전체 이력/아티팩트 범위 선정 | 각 앱/인프라; #98 목록과 재사용 | 스캔·검토 결과, 예외 책임자/기한, 재검증 절차 |
| 관측/runner/운영 | 로그 접근·중앙 경보, job 격리, TLS/직접포트·복구·백업 | 운영/관리자/인프라 | 설정·합성 실패·격리 증거, 운영 인수 |
| SSRF/주입 표본 확장 | HTTP 목적지·redirect/DNS·동적 SQL·URL/파일 입력·XSS·PDF 경계 | 백엔드/프론트/NLP | 실패 입력/권한 케이스 포함 시험. 사용자 URL fetch 추가 시 재점검 |

재현되지 않은 위험을 해소했다고 표시하지 않으며, 실제 운영 인증정보·개인정보·기존 DB를
시험에 사용하지 않는다. 이번 문서는 테스트나 스캔 도구를 설치/실행하는 권한을 부여하지 않는다.

### 기존 PR과 범위 분리 (조회 시점)

| PR | 상태·Commit | 변경 범위 | 본 보고서와 관계 |
|---|---|---|---|
| [#124](https://github.com/mungn0603-code/automation-portal/pull/124) | OPEN, `e4ecbcb755678096d4ba18a16b4a1edaf025c03a` | 모델 cache RO env·Compose 회귀·실행 가이드, 5개 파일 | 아직 main 통제가 아님. R04 후속 해법 재사용, 코드 복사/재구현 안 함. |
| [#125](https://github.com/mungn0603-code/automation-portal/pull/125) | MERGED, 2026-11-20 10:58:42 KST, 병합 `db4c60b8`; PR head `df18dcb9` | 연동 API·관리 토큰·호출 기록·V32/V33·인증 경로, 27개 파일 | 해당 코드·테스트 정적 재점검 완료. 실제 HTTPS·운영 회전/접근·로그 보존은 잔여. NLP_SERVICE_TOKEN과 별개. |

산출물은 기존 보고서 한 개의 수정이며 두 PR의 코드와 겹치지 않는다. PR125의
“병합 후 점검”은 이번 정적 대조로 갱신했다. 실행 검증은 완료로 바꾸지 않는다.
기존 OPEN 기록은 최초 보고서 Commit `9823620f8104107cee6d8e1007f5ae1571b64b93`에 보존된다.

### PR125 병합 후 재평가: 확인된 통제와 남은 조건

기준은 병합된 main `db4c60b8`이며 아래 I/U 근거는 해당 SHA의 실제 코드·테스트다.
외부 연동 Bearer 토큰과 내부 Spring→NLP의 `X-Service-Token`은 다른 자격증명이다.
PR125가 NLP 토큰 저장/회전 정책을 바꾸거나 운영 HTTPS를 구성한 것으로 해석하지 않는다.

| 영역 | 코드로 확인한 통제 | 미검증/잔여 위험 |
|---|---|---|
| 발급·인가 | 관리자 세션과 Origin 검사 경로, SecureRandom 32바이트·Base64url, 지정 scope/사업 ID 검증 | 실제 운영 관리자 계정/단말·클라이언트의 토큰 보관·유출 대응 미검증 |
| 저장·응답 | 원문은 발급 응답에서 1회만 제공, no-store, 응답 DTO toString에서 숨김. DB는 SHA-256 hash+발급/폐기 메타·허용 사업 저장 | 단방향 해시는 전송 암호화가 아님. TLS·백업 접근/보호·클라이언트 로그까지 보장하지 않음 |
| 전달·인증 경계 | 요약 두 경로에서 단일 Authorization Bearer 형식/해시·폐기·scope 검증; 사용자 세션만으로 요약 불가, 토큰만으로 일반 업무 변경 불가 | 중복/변형 헤더·proxy 경로·브라우저/외부 실제 클라이언트 E2E는 미검증. CORS가 임의 외부 브라우저에 Authorization을 허용한다고 주장하지 않음 |
| 범위·폐기 | 목록의 허용 사업 외 403, 단건은 존재와 구분하지 않는 404, 폐기 후 인증 401. 반복 폐기는 최초 이력 보존 | 자동 만료/주기 회전 로직은 이 코드·V32에 없음. 발급→교체→폐기 운영 주기·침해 대응 합의 필요 |
| 호출 기록 | 요약 GET/HEAD만 시각·식별 ID·종류·상태 기록; 인증 실패도 기록 가능. 헤더/원문 토큰/외부키/쿼리/본문은 컬럼에 없음 | log 저장 실패는 고정 경고 후 응답 유지하므로 감사 누락 가능. 보존·증가량·접근/경보 정책은 별도 |
| 입력·DB | V32/V33의 hash UNIQUE/형식, scope·FK·폐기 일관성·상태 CHECK와 바인딩 SQL | 실제 DB 권한·운영 마이그레이션·복원·부하를 이번에 실행한 것은 아님 |

| 근거 | 고정 main 파일·위치 | 확인 내용 |
|---|---|---|
| I01 | [apps/api/src/main/java/com/team1/portal/global/config/WebMvcConfig.java:50](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/global/config/WebMvcConfig.java#L50) | 요약 두 경로에만 전용 인증·로그 interceptor 적용 |
| I02 | [apps/api/src/main/java/com/team1/portal/domain/integration/service/ApiClientService.java:42](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/service/ApiClientService.java#L42) | 관리자 발급·32바이트 난수·SHA-256·폐기/인증·scope |
| I03 | [apps/api/src/main/java/com/team1/portal/domain/integration/repository/ApiClientRepository.java:18](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/repository/ApiClientRepository.java#L18) | 해시·발급/폐기 메타데이터·사업 범위 SQL |
| I04 | [apps/api/src/main/java/com/team1/portal/domain/integration/interceptor/IntegrationAuthenticationInterceptor.java:21](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/interceptor/IntegrationAuthenticationInterceptor.java#L21) | 단일 Authorization·Bearer 인증·no-store |
| I05 | [apps/api/src/main/java/com/team1/portal/domain/integration/service/CourseSummaryService.java:45](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/service/CourseSummaryService.java#L45) | 단건 404·목록 사업 범위·페이지 상한 |
| I06 | [apps/api/src/main/java/com/team1/portal/domain/integration/repository/CourseSummaryRepository.java:61](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/repository/CourseSummaryRepository.java#L61) | 허용 사업·활성/보관 필터 SQL |
| I07 | [apps/api/src/main/java/com/team1/portal/domain/integration/controller/ApiClientController.java:28](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/controller/ApiClientController.java#L28) | 관리자 세션 발급 201/no-store·폐기 204 |
| I08 | [apps/api/src/main/java/com/team1/portal/domain/integration/dto/IssuedApiClientResponse.java:21](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/dto/IssuedApiClientResponse.java#L21) | 토큰 원문 없는 문자열 표현 |
| I09 | [apps/api/src/main/java/com/team1/portal/domain/integration/interceptor/IntegrationCallLogInterceptor.java:37](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/interceptor/IntegrationCallLogInterceptor.java#L37) | 최종 GET/HEAD 상태·식별 ID 기록과 저장 실패 격리 |
| I10 | [apps/api/src/main/java/com/team1/portal/domain/integration/repository/IntegrationCallLogRepository.java:15](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/domain/integration/repository/IntegrationCallLogRepository.java#L15) | 헤더/외부키/쿼리/본문 없는 고정 로그 컬럼 |
| I11 | [apps/api/src/main/resources/db/migration/V32__add_integration_api_clients.sql:1](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/resources/db/migration/V32__add_integration_api_clients.sql#L1) | 해시 UNIQUE/형식·scope CHECK·발급/폐기 FK |
| I12 | [apps/api/src/main/resources/db/migration/V33__add_integration_call_logs.sql:1](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/resources/db/migration/V33__add_integration_call_logs.sql#L1) | 호출 기록 컬럼·상태/메서드/종류 CHECK |
| I13 | [contracts/api/integration.md:5](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/contracts/api/integration.md#L5) | 세션/Bearer/NLP 토큰 경계 계약 |
| U01 | [apps/api/src/test/java/com/team1/portal/domain/integration/service/ApiClientServiceTest.java:42](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/test/java/com/team1/portal/domain/integration/service/ApiClientServiceTest.java#L42) | 해시 저장·toString 비노출·비관리자 거부·폐기 후 거부 테스트 |
| U02 | [apps/api/src/test/java/com/team1/portal/domain/integration/interceptor/IntegrationCallLogInterceptorTest.java:31](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/test/java/com/team1/portal/domain/integration/interceptor/IntegrationCallLogInterceptorTest.java#L31) | 인증 거부의 식별 ID·401 기록 mock 테스트 |
| U03 | [apps/api/src/test/java/com/team1/portal/acceptance/common/access/CommonTaskAccessTest.java:40](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/test/java/com/team1/portal/acceptance/common/access/CommonTaskAccessTest.java#L40) | 세션만의 요약 요청 거부·발급/조회/폐기·사업 403/404·DB 로그 테스트 |
| U04 | [apps/api/src/test/java/com/team1/portal/acceptance/common/access/CommonTaskAccessTest.java:107](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/test/java/com/team1/portal/acceptance/common/access/CommonTaskAccessTest.java#L107) | 서비스 토큰만으로 일반 업무 변경 금지·부작용 없음 테스트 |

U01은 해시만 저장·토큰 toString 비노출·비관리자 거부·폐기 인증 거부를 확인하는 mock 단위 테스트다.
U02는 거부 요청 로그의 식별 ID/401 저장을 확인하는 mock 테스트다. U03/U04는 DB 연계
MockMvc acceptance 정의로 세션/Bearer 경계·사업 403/404·조회·폐기·호출 기록 및 변경 부작용을
검증한다. 이 테스트 코드를 직접 읽었으며 이번에 새로 실행하지 않았다. 통과 근거는 P125의
PR head CI 성공이고, 실제 HTTPS/운영 클라이언트 시험 결과로 확대하지 않는다.

## 7. 기존 테스트·PR·코드 근거

### 과거 실행 증거: 이번에 재실행한 결과가 아님

| 증거 | 기준·확인 방법 | 확인 결과·한계 |
|---|---|---|
| P13 [PR13](https://github.com/mungn0603-code/automation-portal/pull/13) | GitHub 병합/CI 메타데이터 | MERGED. PostgreSQL Compose·Spring/Flyway 작업 SUCCESS. 현재 운영 DB 권한을 조회한 결과는 아님. |
| P44 [PR44](https://github.com/mungn0603-code/automation-portal/pull/44) | NLP lock·라이선스 PR 메타데이터 | MERGED, NLP pytest 등 CI SUCCESS. 라이선스·CVE 전체 적합성 판정 아님. |
| P118 [PR118](https://github.com/mungn0603-code/automation-portal/pull/118) | head `da3fc805f64e8cb8fcdb72b917e55c9ad6ffee3e`, main 통합 `3e4eaeb71f812b7309f361443b5c3e1eed3b5d3c` | NLP source integrity·PostgreSQL Compose·Spring/Flyway 모두 SUCCESS. 실제 HTTPS Spring/브라우저 성공을 보장하지 않음. |
| P118-body | PR 본문: 당시 main `78b8d21` | N07 20/20, Windows 268 통과/7 skip, WSL 275/275, Compose 5조합 기록. 이후 변경이나 현재 main 재실행으로 확대하지 않음. |
| P118-review | PR의 healthz 리뷰 답글 | 작성자가 Nginx 1.30.6/1.30.7 HTTP 14/14와 비신뢰 403·허용 200 확인을 보고. 이번 재현/원본 외부 로그 검증은 아님. main은 static alias와 회귀를 포함. |
| P124 | [NLP 검사](https://github.com/mungn0603-code/automation-portal/actions/runs/44650039699), [PostgreSQL CI](https://github.com/mungn0603-code/automation-portal/actions/runs/44650039761), head `e4ecbcb7` | 세 job SUCCESS. 해당 PR의 과거 기록이며 실제 모델 실행/운영 보안 인증 아님. |
| P125 | [NLP 검사](https://github.com/mungn0603-code/automation-portal/actions/runs/44650384608), [PostgreSQL CI](https://github.com/mungn0603-code/automation-portal/actions/runs/44650384444), PR head `df18dcb9` | 세 job SUCCESS, APPROVED 리뷰 후 main 병합. 테스트 정의와 코드를 직접 대조했으나 이번 재실행이나 운영 검증은 아님. |
| P125-main | 병합 SHA `db4c60b8`, [NLP 검사](https://github.com/mungn0603-code/automation-portal/actions/runs/44657471194), [PostgreSQL CI](https://github.com/mungn0603-code/automation-portal/actions/runs/44657471241) | 최종 조회: NLP Source Integrity와 PostgreSQL Compose SUCCESS, Spring Boot Flyway and backup restore QUEUED(전체 PostgreSQL CI 미완료). 완료 전 전체 성공으로 간주하지 않으며 이후 상태는 실행 기록에서 확인. |

### 고정 main 코드·테스트 위치

기존 E/T 근거는 최초 main에서 보존하고 새 main에도 대조했다. 바뀐 E01/T03 위치는
새 main의 고정 SHA 링크로 교체했다. PR125 신규 파일은 문서 브랜치에 복사하지 않고
아래 고정 SHA 링크로 연결한다. 이후 소스가 바뀌면 다시 대조한다.
T 항목은 정의 확인이며 새 실행 기록이 아니다.

| ID | 파일·코드 위치 | 확인 내용 |
|---|---|---|
| E01 | [apps/api/src/main/java/com/team1/portal/global/config/WebMvcConfig.java:50](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/main/java/com/team1/portal/global/config/WebMvcConfig.java#L50) | 업무 API 기본 인증·CORS |
| E02 | [apps/api/src/main/java/com/team1/portal/domain/auth/interceptor/AuthenticationInterceptor.java:30](../../apps/api/src/main/java/com/team1/portal/domain/auth/interceptor/AuthenticationInterceptor.java#L30) | 승인 상태·변경 요청 Origin |
| E03 | [apps/api/src/main/java/com/team1/portal/domain/auth/service/TestLoginAuthenticator.java:21](../../apps/api/src/main/java/com/team1/portal/domain/auth/service/TestLoginAuthenticator.java#L21) | 시험 로그인 활성 조건·비밀번호 비교 |
| E04 | [apps/api/src/main/java/com/team1/portal/domain/auth/session/AuthSession.java:23](../../apps/api/src/main/java/com/team1/portal/domain/auth/session/AuthSession.java#L23) | 세션 교체·4시간 유휴·12시간 최대 수명 |
| E05 | [apps/api/src/main/java/com/team1/portal/domain/auth/controller/AuthController.java:70](../../apps/api/src/main/java/com/team1/portal/domain/auth/controller/AuthController.java#L70) | 로그인·로그아웃·쿠키 |
| E06 | [apps/api/src/main/resources/application.yaml:28](../../apps/api/src/main/resources/application.yaml#L28) | NLP 설정·세션 쿠키·multipart 기본값 |
| E07 | [apps/api/src/main/java/com/team1/portal/domain/nlp/service/QuestionService.java:32](../../apps/api/src/main/java/com/team1/portal/domain/nlp/service/QuestionService.java#L32) | 사용자·사업·근거 권한·질문 기록 흐름 |
| E08 | [apps/api/src/main/java/com/team1/portal/domain/nlp/client/NlpAskClient.java:32](../../apps/api/src/main/java/com/team1/portal/domain/nlp/client/NlpAskClient.java#L32) | 외부 오류 본문 비노출·오류 변환 |
| E09 | [apps/api/src/main/java/com/team1/portal/global/config/NlpClientConfig.java:55](../../apps/api/src/main/java/com/team1/portal/global/config/NlpClientConfig.java#L55) | 고정 NLP 주소·HTTP(S) 검증·리다이렉트 금지 |
| E10 | [nlp/app/main.py:153](../../nlp/app/main.py#L153) | 서비스 토큰·요청 검증·상태 로그 |
| E11 | [nlp/app/engine.py:48](../../nlp/app/engine.py#L48) | 지원 패턴 개인정보 마스킹 |
| E12 | [apps/api/src/main/java/com/team1/portal/domain/nlp/service/QuestionLogService.java:101](../../apps/api/src/main/java/com/team1/portal/domain/nlp/service/QuestionLogService.java#L101) | 마스킹 질문·결과 저장 |
| E13 | [apps/api/src/main/java/com/team1/portal/domain/document/storage/DocumentFileStorage.java:51](../../apps/api/src/main/java/com/team1/portal/domain/document/storage/DocumentFileStorage.java#L51) | PDF 크기·헤더·생성 키·파일 접근 |
| E14 | [apps/api/src/main/java/com/team1/portal/domain/document/service/DocumentService.java:273](../../apps/api/src/main/java/com/team1/portal/domain/document/service/DocumentService.java#L273) | 외부 문서 링크 HTTP(S) 검증 |
| E15 | [apps/api/src/main/java/com/team1/portal/domain/nlp/repository/NlpKnowledgeRepository.java:69](../../apps/api/src/main/java/com/team1/portal/domain/nlp/repository/NlpKnowledgeRepository.java#L69) | 권한별 자료 조회·바인딩 SQL |
| E16 | [compose.yaml:10](../../compose.yaml#L10) | DB loopback 공개·영속 bind |
| E17 | [infra/compose/application.yaml:7](../../infra/compose/application.yaml#L7) | API/Web 포트·환경변수·영속 PDF·리소스 |
| E18 | [infra/compose/nlp.yaml:12](../../infra/compose/nlp.yaml#L12) | NLP 내부 포트·root 이미지·모델/데이터/지식 mount |
| E19 | [nlp/Dockerfile:1](../../nlp/Dockerfile#L1) | NLP 이미지·lock 설치·USER 미선언 |
| E20 | [apps/api/Dockerfile:16](../../apps/api/Dockerfile#L16) | API 비root 런타임 |
| E21 | [apps/web/Dockerfile:18](../../apps/web/Dockerfile#L18) | Web 비root 런타임 |
| E22 | [infra/proxy/edge-compose.yaml:9](../../infra/proxy/edge-compose.yaml#L9) | Edge 비root·읽기 전용·cap 제거·TLS 키 bind |
| E23 | [infra/proxy/render_n07.py:70](../../infra/proxy/render_n07.py#L70) | 전달 헤더 초기화·쿠키·Location·peer 제한 |
| E24 | [infra/scripts/application_compose.py:50](../../infra/scripts/application_compose.py#L50) | 외부 env·고정 파일 조합·생성 사전 검사 |
| E25 | [infra/scripts/check_document_storage.py:71](../../infra/scripts/check_document_storage.py#L71) | 허용/보호 루트·링크·UID 검사 |
| E26 | [infra/scripts/nlp_source_integrity.py:122](../../infra/scripts/nlp_source_integrity.py#L122) | 정확한 schema·파일 목록·개별/bundle SHA 검증 |
| E27 | [infra/scripts/nlp_cache_init.py:106](../../infra/scripts/nlp_cache_init.py#L106) | 기동 전 소스·고정 모델 환경·캐시 검증 |
| E28 | [apps/api/src/main/java/com/team1/portal/global/exception/GlobalExceptionHandler.java:116](../../apps/api/src/main/java/com/team1/portal/global/exception/GlobalExceptionHandler.java#L116) | 예상하지 못한 오류의 고정 메시지 |
| E29 | [.github/workflows/postgresql-ci.yaml:9](../../.github/workflows/postgresql-ci.yaml#L9) | 읽기 권한·checkout·mock/DB/Flyway CI |
| E30 | [.github/workflows/nlp-ci.yaml:18](../../.github/workflows/nlp-ci.yaml#L18) | NLP 가짜 모델 테스트·의존성 설치 |
| E31 | [.github/workflows/nlp-integrity-ci.yaml:10](../../.github/workflows/nlp-integrity-ci.yaml#L10) | 전체 PR·main push·수동 소스 검사 |
| E32 | [.gitignore:1](../../.gitignore#L1) | 로컬 환경·로그·산출물 제외 |
| E33 | [infra/postgres/nlp-permissions.sql:168](../../infra/postgres/nlp-permissions.sql#L168) | D-03 DB 최소 권한 |
| E34 | [apps/api/build.gradle:28](../../apps/api/build.gradle#L28) | 의존성 선언·Jackson 버전 재정의 |
| E35 | [apps/web/package-lock.json:4](../../apps/web/package-lock.json#L4) | 프론트 의존성 lock |
| E36 | [nlp/requirements.lock:5](../../nlp/requirements.lock#L5) | NLP 설치 의존성 lock |
| E37 | [docs/deployment/base-path-https-n07.md:91](../../docs/deployment/base-path-https-n07.md#L91) | N07 배포 신뢰 경계·미검증 범위 |
| E38 | [infra/compose/application.env.example:16](../../infra/compose/application.env.example#L16) | 시험 환경 예제 |
| E39 | [infra/compose/ci.yaml:5](../../infra/compose/ci.yaml#L5) | 시험 DB 호스트 포트 제거 |
| T01 | [apps/api/src/test/java/com/team1/portal/domain/auth/controller/AuthControllerTest.java:49](../../apps/api/src/test/java/com/team1/portal/domain/auth/controller/AuthControllerTest.java#L49) | 세션 교체·Origin·로그아웃·만료 경계 테스트 존재 |
| T02 | [apps/api/src/test/java/com/team1/portal/domain/auth/service/TestLoginAuthenticatorTest.java:39](../../apps/api/src/test/java/com/team1/portal/domain/auth/service/TestLoginAuthenticatorTest.java#L39) | 시험 비밀번호·비활성 모드 테스트 존재 |
| T03 | [apps/api/src/test/java/com/team1/portal/global/config/CorsConfigTest.java:57](https://github.com/mungn0603-code/automation-portal/blob/db4c60b8b4fe4dd57b12ddd8dddf46aeabcba370/apps/api/src/test/java/com/team1/portal/global/config/CorsConfigTest.java#L57) | CORS/비신뢰 Origin 테스트 존재 |
| T04 | [apps/api/src/test/java/com/team1/portal/domain/nlp/service/QuestionServiceTest.java:132](../../apps/api/src/test/java/com/team1/portal/domain/nlp/service/QuestionServiceTest.java#L132) | 허용 범위 밖 근거 차단 테스트 존재 |
| T05 | [apps/api/src/test/java/com/team1/portal/domain/nlp/client/NlpAskClientTest.java:166](../../apps/api/src/test/java/com/team1/portal/domain/nlp/client/NlpAskClientTest.java#L166) | NLP 오류 본문 비노출·상태 변환 테스트 존재 |
| T06 | [apps/api/src/test/java/com/team1/portal/global/config/NlpClientConfigTest.java:79](../../apps/api/src/test/java/com/team1/portal/global/config/NlpClientConfigTest.java#L79) | NLP 주소·timeout 검증 테스트 존재 |
| T07 | [apps/api/src/test/java/com/team1/portal/domain/document/storage/DocumentFileStorageTest.java:150](../../apps/api/src/test/java/com/team1/portal/domain/document/storage/DocumentFileStorageTest.java#L150) | 파일 키·symlink·크기 테스트 존재 |
| T08 | [apps/api/src/test/java/com/team1/portal/global/exception/GlobalExceptionHandlerTest.java:28](../../apps/api/src/test/java/com/team1/portal/global/exception/GlobalExceptionHandlerTest.java#L28) | 고정 API 오류 응답 테스트 존재 |
| T09 | [tests/infra/test_n07_proxy.py:167](../../tests/infra/test_n07_proxy.py#L167) | 프록시 신뢰 경계·healthz 정적 회귀 |
| T10 | [tests/infra/test_document_storage.py:195](../../tests/infra/test_document_storage.py#L195) | 누락 경로·UID·보호 경로·오류 로그 mock 회귀 |
| T11 | [tests/infra/test_nlp_source_integrity.py:36](../../tests/infra/test_nlp_source_integrity.py#L36) | 추가/삭제/변조·정규화·schema·bundle 회귀 |
| T12 | [tests/infra/test_nlp_cache_init.py:19](../../tests/infra/test_nlp_cache_init.py#L19) | 캐시 무결성·모델 환경 회귀 |
| T13 | [tests/infra/test_d03_permissions.py:12](../../tests/infra/test_d03_permissions.py#L12) | DB 권한 SQLSTATE·격리 가드 mock 회귀 |
| T14 | [nlp/tests/test_api.py:57](../../nlp/tests/test_api.py#L57) | 가짜 모델 기반 NLP API 회귀 |

추가 제외 정책: `.gitignore`, `apps/api/.dockerignore`, `apps/web/.dockerignore`는 env/log/일부
백업 산출물을 제외하지만 비밀정보 스캐너가 아니다. `nlp/.dockerignore`도 별도 범위를 가지며,
현재 NLP Dockerfile의 COPY 대상이 app/와 lock이라는 점을 함께 확인했다. 전체 build context에
비밀 파일이 절대 없다는 주장은 하지 않는다. `docs/security/`에는 본 보고서 전 `.gitkeep`만 있었다.

### 이번 문서 검증 기록

- 최신 main SHA와 PR124/125 상태·변경 경로·CI 메타데이터 읽기 전용 조회.
- E/T 근거 파일 존재, 표시 줄의 실제 문자열, 문서 내부 ID 및 상대 링크 검증.
- 문서의 공백/개행과 `git diff --check`, 신규 파일 공백 별도 검사.
- 제한된 추적 파일 패턴 검사: private-key header·일부 GitHub/AWS credential 형태만,
  값은 출력하지 않으며 결과는 이번 작업 최종 보고에 기록한다. 0건이어도 비밀정보 없음의 증명은 아님.
- 실제 서비스·Docker/DB·모델·스캔 제품·Gradle/JUnit/pytest·GitHub Actions 신규 실행 없음.

## 8. 결론 및 잔여 위험

**정적 점검 보고서 작성은 완료하되 운영 보안 검증 완료는 보류한다.** 승인된 통제나
테스트를 새로 만든 것으로 표현하지 않고 기존 코드·PR·증적을 재사용했다.

#95의 문서 산출물 요건은 이 보고서로 리뷰할 수 있다. 이슈 최종 완료는 담당자 리뷰,
A01~A10 미검증 범위 확인, 높은 조건부 위험의 운영 차단/해소 또는 책임자·기한을 명시한
인수, 후속 시험 계획에 대한 합의 후 판정한다. 위험을 인수했다고 자동으로 안전해지는 것은 아니다.
현재는 그 리뷰·인수/실환경 검증을 수행하지 않았으므로 #95를 완료 처리하지 않는다.

우선순위는 (1) 운영 test 인증·비밀값·직접 노출 차단 조건 확인, (2) PR124 반영 후
캐시 보호 재평가 및 PR125 병합 CI/운영 후속 검증, (3) #87/#93 실제 연동·권한·PII·복구 시험,
(4) 공급망·관측·runner 증거 확보다.
기존 개발 worktree·PR 브랜치·Docker·DB·모델 cache·백업은 이 보고서 작업 대상이 아니다.
