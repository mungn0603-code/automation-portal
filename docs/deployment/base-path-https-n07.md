# N07: BASE_PATH와 HTTPS 프록시

## 범위와 현재 상태

외부 HTTPS 프록시가 `/portal`을 제거하고 Web `/` 및 내부 `/api/**`로
전달한다. Spring context-path는 `/`를 유지한다. TLS 종료는 이 문서의
독립 edge Nginx에서 수행하는 배포 예시이며 실제 운영 도메인·인증서
발급/갱신·공개 IP 정책은 운영 담당자가 확정해야 한다.

프론트 Vite base, API URL, PDF URL 처리는 프론트 PR #117의 범위다.
인프라는 Docker 빌드 인자를 연결하지만 프론트 소스를 대신 변경하지 않는다.
프론트 변경이 포함된 소스로 재빌드하기 전에는 `/portal` 지원으로 판단하지 않는다.
백엔드 `server.forward-headers-strategy`도 백엔드 작업이다. 헤더 도착 확인과
Spring의 `isSecure()`/URL 생성 확인을 구분한다.

## 구성

- `infra/proxy/render_n07.py`: 표준 Python만 사용하여 외부 디렉터리에 설정 생성
- `infra/proxy/edge-compose.yaml`: N01과 다른 프로젝트의 TLS 프록시
- `WEB_NGINX_CONFIG`: N01 Web에 선택적으로 읽기 전용 설정 바인드
- 미설정 시 기존 `apps/web/nginx.conf` 사용: 기존 루트 배포 동작 유지

공식 `application_compose.py`의 서비스·파일 허용 목록과 PDF 사전 검사는
수정하지 않는다. edge Compose를 공식 실행기에 섞지 않는다. edge는 명시한
해당 배포의 기존 N01 네트워크에만 연결한다. CI 임시 DB 파일, 재시작 정책,
NLP 모델·캐시·무결성 검사는 변경하지 않는다.

## BASE_PATH 정책

BASE_PATH 환경변수와 --base-path 인자가 모두 없으면 기본값은 /이다.
명령행 인자가 환경변수보다 우선한다. /portal 배포는 명시적으로 지정한다.
빈 문자열은 설정 오류로 거부하며 루트는 /로 지정한다.
프록시 생성과 프론트 빌드는 각각 실행하며 동일한 BASE_PATH를 지정한다. 생성기 실행만으로 이미 빌드된 파일이 변경되지는 않는다.

입력 `/portal`, `/portal/`은 `/portal`로 정규화하고 `/`은 접두사 없음으로
취급한다. 평문 경로 segment만 허용한다. URL·쿼리·상대 경로·`..`·중복 슬래시·
인코딩된 BASE_PATH 및 설정 삽입 문자는 거부한다. 이는 설정 입력 검사이며
모든 애플리케이션 URL의 유효성 검사 역할을 대신하지 않는다.

- `/portal?x=1` → HTTPS `/portal/?x=1`, 상태 308
- `/portal/api/...` → Web `/api/...` → Spring `/api/...`
- `/portal/assets/...` → Web `/assets/...`
- `/portal/login` → Web `/login` SPA fallback
- 공개 접두사 밖의 HTTPS 경로는 404
- `/` 모드에서는 접두사 제거·슬래시 정규화 리다이렉트를 하지 않는다.

308은 메서드를 보존하는 리다이렉트다. 대상 정적 Web은 POST를 지원하지
않을 수 있다. raw request URI에서 접두사만 제거하므로 쿼리 인코딩·중복
쿼리 항목을 유지한다. 메서드와 body는 변경하지 않는다. API 오류를 SPA로
치환하지 않는다. API 경로의 11m 요청 제한과 기존 60초 프록시 제한을 유지한다.

## 프론트 Docker 빌드 연동

`application.yaml`은 `web.build.args.BASE_PATH`에 `${BASE_PATH:-/}`를 전달한다.
Web Dockerfile은 빌드 stage의 `ARG BASE_PATH=/`를 `npm run build`에 전달한다.
런타임 Nginx 환경변수가 아니며, 기존 멀티스테이지 빌드와 루트 기본값을 유지한다.
BASE_PATH를 바꾸면 프론트 정적 파일이 포함된 Web 이미지를 반드시 재빌드하고
그 이미지를 배포해야 한다. 컨테이너 환경변수만 변경하거나 이전 이미지를
`--no-build`로 재사용해도 정적 파일의 URL은 바뀌지 않는다.

N01 외부 env에 `BASE_PATH=/portal/`을 지정했다면 N07 생성기에도
`--base-path /portal/`을 지정한다. 기존 예시의 `/portal`도 같은 접두사다.
루트 배포는 BASE_PATH를 생략하거나 `/`로 지정한다. 셸 환경변수가 env 파일보다
우선하므로 서로 다른 값이 남아 있지 않은지 확인한다.

다음은 프론트 변경 반영 후 수행할 재빌드 예시이며 이번 작업의 실행 결과가 아니다.
경로·프로젝트명은 해당 배포에 맞게 지정하고, DB/PDF/NLP 보존·사전 검사 정책은 유지한다.
이미지 빌드는 컨테이너 기동을 대신하지 않으며, 이후 기존 공식 실행기로 배포한다.

```sh
docker compose --project-directory . -p deployment-unique \
  --env-file /srv/ax/private/application.env \
  -f compose.yaml -f infra/compose/ci.yaml -f infra/compose/application.yaml \
  config --quiet
docker compose --project-directory . -p deployment-unique \
  --env-file /srv/ax/private/application.env \
  -f compose.yaml -f infra/compose/ci.yaml -f infra/compose/application.yaml \
  build web
```

2026-11-18 PR #117이 병합된 main `26d199b`를 #93 브랜치에 반영했다.
현재 Vite는 BASE_PATH를 지원하며, Docker 빌드 인자와 API·PDF URL의
BASE_URL 처리도 연결되어 있다. 저장소 밖의 격리 사본에서 Node 22.22.0으로
`/`와 `/portal/` 프론트 빌드가 모두 성공했고 HTML·정적 리소스 경로를 확인했다.
실제 프론트 모듈의 API·PDF URL과 로그인·로그아웃 요청은 mock으로 검증했다.

이 결과는 Docker 이미지 빌드나 실제 Nginx·HTTPS·Spring 세션 통합 검증을
의미하지 않는다. 최신 통합본의 해당 실행 및 브라우저 인증·세션 쿠키 발급과
만료·리다이렉트는 아직 미검증이며 별도 통합 시험이 필요하다.

## 신뢰 경계와 HTTPS

edge는 클라이언트가 주입한 `Forwarded`를 제거하고 Proto/Host/Port/Prefix/For를
검증된 배포 값과 실제 peer로 재설정한다. 공개 Host는 설정한 단일 authority만
허용한다. HTTP는 설정한 고정 HTTPS authority로 308 전환한다. redirect 목적지에
클라이언트 Host를 조합하지 않는다. Nginx proxy resolver는 Docker의 127.0.0.11을
사용하므로 이 구성은 Docker 네트워크용이다.

생성한 Web 설정은 **직접 관측한 edge IPv4 하나만** 애플리케이션 접근을
허용한다. `/healthz`만 컨테이너 로컬 127.0.0.1 접근도 허용한다. API 전달 전에
Proto=https, Host/Forwarded-Host, Port, Prefix를 검증하고 동일한 값만 Spring으로
전달한다. 신뢰할 수 없는 peer의 요청은 거부하며 전달받은 헤더만으로 신뢰하지 않는다.
`real_ip`로 peer를 먼저 바꾸는 별도 설정을 덧붙이지 않는다.

Docker 호스트 관리자와 같은 네트워크 관리 권한까지 격리하는 구조는 아니다.
다른 테넌트를 해당 네트워크에 연결하지 않고 Docker 소켓을 노출하지 않아야 한다.
운영에서는 Web/API의 직접 공개 포트를 제한한다. edge가 재생성되어 IP가 바뀌면
기존 Web allow 규칙은 fail-closed한다. 실제 IP를 다시 확인한 새 외부 디렉터리에
web.conf를 생성하고 `WEB_NGINX_CONFIG`를 바꿔 Web을 재생성해야 한다. 파일만
교체해도 기존 바인드 마운트가 갱신된다고 가정하지 않는다.

Spring의 Forwarded Header 전략은 백엔드 담당자와 확정한 후 적용한다.
이 구현은 백엔드 설정을 대신 추가하지 않는다. HTTPS 배포의 별도 N01 env에는
`SESSION_COOKIE_SECURE=true`, 정확한 `AUTH_ALLOWED_ORIGINS=https://<host>`
(비표준 포트가 있으면 포함)를 사용한다. Origin에는 `/portal`을 포함하지 않는다.

## 쿠키와 Location

edge의 `proxy_cookie_path ~^/$ /portal`은 정확히 `Path=/`인 쿠키만 보정한다.
로그인 발급과 로그아웃 만료에 같은 규칙을 적용한다. 이미 `/portal`인 Path는
유지한다. JSESSIONID에는 Secure·HttpOnly·SameSite=Lax를 유지/추가한다.
루트 모드의 Path는 `/`이다. 과거 Path=/ 쿠키가 남은 배포를 전환할 때는
사용자 세션 종료와 구 쿠키 만료 방안을 별도로 계획한다. Path는 완전한 보안
격리 수단이 아니므로 호스트 공유 정책도 검토한다.

Location 변환은 `/api` 경계의 루트 상대 URL과 명시한 내부/public authority의
HTTP(S) API URL로 제한한다. api:8080, 설정한 Web upstream 및 공개 authority만
변환하며 외부 URL·scheme-relative URL·다른 경로는 그대로 둔다. 이미 접두사가
붙은 Location에는 중복으로 붙이지 않는다. 명시하지 않은 내부 alias/port는
자동 추측하지 않는다. 응답이 새로운 형식을 사용하면 백엔드와 먼저 합의한다.
Web Nginx의 중간 proxy_redirect는 끄고 edge에서만 변환한다.

## 배포 절차 예시 (운영 실행 결과가 아님)

아래 경로·도메인은 예시다. 운영 인증서·키·실제 env는 Git 밖에 보관한다.
새 설정 파일은 덮어쓰지 않으며 출력은 저장소 내부에 생성할 수 없다.

1. 기존 절차로 독립 DB/PDF/NLP 경로와 N01 외부 env를 준비한다.
2. 공식 실행기로 해당 배포의 DB를 먼저 시작하여 N01 네트워크를 만든다.
3. edge.conf를 생성한다.

```sh
python3 -B infra/proxy/render_n07.py --component edge \
  --base-path /portal --public-host portal.example.test --https-port 443 \
  --output-dir /srv/ax/n07/deployment-unique
```

4. 별도 edge env 파일에 다음을 설정한다. key 파일은 컨테이너 UID/GID 101이
읽을 수 있어야 한다. 프록시 이미지는 검토된 로컬 Nginx 이미지가 필요하며
이 Compose는 build/pull을 하지 않는다.

```dotenv
N07_PROXY_IMAGE=reviewed-nginx:local
N07_HTTP_PORT=80
N07_HTTPS_PORT=443
# 기본은 loopback. 공개 바인딩은 방화벽·TLS 정책 확정 후 별도로 설정.
N07_BIND_IP=127.0.0.1
N07_APP_NETWORK=deployment-unique_default
N07_EDGE_CONFIG=/srv/ax/n07/deployment-unique/edge.conf
N07_CERT_FILE=/srv/ax/private/server.crt
N07_KEY_FILE=/srv/ax/private/server.key
```

```sh
docker compose -p deployment-unique-edge --env-file /srv/ax/private/edge.env \
  -f infra/proxy/edge-compose.yaml config --quiet
docker compose -p deployment-unique-edge --env-file /srv/ax/private/edge.env \
  -f infra/proxy/edge-compose.yaml up -d --no-build --pull never
```

5. 해당 edge 컨테이너의 정확한 프로젝트 라벨·네트워크 ID·실제 IPv4를
inspect로 확인한다. 출처를 검증하지 않은 IP/CIDR를 입력하지 않는다.

```sh
python3 -B infra/proxy/render_n07.py --component web \
  --base-path /portal --public-host portal.example.test --https-port 443 \
  --trusted-proxy <inspected-edge-ipv4> \
  --output-dir /srv/ax/n07/deployment-unique
```

6. N01 외부 env의 `WEB_NGINX_CONFIG`를 생성한 web.conf로 지정한다.
기존 공식 실행기로 API/Web(+선택 NLP)를 시작한다. PDF UID 검사와
NLP 무결성 검사를 우회하지 않는다. 정상 root 배포에서는 WEB_NGINX_CONFIG를 설정하지 않는다.
7. 검증한 CA로 HTTPS 요청을 확인한다. 운영에서 인증서 검증을 끄지 않는다.
인증서 갱신·유효기간 감시·reload 절차는 운영 구성에 맞게 별도 구현한다.

## 검증 범위

`tests/infra/test_n07_proxy.py`는 설정 입력·라우팅·헤더·쿠키·Location 및 N01
보존을 검사하는 단위 및 Compose config 정적 테스트다. `n07_http_fixture.py`는 합성 HTTP 계약
픽스처이며 Spring 로그인·권한·실제 PDF 저장·NLP를 구현하는 서버가 아니다.

로컬 격리 시험은 실제 Nginx와 테스트용 CA 인증서, 표준 HTTP CookieJar로
프록시 변환을 확인한다. 이 결과를 실제 브라우저 또는 Spring E2E로 확대하지 않는다.
실행별 상세 결과와 실패 기록은 저장소 밖 시험 증적에 남긴다.

전체 완료 전 프론트 Vite base/API/PDF URL·정적 리소스·Router basename 연동,
실제 Spring Forwarded Header 인식·발급/만료 쿠키·Location 생성, 브라우저
로그인·로그아웃, 운영 TLS·신뢰 경계, Mac/ARM64를 추가 검증해야 한다.

### 2026-11-17 기존 실행 기록

기준 main `1d4d556a58e991bf1ff04fed0de6696eec39ff42`, WSL Linux AMD64에서
로컬 Nginx/Python 이미지를 사용한 최종 50개 검사와 추가 보안 2개가 통과했다.
실제 TLS·Nginx 문법·경로·헤더·쿠키·Location·합성 PDF Range를 확인했으며
백엔드는 합성 픽스처다. 초기 읽기 전용 임시 경로 오류는 수정 후 재검증했다.
기존 React HTML에 루트 asset URL이 남는 것도 확인했으므로 `/portal` 프론트
통합 성공으로 기록하지 않는다. 인증은 CookieJar 기준이다. 실제 브라우저,
Spring·DB·NLP E2E, 운영 인증서, Mac/ARM64는 미검증이다.

### 2026-11-18 PR 준비 점검

생성기의 BASE_PATH 미지정 기본값을 `/`로 명시하고, 유효한 대문자 경로가
설정 문자열 치환에 다시 사용되지 않도록 단일 치환으로 보완했다. 해당 오류는
회귀 테스트로 수정 전 재현했다. 이번 단계에서는 컨테이너를 생성하거나 실행하지
않으며 과거 실제 Nginx 결과를 최신 main 통합 검증으로 확대하지 않는다.
최신 main 병합과 프론트·백엔드 반영 후 실제 HTTPS·브라우저 통합을 다시 확인한다.
