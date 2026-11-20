# 데이터베이스 안내

현재 스키마는 PostgreSQL 17과 [Flyway 마이그레이션](../../apps/api/src/main/resources/db/migration/) 기준이다.
서버 시작 시 Flyway가 미적용 버전을 순서대로 실행하고, JPA의 `ddl-auto=validate`로 엔티티와 대조한다.

- [백엔드 실행](../development/backend-local.md): DB 준비 → 시드 → 서버 → Swagger 확인
- [개발용 시드](development-seed.md): 입력 범위·재실행·로컬 초기화
- [기존 DB의 V2 이관 확인](v2-migration.md): 빈 DB가 아닌 경우의 주의사항
- [DB 실행·접속](../deployment/postgresql.md), [백업·복구](../runbooks/postgresql-backup-restore.md)

## 1. 마이그레이션

| 버전 | 변경 |
| --- | --- |
| [V1](../../apps/api/src/main/resources/db/migration/V1__core_schema.sql) | 사업·사용자·과정·배정·템플릿·업무·처리/감사·불일치·휴일의 핵심 15개 테이블 |
| [V2](../../apps/api/src/main/resources/db/migration/V2__refine_org_course_keys_and_add_seed_records.sql) | 조직 code 제거, 과정 외부 키 전체 고유화, 리더 유형·열람 대상, seed_records |
| [V3](../../apps/api/src/main/resources/db/migration/V3__template_version.sql) | 템플릿 동시 수정 version |
| [V4](../../apps/api/src/main/resources/db/migration/V4__task_generation_snapshots.sql) | 생성 당시 template_version·마감 보정 JSON |
| [V5](../../apps/api/src/main/resources/db/migration/V5__separate_area_leader_scope.sql) | 리더 지정 영역 area_id, 역할 중복 제약 갱신 |
| [V6](../../apps/api/src/main/resources/db/migration/V6__preserve_task_action_request_version.sql) | 처리 요청의 최초 request_version |
| [V7](../../apps/api/src/main/resources/db/migration/V7__link_task_action_cancellations.sql) | 완료 취소에 연결된 확인 해제의 caused_by_action_log_id |
| [V8](../../apps/api/src/main/resources/db/migration/V8__add_task_memos.sql) | 상시 업무 누적 메모 task_memos |
| [V9](../../apps/api/src/main/resources/db/migration/V9__add_course_import_previews.sql) | CSV 작업·행별 미리보기·검증 기준·적용 결과 |
| [V10](../../apps/api/src/main/resources/db/migration/V10__add_nlp_knowledge_sources.sql) | 문서·Q&A 메타데이터와 사업 범위 연결 |
| [V11](../../apps/api/src/main/resources/db/migration/V11__add_question_logs.sql) | 마스킹된 현재 질문·선택 알림·결과 스냅샷 기록 |
| [V12](../../apps/api/src/main/resources/db/migration/V12__add_question_handling.sql) | 답 없음 기록 최초 처리자·시각과 미처리 조회 인덱스 |
| [V13](../../apps/api/src/main/resources/db/migration/V13__add_question_retention_settings.sql) | 질문 기록 보관 일수·설정 버전의 단일 행 |
| [V14](../../apps/api/src/main/resources/db/migration/V14__add_nlp_intents.sql) | 의도·공개 사업 연결·예시 질문 |
| [V15](../../apps/api/src/main/resources/db/migration/V15__add_nlp_knowledge_state.sql) | 전체 NLP 원본 지식 판의 단일 행 |
| [V16](../../apps/api/src/main/resources/db/migration/V16__add_nlp_knowledge_sync.sql) | 지식 반영 상태·재시도·작업 임대 |
| [V17](../../apps/api/src/main/resources/db/migration/V17__add_document_index_jobs.sql) | 문서 색인·삭제 정리 예약·작업 세대·임대 |
| [V18](../../apps/api/src/main/resources/db/migration/V18__add_user_version.sql) | 사용자 승인·설정 변경의 버전 검사 |
| [V19](../../apps/api/src/main/resources/db/migration/V19__add_document_display_metadata.sql) | 문서 파일 크기·전체 쪽수 |
| [V20](../../apps/api/src/main/resources/db/migration/V20__add_document_versions.sql) | 문서 판별 원본·등록 정보 보존 |
| [V21](../../apps/api/src/main/resources/db/migration/V21__allow_deleted_document_title_reuse.sql) | 미삭제 문서만 제목 고유화, 삭제한 문서 제목 재사용 |
| [V22](../../apps/api/src/main/resources/db/migration/V22__add_template_and_task_documents.sql) | 템플릿 문서 연결과 업무 당시 문서 연결 분리 |
| [V23](../../apps/api/src/main/resources/db/migration/V23__create_tags.sql) | 사업별 이름 고유 태그 |
| [V24](../../apps/api/src/main/resources/db/migration/V24__add_template_tags.sql) | 템플릿·태그 연결 |
| [V25](../../apps/api/src/main/resources/db/migration/V25__add_task_tag_snapshots.sql) | 업무 당시 태그 이름 스냅샷 |
| [V26](../../apps/api/src/main/resources/db/migration/V26__add_tag_state_and_version.sql) | 태그 활성 상태·동시 수정 버전 |
| [V27](../../apps/api/src/main/resources/db/migration/V27__add_business_version.sql) | 사업 설정 동시 수정 버전 |
| [V28](../../apps/api/src/main/resources/db/migration/V28__add_org_unit_version.sql) | 조직 단위 설정 동시 수정 버전 |
| [V29](../../apps/api/src/main/resources/db/migration/V29__add_area_version.sql) | 영역 설정 동시 수정 버전 |
| [V30](../../apps/api/src/main/resources/db/migration/V30__add_document_type_version.sql) | 문서 종류 설정 동시 수정 버전 |
| [V31](../../apps/api/src/main/resources/db/migration/V31__separate_live_task_reference_types.sql) | 단일 기준 업무의 고유 키에 기준 종류 추가, 이전 기준 완료 기록과 새 기준 업무 공존 |

적용된 SQL은 수정하지 않고 새 버전을 추가한다. 특정 DB의 적용 여부는 파일 존재가 아닌 `flyway_schema_history`로 확인한다.

```sql
SELECT installed_rank, version, script, success
FROM flyway_schema_history ORDER BY installed_rank;
```

## 2. 주요 테이블과 관계

| 묶음 | 테이블 | 역할 |
| --- | --- | --- |
| 분류 | businesses / areas / org_units / document_types | 사업·업무 영역·조직·문서 종류. 조직과 영역은 사업별 소속이 아닌 전역 설정 |
| 계정 | users / user_areas | 이메일·상태·소속 조직·사용자 버전, 담당·열람용 영역 |
| 권한 | user_roles | 역할·범위·리더 유형·열람 화면·리더 지정 영역. 사용자당 여러 행 |
| 과정 | courses | 사업·조직·외부 키·기간·장단기·일정 개정·동시 수정 버전 |
| 배정 | course_assignees | 과정·영역별 현재 공동 담당자 |
| 템플릿 | task_templates | 사업별 업무 내용·기준일·오프셋·확인 필요 여부 |
| 업무 | tasks | 생성된 내용·영역·기간·마감·보정·상태·적용 버전 스냅샷 |
| 처리 | task_action_logs | 완료·확인·취소, 실제 처리자·당시 역할·시각·원본/연결 이력 |
| 상시 메모 | task_memos | ALWAYS의 작성자·내용·시각·재전송 식별자 |
| 불일치 | task_issues | 완료 업무와 새 일정·템플릿 규칙의 차이 |
| 휴일 | holidays | 날짜·출처(API/MANUAL)·이름 |
| 감사 | audit_logs | 정보·일정·배정·CSV 등의 변경 전후 JSON·처리자·시각 |
| CSV | course_import_jobs / course_import_rows | PREVIEW/APPLIED/CANCELLED, 요약·검증 기준·행 판정·경고·요청/결과 |
| 지식 자료 | documents / document_businesses / qa_entries / qa_businesses | 문서 출처·색인 상태, Q&A와 각각의 공개 사업 범위 |
| 질문 기록 | question_logs | 사용자·사업·대화·요청 종류, 현재 마스킹 질문, 상태·의도·점수·화면 결과·기록 시각 |
| 보관 설정 | question_retention_settings | 질문 기록 보관 일수·설정 버전·변경자·시각의 단일 행 |
| 의도 | nlp_intents / nlp_intent_businesses / nlp_intent_examples | 의도별 답변 대상·공개 사업·예시 원문 |
| 지식 판 | nlp_knowledge_state | 전체 NLP 원본 지식의 revision·변경 시각을 보관하는 단일 행 |
| 시드 관리 기반 | seed_records | 생성 행 추적용 구조. 현재 developmentSeed는 이 테이블을 사용하지 않음 |

담당 배정과 실제 처리자는 구분한다.

- 현재 담당자: `courses → course_assignees → users`. 공동 담당자 수만큼 업무를 복제하지 않는다.
- 처리 이력: `tasks → task_action_logs → users`. 배정이 바뀌어도 당시 처리자·역할·스냅샷은 유지한다.
- 생성 기준: `courses + task_templates → tasks`. 현재 템플릿을 조회해 과거 업무 내용을 덮어쓰지 않는다.

## 3. 식별·중복·시간 규칙

| 대상 | 식별·제약 |
| --- | --- |
| 사용자 | 정규화한 이메일(trim·소문자) 고유 |
| 과정 | external_key 시스템 전체 고유. 다른 사업의 동일 키를 자동 이동·덮어쓰지 않음 |
| 템플릿 | 사업 + template_key 고유 |
| 영역 / 조직 | 영역 code·이름, 조직 이름으로 참조. 조직에는 code 없음 |
| 담당 배정 | 과정 + 영역 + 사용자 고유 |
| 현재 업무 | 비대체 월 업무는 과정 + 템플릿 + 실제 기간, 비월 업무는 과정 + 템플릿 고유 |
| 역할 | 사용자·역할·범위·조직·리더 유형·열람 대상·지정 영역 조합 고유. NULL도 중복으로 취급 |
| 휴일 | 날짜 + 출처 고유. 같은 날짜의 API/MANUAL을 영업일 계산에서는 하루로 처리 |
| 재전송 | 처리 이력·메모의 request_id 고유. 두 종류는 별도 저장 |

- 업무 날짜는 `date`, 시각은 `timestamptz`다. 날짜 판정은 KST이며 시각 응답은 오프셋 포함 ISO 8601이다.
- 과정·업무·템플릿 version은 동시 수정 검사, schedule_revision·template_revision은 계산 기준 개정이다.
- LONG은 양끝 포함 180일 이상, SHORT는 미만이다. MONTH_END는 달력 말일이 아닌 과정 시작일 기준 월 주기다.
- user_roles.area_id는 영역 리더의 범위이며 user_areas와 별개다. org_units.is_active와 is_closed도 다른 의미다.

## 4. 저장·조회 규칙

- 과정 일정 변경·CSV 적용은 미완료를 재계산하고 완료 스냅샷·상시 메모를 보존한다. 불일치는 task_issues에 저장한다.
- 완료 취소는 현재 규칙으로 재계산한다. 현재 업무와 겹치면 원본을 대체 TODO로 남기고 superseded_by_task_id로 연결한다.
- 기존 보정 상세·요청 버전·연결 취소 원인을 복원할 수 없는 과거 행은 NULL이다. 현재 값으로 과거를 추정하지 않는다.
- CSV에서 빠진 과정은 유지한다. 미리보기·취소는 실제 과정을 변경하지 않고 적용 실패는 전체 롤백한다.
- 과정 종료일 경과는 날짜로 계산하며 별도 종료 상태를 저장하지 않는다.

권한·요청·응답 상세는 [과정](../../contracts/api/courses-and-templates.md), [할 일](../../contracts/api/tasks.md),
[일정·재계산](../../contracts/api/schedule-and-home.md), [CSV](../../contracts/api/course-import.md),
[물어보기](../../contracts/api/questions.md), [NLP 지식 관리](../../contracts/api/nlp-management.md)를 따른다.

NLP 연동 테이블의 컬럼·식별자·저장 책임은 [Spring 저장 구조 명세](../../contracts/api/nlp-spring-storage.md)를 참고한다.

### 문서·Q&A의 NLP 검색 범위

- `business_scope=ALL`은 전체 사업 공통이며 사업 연결 행을 두지 않는다. `SELECTED`는 연결된 사업에만 공개한다.
- ALL의 무연결과 SELECTED의 한 개 이상 유효 사업 연결은 단일 행 CHECK만으로 보장할 수 없어 저장 서비스가 같은 트랜잭션에서 검증해야 한다.
- 허용 목록 조회는 연결 없는 SELECTED와 사업 연결이 섞인 ALL을 모두 제외한다. 없는·비활성 사업에서는 공통 자료도 반환하지 않는다.
- 문서는 삭제되지 않은 FILE·READY만 반환한다. 문서 DB ID의 문자열을 NLP 색인 `doc_id`에도 동일하게 사용해야 하며 색인 완료 후에만 READY로 전환한다.
- Q&A는 자체 사업 범위와 활성 상태를 검사한다. 연결된 의도나 출처 문서의 공개 범위로 Q&A 자체 접근 범위를 대체하지 않는다.
- Q&A는 허용되지만 출처 문서가 허용되지 않는 경우 문서 ID는 문서 허용 목록에 포함하지 않는다. NLP에서도 출처·인용 권한을 적용해야 한다.
- 문서 ID와 Q&A 키는 한 SQL 문으로 조회한다. 이 조회 자체는 자료 범위만 계산하며 질문 서비스가 활성 사용자·역할·선택 사업을 먼저 검사한다.
- 개발용 시드의 입력 범위·재실행 정책은 [시드 안내](development-seed.md)를 따른다.

### 질문 기록

- NLP 응답·권한 검증 후 현재 `masked_query`와 실제 결과를 저장한다. 원문 대체 저장은 금지하며 외부 호출 중 DB 트랜잭션을 유지하지 않는다.
- `request_type`으로 질문과 선택 알림을 구분한다. `response_snapshot`은 화면 결과, `intents_snapshot`은 당시 의도 순위다.
- 답 없음 처리는 행 잠금 후 최초 처리자·시각과 감사 이력을 원자적으로 저장한다. 중복 처리로 최초 정보를 덮어쓰지 않는다.
- 질문 기록 삭제는 행과 스냅샷을 제거하고 삭제 메타데이터만 감사에 남긴다. 삭제·감사는 같은 트랜잭션이다.
- 보관 설정은 question_retention_settings의 단일 행에 저장하며 기본 retention_days는 null(삭제 안 함)이다. 설정 version은 전체 지식 revision과 별개다.
- 보관 정리는 미처리 답 없음을 보존하고 생성 시각 경계로 대상을 정한다. 삭제 건수·기준 시각 등 정리 메타데이터만 시스템 감사로 남긴다.

### 의도·예시와 전체 지식 판

- nlp_intents는 QA·DOC·SCREEN 중 하나의 대상만 가진다. QA·DOC는 기존 Q&A·문서 FK이고 SCREEN은 내부 경로다.
- 공개 사업은 nlp_intent_businesses에 연결하고 ALL·SELECTED 규칙은 문서·Q&A와 같다. 예시는 nlp_intent_examples에 저장하며 같은 의도 안의 동일 원문은 중복을 허용하지 않는다.
- 의도는 삭제 대신 비활성화한다. 예시 수정 시 기존 ID·생성 시각을 유지하며 의도·전체 예시 변경과 지식 판 증가·전후 감사는 같은 트랜잭션으로 저장한다.
- nlp_knowledge_state는 초기 revision=1의 단일 행이다. 변경 시 행을 잠가 판 충돌을 확인하며 같은 내용은 판을 증가시키지 않는다.
- revision은 Spring 원본 전체의 판이며 NLP 반영 여부와 별개다. 시드에서도 원본이 변경되면 판이 증가하고, 변경이 없으면 유지한다. 시드 명령은 NLP를 호출하지 않으며 일반 서버가 대기 중인 반영 작업을 수행한다. 실제 반영 결과는 지식 반영 상태 API에서 확인한다.

## 5. 변경 시 협업

백엔드는 엔티티·Flyway·업무 API, 클라우드는 DB 실행·영속 저장·배포를 담당한다. 공용 DB 적용 버전·시점은 함께 맞춘다.
문서·Q&A 메타데이터는 Spring 업무 DB에 두며 NLP 모델·원문 색인 저장소와 구분한다. 파일 저장·색인 연결과 배포 시점은 담당자 간 맞춘다.

로컬 Spring은 `jdbc:postgresql://localhost:5432/automation_portal_dev`를 사용한다. 같은 Compose 네트워크 안에서 실행할 때만 호스트를 `db`로 바꾼다.
`.env`는 Compose용이며 로컬 Java 실행에는 환경변수를 별도로 전달한다.

마이그레이션 실패 시 대상 DB·적용 이력·오류를 확인한다. 데이터를 삭제하거나 적용된 SQL·checksum을 바꿔 통과시키지 않는다.
데이터가 필요한 DB는 [백업·복구 절차](../runbooks/postgresql-backup-restore.md)를 먼저 따른다.
