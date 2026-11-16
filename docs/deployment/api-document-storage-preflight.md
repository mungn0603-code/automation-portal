# API PDF 저장소 사전 검사와 공식 실행 진입점

공식 생성 명령은 `python3 -B infra/scripts/application_compose.py`입니다.
기존에는 배포 문서에서 Compose를 직접 호출했으며 PDF 경로 검사가 없었습니다.
기존 DB 전용 CI/Flyway 시험은 application.yaml을 사용하지 않으므로 변경하지 않습니다.
이 진입점은 Linux/WSL의 로컬 `unix:///var/run/docker.sock` 환경을 지원합니다.
Windows Python은 실제 UID 검사를 통과시킬 수 없으며 Linux/WSL에서 실행해야 합니다.

## 경로 준비

새 전용 허용 루트와 그 아래의 새 PDF 폴더를 운영자가 먼저 준비합니다.
예시는 일반적인 Linux 경로이며 기존 디렉터리에 chown/chmod를 적용하는 명령이 아닙니다.
실제 배포에서 새로운 경로임을 확인한 뒤에만 실행하세요.

```sh
sudo install -d -m 0750 /srv/ax/pdf-only
sudo install -d -m 0750 -o 10001 -g 10001 /srv/ax/pdf-only/documents
```

외부 환경 파일의 기존 `API_DOCUMENTS_HOST_DIR`에 `/srv/ax/pdf-only/documents`를 설정합니다.
`POSTGRES_DATA_DIR` 및 NLP 경로도 각각 별도로 준비한 기존 디렉터리여야 합니다.
실제 환경 파일은 저장소 밖에 두고 접근 권한을 제한하세요. 비밀번호나 토큰을 출력하지 않습니다.
허용 루트는 PDF만을 위한 좁은 경로여야 하며 저장소·DB·백업을 포함할 수 없습니다.

`--protected-root`를 반복해 모든 개발 worktree/DB/백업 루트를 선언합니다.
누락된 외부 백업 위치를 도구가 자동 발견하지는 못합니다. 운영자가 완전한 보호 목록을 제공해야 합니다.
현재 저장소, 환경 파일의 DB/NLP 경로도 보호 대상으로 추가합니다. 보호 경로 역시 기존 디렉터리로
검사 가능해야 하며 링크/Windows reparse point를 허용하지 않습니다.

검사는 디렉터리를 만들거나 권한을 변경하지 않습니다. 경로의 모든 부모를 lstat하고
심볼릭 링크·reparse point·`..`·허용 루트 이탈·Git worktree 내부를 거부합니다.
Compose 상대 경로 기준은 첫 파일인 저장소 루트입니다. 저장소 내부 저장은 금지하므로
배포에는 canonical 절대 Linux 경로를 사용하세요. 보안 관련 경로는 literal 값만 지원합니다.
변수 치환·역슬래시·중복 키·여러 줄/escape 해석 등 모호한 경로는 추측하지 않고 거부합니다.
부모 셸의 같은 이름 변수가 환경 파일보다 우선합니다. 기존 COMPOSE_* 선택 override와
DOCKER_HOST/DOCKER_CONTEXT는 해제해야 합니다. 별도 환경변수 이름을 추가하지 않습니다.

## 공식 명령

저장소 루트에서 실행합니다. 예시의 프로젝트명·환경 파일·보호 루트를 자신의 격리 환경에 맞춥니다.
운영자는 PDF 폴더에 exclusive nonce를 만들고 지울 권한도 필요합니다.
아래 sudo는 이 접근 검증을 위한 예시입니다. 실행 계정에 적절한 ACL이 있다면 sudo 없이도 가능합니다.
소유권 검사를 root의 os.access 결과로 대체하지 않습니다.

```sh
sudo python3 -B infra/scripts/application_compose.py \
  --project-name ax-application-unique123 --env-file /srv/ax/private/application.env \
  --allowed-root /srv/ax/pdf-only \
  --protected-root /srv/ax/backups --protected-root /srv/ax/development \
  up db api web --detach --no-build --wait
```

프로젝트명은 실제로 소문자·숫자로 교체하세요. 기존 개발 프로젝트명을 재사용하지 않습니다.
NLP는 실제 모델·캐시·리소스 준비가 승인된 뒤 같은 명령에 `--nlp`를 추가하고
`up db api web nlp --detach --no-build --wait`를 선택합니다. 파일 조합은 다음과 같습니다.

- 기본: compose.yaml + infra/compose/ci.yaml + infra/compose/application.yaml
- NLP: 위 조합 + infra/compose/nlp.yaml, profile nlp

ci.yaml을 사용해 DB 호스트 포트를 제거합니다. 기존 DB/NLP 서비스 설정은 바꾸지 않습니다.
NLP의 모델·캐시·소스 무결성 검증을 생략하지 않습니다. NLP 실제 기동은 이번 작업 범위 밖입니다.

`up`, `create`, `run`만 생성 명령으로 허용합니다. API 선택, 전체 서비스 선택,
web의 API dependency가 실행되는 경우에는 반드시 검사합니다. `run`은 서비스 하나만 허용하며
임의 볼륨·환경변수·entrypoint override는 허용하지 않습니다. db만 선택하거나 web을 `--no-deps`로
실행하면 PDF UID 검사를 강제하지 않습니다. Compose 자체의 필수 환경변수는 여전히 필요합니다.

`config`는 `--quiet` 검사만 수행하며 UID 검사·파일 생성·컨테이너 생성은 하지 않습니다.
빌드/조회/중지 등은 기존 명시적 파일 조합으로 관리하되 생성·재기동은 공식 진입점의 `up`으로
수행하세요. `start`/`restart`, 직접 Compose/ Docker 호출, 외부 시험 드라이버는 이 검사를
우회할 수 있습니다. 모든 Docker 사용을 기술적으로 차단했다는 의미가 아닙니다.

## 실제 UID 검사와 실행 연결

1. 호스트 경로·허용/보호 루트·부모 링크·디렉터리 identity를 검사합니다.
2. Compose config JSON을 메모리에서만 해석하고 PDF bind source와 검사 경로를 비교합니다.
3. 로컬 API 이미지로 새 `network=none`, `--pull=never`, UID/GID 10001:10001 검사용 컨테이너를
   실행합니다. 읽기 전용 rootfs, cap-drop ALL, no-new-privileges, 64m/0.25 CPU/32 pids 제한입니다.
4. 호스트가 만든 exclusive nonce를 UID 10001이 읽고, 자신이 만든 별도 디렉터리에서
   파일 생성·읽기·추가 쓰기를 검증합니다. 기존 PDF를 읽거나 수정하지 않습니다.
   자신이 생성한 검사 파일만 지우며 새 검사 컨테이너만 `--rm`으로 제거합니다.
5. 디렉터리/부모의 dev·inode를 다시 확인하고, 고정된 JSON을 stdin으로 넘겨 Compose를 한 번 호출합니다.
   환경 파일을 재해석하거나 비밀값을 담은 임시 config 파일을 만들지 않습니다.

호스트 경로 검사 실패 시 Docker 호출은 0회입니다. UID 검사 실패는 검사 컨테이너/Docker 조회가
필요하므로 Docker 호출 자체가 0회인 것은 아니지만 Compose 생성 명령은 호출하지 않습니다.
실패 항목·경로·이유·조치와 nonzero를 반환하며 Docker의 원문 출력/전체 config/환경값은 출력하지 않습니다.
이미지 부재·Docker 실패·30초 probe timeout도 성공으로 간주하지 않습니다. timeout 시에는 자신의
고유 `ax-pdf-preflight-*` 이름/라벨 자원 잔존 여부를 조사한 후 별도 승인된 정리 절차를 사용하세요.
전역 prune이나 기존 컨테이너 정리는 하지 않습니다.

Docker 29.4.3 / Compose 5.1.3 / WSL AMD64의 과거 시험 540870081ee0에서는
`create_host_path: false`와 별도 CLI `--mount` 모두에서 없는 디렉터리가 생성됐습니다.
정확한 내부 원인 계층은 미확정입니다. 이 옵션만으로 자동 생성을 막는다고 보장하지 않습니다.
이번 공식 진입점이 Docker보다 먼저 경로 부재를 차단하도록 보완한 것입니다.

## 남은 경계와 백업

검사 직후 identity를 다시 보지만, 마지막 검사와 Docker mount 사이의 TOCTOU 경쟁을 완전히
제거하지는 못합니다. 신뢰하지 않는 사용자가 허용 루트/부모를 바꾸지 못하도록 운영 권한을 제한하세요.
호스트 매핑·UID 테스트는 해당 이미지/엔진/파일시스템 시점의 결과이며 Windows ACL, ARM64,
실제 Spring PDF 업로드/파서·NLP E2E 및 모든 기존 PDF의 읽기 권한을 보장하지 않습니다.

PostgreSQL dump, API `/data/documents` 원본 PDF, NLP `/data/docs` 및 `/data/kb`는 별도 저장소입니다.
같은 쓰기 중지 구간에서 일관되게 백업하고 복원 후 storage_key·문서 상태·kb_revision을 대조합니다.
`/models`는 모델 캐시이며 기존 정책을 유지합니다. 이번 도구는 백업을 생성/삭제하거나 캐시를 변경하지 않습니다.
이전 Flyway/PDF 파일 검증과 새 사전 검사 결과를 실제 Spring 업로드 성공으로 확대하지 않습니다.
