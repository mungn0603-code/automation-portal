# Automation Portal Team 1

## 폴더 안내

| 경로 | 용도 |
| --- | --- |
| `apps/web/` | 웹 애플리케이션 |
| `apps/api/` | Spring Boot 프로젝트 전체 (`build.gradle`, `src/` 등) |
| `nlp/` | NLP 서비스 또는 모듈 |
| `seed/dummy-pack/` | 제공된 더미팩 원본 복사본 |
| `contracts/api/` | API 명세와 공통 규약 |
| `contracts/data/` | 데이터 참조 관계와 검증 규칙 |
| `infra/` | Compose 추가 설정, 프록시, 실행 환경 |
| `ops/` | 백업·복구·모니터링·스케줄링 |
| `scripts/` | 공통 실행 스크립트 |
| `tests/` | 서비스 전체 인수·통합·성능 테스트 |
| `docs/` | 설계 결정·요구사항·운영 문서 |

빈 폴더의 `.gitkeep`은 실제 파일을 추가할 때 삭제해도 됩니다.

## 실행·연동 문서

- [백엔드 로컬 실행](docs/development/backend-local.md): macOS·Windows·IntelliJ, DB·시드·Swagger 확인
- [개발용 데이터 입력](docs/database/development-seed.md), [DB 구조·마이그레이션](docs/database/README.md)
- [프론트 실행](apps/web/README.md), [NLP 실행](nlp/README.md)
- [API 계약](contracts/api/): 요청·응답·권한·오류와 구현/후속 범위

## 협업 규칙

- 브랜치: `타입/파트/영문-작업명` (예: `feat/back/course-api`)
- 커밋: `타입(파트): 한글 변경 내용` (예: `chore(common): 프로젝트 기본 구조 추가`)
- 파트: `front`, `back`, `nlp`, `infra`, `common`
- PR에는 변경 내용과 검증 결과를 작성하고 팀원 1명 이상 리뷰 및 CI 통과 후 병합합니다.
