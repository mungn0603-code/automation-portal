# NLP 연동용 Spring 저장 구조

NLP 담당자가 지식 식별자·공개 범위·질문 기록의 저장 경계를 확인하기 위한 명세다.
Spring DB를 원본으로 두며 NLP는 HTTP API로 연동한다.

질문 요청·응답은 [NLP ask 계약](nlp-ask.md), 지식 교체 형식은 [NLP 지식 교체 계약](nlp-kb.md), 화면·관리자 API는 [물어보기 API](questions.md)를 따른다.
실제 DDL은 [V10](../../apps/api/src/main/resources/db/migration/V10__add_nlp_knowledge_sources.sql)~[V17](../../apps/api/src/main/resources/db/migration/V17__add_document_index_jobs.sql) 마이그레이션에 정의되어 있다.

## 1. 현재 구현 범위

| 구분 | 현재 상태 |
| --- | --- |
| 문서·Q&A 메타데이터와 사업별 공개 범위 | 저장 구조·허용 목록 조회·개발용 원본 시드 구현 |
| 관리자 Q&A 관리 | 목록·편집 상세·등록·수정/비활성화·변경 시 판 증가/감사 구현 |
| 질문 API | Spring이 허용 목록을 계산해 NLP 호출, 응답 검증 후 마스킹 기록 저장 |
| 기록 관리 | 관리자 목록 조회·답 없음 처리·단건 삭제·보관 설정·배치 정리·정기 실행 구현 |
| 문서 등록 | 관리자 PDF·외부 링크 등록·목록·인증 열람·삭제·DB ID 색인·재시도/복구 구현 |
| 의도·예시 질문 | 저장 구조·원본 시드·관리자 목록/편집 상세 조회·의도/초기 예시 등록·의도/예시 통합 수정·변경 시 판 증가 구현. 전체 지식 자동 송신·반영 상태·재시도 구현 |

시드는 같은 원본의 Q&A·문서 메타데이터를 DB에 입력하고 변경 시 반영을 예약한다. 시드 명령에서는 외부 호출하지 않으며 일반 서버가 지식·문서 작업을 처리한다.

## 2. 문서와 공개 사업

### documents

| 컬럼 | 형식·필수 | 의미 |
| --- | --- | --- |
| id | bigint PK, 자동 생성 | Spring 문서 ID. NLP 색인의 doc_id에 문자열로 전달 |
| business_scope | varchar(20), 필수 | ALL / SELECTED, 기본 SELECTED |
| document_type_id | bigint FK, 필수 | 기존 document_types.id |
| title | varchar(255), 필수 | 공백이 아닌 제목. 미삭제 문서 사이에서 고유하며 Q&A의 source_doc 및 DOC 의도의 제목 참조와 일치 필요 |
| effective_date | date, nullable | 시행일 |
| source_type | varchar(20), 필수 | FILE / LINK |
| storage_key | text, nullable | FILE의 저장 키. FILE이면 공백 불가 |
| original_filename | text, nullable | FILE의 원래 파일명. FILE이면 공백 불가 |
| file_size_bytes | bigint, nullable | 업로드 원본 바이트 수, 0 이상. 기존 미수집·LINK는 null |
| page_count | int, nullable | 색인 성공 시 수집한 PDF 쪽수, 1 이상. 미수집·LINK는 null |
| external_url | text, nullable | LINK의 http(s) URL. FILE이면 null |
| content_revision | int, 필수 | 1 이상, 기본 1 |
| index_status | varchar(20), 필수 | PENDING / PROCESSING / READY / FAILED / UNSUPPORTED, 기본 PENDING |
| index_error | text, nullable | 색인 오류 정보 |
| created_by | bigint FK, 필수 | 등록 사용자 users.id |
| created_at / updated_at | timestamptz, 필수 | 등록·변경 시각 |
| deleted_at | timestamptz, nullable | 삭제 시각. null이면 미삭제 |

V21의 `idx_documents_active_title`은 deleted_at이 null인 문서의 제목만 고유하게 제한한다. 삭제 행의 ID·제목·참조는 유지한다.

LINK는 storage_key·original_filename이 null이어야 한다. FILE은 external_url이 null이어야 한다.
문서 등록·열람·삭제와 색인 상태는 [문서 API](documents.md)를 따른다. 메타데이터·공개 사업·감사는 같은 트랜잭션으로 저장하며 확정된 DB 롤백에서는 생성 파일을 정리한다. 커밋 결과가 불명확하면 파일을 보존한다.
색인 실행권·임대 시각·재시도 세대·실패 수·다음 실행 시각·삭제 정리 완료 시각은 documents에 저장한다. 외부 호출 동안 DB 행 잠금은 유지하지 않는다.

### document_versions

문서의 내용 판별 원본을 보관한다. `(document_id, content_revision)` 복합 PK이며,
현재 판은 documents.content_revision으로 구분한다. 새 등록·교체 시 판을 보존하며 버전 목록·과거 판 열람은 [문서 API](documents.md)를 따른다. 과거 PDF 복원은 기존 원본을 참조하는 새 판을 추가한다.

| 컬럼 | 형식·필수 | 의미 |
| --- | --- | --- |
| document_id | bigint FK, 필수 | 동일 문서의 documents.id |
| content_revision | int, 필수 | 1 이상의 내용 판 |
| source_type | varchar(20), 필수 | FILE / LINK |
| storage_key / original_filename | text, nullable | FILE 원본 키·표시용 이름. LINK이면 null |
| external_url | text, nullable | LINK의 HTTP(S) 주소. FILE이면 null |
| effective_date | date, nullable | 해당 판의 시행일 |
| file_size_bytes / page_count | bigint / int, nullable | 수집한 원본 크기·쪽수. LINK이면 null |
| created_by / created_at | bigint FK / timestamptz, 필수 | 해당 판 등록자·등록 시각 |

V20 적용 시 미삭제 문서의 현재 판을 이관한다. 기존에 수집하지 않은 크기·쪽수는 null을 유지하며,
이미 삭제된 문서의 원본 복구나 과거에 보관하지 않은 판을 생성하지 않는다.
버전 원본은 API 문서 저장 폴더의 파일이므로 DB 백업과 원본 파일 백업이 모두 필요하다.

### document_businesses

| 컬럼 | 형식·필수 | 의미 |
| --- | --- | --- |
| document_id | bigint FK, 복합 PK | documents.id |
| business_id | bigint FK, 복합 PK | businesses.id |

ALL은 연결 행이 없고 SELECTED는 공개 사업 연결이 한 개 이상이어야 한다.
이 조합 규칙은 서비스에서 검증하며 잘못된 조합은 허용 목록 조회에서 제외한다.
문서 허용 목록에는 미삭제·FILE·READY이며 선택 사업에 공개된 문서만 포함한다. 선택 사업은 활성 상태여야 한다.

NLP 개발용 PDF 자동 색인은 문서 제목을 doc_id로 사용한다. Spring 연동 색인은 실제 DB 문서 ID 문자열을 사용해야 한다. 파일명·제목을 Spring 문서 ID 대신 보내지 않는다. 색인 성공을 확인한 뒤 READY로 전환한다.

### task_template_documents / task_documents

| 테이블 | 복합 PK·외래키 | 의미 |
| --- | --- | --- |
| task_template_documents | template_id → task_templates.id, document_id → documents.id | 템플릿의 현재 문서 연결 |
| task_documents | task_id → tasks.id, document_id → documents.id | 할 일 생성·반영 당시의 문서 연결 |

템플릿 등록·PATCH로 현재 연결을 저장하고 생성·미완료 재계산 시 업무에 복사한다. 완료 업무의 당시 연결은 유지한다.
문서 삭제·템플릿 연결 해제로 당시 연결을 연쇄 삭제하지 않는다. 문서 본문 열람은 현재 권한을 별도로 검사한다.

## 3. Q&A와 공개 사업

### qa_entries

| 컬럼 | 형식·필수 | 의미 |
| --- | --- | --- |
| id | bigint PK, 자동 생성 | Spring 내부 Q&A ID |
| business_scope | varchar(20), 필수 | ALL / SELECTED, 기본 SELECTED |
| qa_key | varchar(100), 필수·고유 | NLP의 qa_key와 같은 값. 예시 QA-01 |
| question | text, 필수 | 공백이 아닌 등록 질문 |
| answer | text, 필수 | 공백이 아닌 등록 답변 |
| source_document_id | bigint FK, nullable | 출처 documents.id |
| source_page | int, nullable | 출처 쪽수. 값이 있으면 출처 문서 필수, 1 이상 |
| is_active | boolean, 필수 | 활성 여부, 기본 true |
| created_at / updated_at | timestamptz, 필수 | 등록·변경 시각 |

### qa_businesses

| 컬럼 | 형식·필수 | 의미 |
| --- | --- | --- |
| qa_id | bigint FK, 복합 PK | qa_entries.id |
| business_id | bigint FK, 복합 PK | businesses.id |

공개 사업의 ALL·SELECTED 규칙은 문서와 같다. 활성 Q&A의 자체 공개 범위로 allowed_qa_keys를 계산한다.
Q&A와 출처 문서의 공개 범위는 각각 검사한다. Q&A가 허용돼도 출처 문서가 허용되지 않으면 해당 doc_id·인용을 응답에 포함하지 않는다. 문서 색인 전에도 Q&A 답변은 가능하다.

관리자 Q&A 목록·편집 상세 조회는 [지식 관리 API](nlp-management.md)를 따른다. 상세는 전체 지식 판과 원문·공개 사업·출처 ID를 같은 시점 기준으로 읽는다. 등록·수정·비활성화는 원본·공개 사업·판 증가·감사와 같은 트랜잭션으로 제공하며 무변경은 판을 유지한다.

전체 전송 목록을 조립할 때 qa_key·question·answer는 같은 이름으로 전달하고, source_document_id는 문서 제목 source_doc으로 변환한다. 공통 사업은 business="", 지정 사업은 이름을 세미콜론으로 연결한다. source_page는 그대로 전달한다.

## 4. 질문 기록

### question_logs

| 컬럼 | 형식·필수 | 의미 |
| --- | --- | --- |
| id | bigint PK, 자동 생성 | 질문 기록 ID |
| user_id / business_id | bigint FK, 필수 | 요청 사용자·선택 사업 |
| conversation_id | UUID, 필수 | 화면 채팅창 ID. 첫 요청에서 생략하면 Spring이 발급 |
| request_type | varchar(30), 필수 | QUESTION / CANDIDATE_SELECTED / NONE_SELECTED |
| masked_query | text, 필수 | NLP가 반환한 현재 질문의 masked_query. 공백 불가 |
| status | varchar(20), 필수 | answered / clarify / no_answer / pii_warning |
| intent_key | varchar(100), nullable | NLP 응답 intent |
| confidence | double precision, nullable | NLP 응답 점수, -1~1. NLP 내부의 반올림 전 문맥 비교 점수와 별도 |
| context_used | boolean, 필수 | 문맥 사용 여부. true이면 status는 clarify |
| response_snapshot | jsonb object, 필수 | 권한 검증 후 화면 응답 스냅샷 |
| intents_snapshot | jsonb array, 필수 | NLP 응답의 당시 의도 순위 |
| handled_by | bigint FK, nullable | 답 없음 최초 처리자 |
| handled_at | timestamptz, nullable | 답 없음 최초 처리 시각 |
| created_at | timestamptz, 필수 | 기록 생성 시각 |

NLP에 보내는 conversation_id는 `u{사용자ID}:b{사업ID}:{채팅창UUID}`다. 화면에는 채팅창 UUID만 반환하며 같은 UUID라도 사용자·사업이 다르면 NLP 문맥을 분리한다.

질문 원문·직전 질문·합친 검색문은 별도로 저장하지 않는다. masked_query가 없으면 저장을 거부하며 원문으로 대체하지 않는다. 마스킹 범위는 NLP가 반환한 값에 따른다.

선택 알림도 각각 저장한다. NLP 문맥 기억을 유지하는 것과 Spring 선택 알림 기록은 별개다. 선택 후보 식별자를 요청으로 받지 않으므로 어떤 후보를 골랐는지와 이전 질문 기록의 직접 연결은 현재 저장하지 않는다.

handled_by·handled_at은 둘 다 null이거나 no_answer에서 둘 다 값이 있어야 한다.
처리·삭제 감사는 기존 audit_logs에 HANDLE_QUESTION / DELETE_QUESTION으로 저장한다. 관리자 API 동작은 [물어보기 API](questions.md)의 **5. 답 없음 질문 처리** 절을 따른다.

질문 기록은 기본 자동 삭제가 없다. NLP의 대화 문맥 TTL과 Spring 질문 기록 보관은 별도 정책이다.

## 5. 개발용 원본 시드

운영 원본 documents.csv 5건·qa.csv 14건의 입력 범위·재실행 동작·색인 준비는 [개발용 데이터 입력](../../docs/database/development-seed.md)을 따른다.


## 6. 질문 기록 보관 설정

question_retention_settings는 전체 사업 공통 설정을 한 행으로 저장한다.

| 컬럼 | 형식·필수 | 의미 |
| --- | --- | --- |
| id | smallint PK | 고정값 1 |
| retention_days | int, nullable | null은 삭제 안 함. 값이 있으면 1 이상 일수 |
| version | bigint, 필수 | 기본 0. 실제 설정 변경 시 증가 |
| updated_by | bigint FK, nullable | users.id. 초기값 null |
| updated_at | timestamptz, 필수 | 초기 생성·실제 변경 시각 |

변경은 행 잠금과 버전 검사 후 기존 audit_logs에 UPDATE_QUESTION_RETENTION으로 전후 값을 함께 저장한다. [물어보기 API](questions.md)의 **7. 질문 기록 보관 설정** 절을 따른다.

내부 정리는 설정 행을 잠근 상태에서 질문 기록을 제한 건수만 삭제한다. 처리 중인 기록은 SKIP LOCKED로 건너뛰며 같은 트랜잭션에서 PURGE_QUESTION_LOGS 감사를 저장한다. actor_id는 시스템 실행을 뜻하는 null이고, 질문 내용은 남기지 않는다. 정기 작업은 배치마다 별도 트랜잭션으로 실행하고, 삭제 건수가 배치 한도보다 작아지면 해당 주기를 종료한다. 개발용 시드 실행에서는 등록하지 않는다.


## 7. 의도·예시 질문

### nlp_intents

| 컬럼 | 형식·필수 | 의미 |
| --- | --- | --- |
| id | bigint PK, 자동 생성 | Spring 의도 ID |
| intent_key | varchar(100), 필수·고유 | NLP intent_key |
| name | varchar(255), 필수 | 공백이 아닌 의도 이름 |
| business_scope | varchar(20), 필수 | ALL / SELECTED |
| target_type | varchar(20), 필수 | QA / DOC / SCREEN |
| qa_id | bigint FK, nullable | QA 대상 qa_entries.id |
| document_id | bigint FK, nullable | DOC 대상 documents.id |
| screen_path | text, nullable | SCREEN의 내부 절대 경로. 외부 주소·이중 슬래시 시작·역슬래시·제어문자 제외 |
| is_active | boolean, 필수 | 활성 여부, 기본 true |
| created_at / updated_at | timestamptz, 필수 | 등록·변경 시각 |

대상 종류에 맞는 값 한 개만 저장한다. NLP 전송 시 QA는 qa_key, DOC는 문서 제목, SCREEN은 경로로 변환한다.
공개 사업은 nlp_intent_businesses(intent_id, business_id)의 복합 PK로 연결하며 ALL·SELECTED 규칙은 문서·Q&A와 같다.

### nlp_intent_examples

| 컬럼 | 형식·필수 | 의미 |
| --- | --- | --- |
| id | bigint PK, 자동 생성 | 예시 ID |
| intent_id | bigint FK, 필수 | nlp_intents.id |
| example | varchar(500), 필수 | 공백이 아닌 예시 질문. 같은 의도 내 원문 중복 불가 |
| created_at | timestamptz, 필수 | 등록 시각 |

현재 개발 시드는 운영 원본 intents.csv 16건·intent_examples.csv 128건을 입력한다. 원본에 없는 기존 의도·예시는 보존한다. 관리자 조회는 [지식 관리 API](nlp-management.md)를 따른다. 의도·초기 예시 등록과 의도/예시 통합 수정은 판 증가·감사와 함께 제공한다. 의도는 삭제 대신 비활성화한다. 변경 확정 뒤 최신 전체 지식을 NLP에 자동 전송한다.


## 8. 지식 판

nlp_knowledge_state는 전체 원본 지식의 판을 한 행으로 저장한다.

| 컬럼 | 형식·필수 | 의미 |
| --- | --- | --- |
| id | smallint PK | 고정값 1 |
| revision | bigint, 필수 | 1 이상, 초기값 1 |
| updated_at | timestamptz, 필수 | 판 생성·변경 시각 |
| sync_status | varchar(20), 필수 | PENDING·SYNCING·SYNCED·RETRYING·FAILED |
| nlp_revision | bigint, nullable | 마지막으로 확인한 NLP 판 |
| sync_attempts | int, 필수 | 현재 판의 연속 실패 수 |
| sync_error | varchar(40), nullable | 원문을 포함하지 않는 실패 코드 |
| sync_checked_at | timestamptz, nullable | 마지막 확인·반영 시도 시각 |
| sync_next_attempt_at | timestamptz, 필수 | 다음 전송·확인 가능 시각 |
| sync_token | uuid, nullable | 실행권 소유 토큰 |
| sync_lease_until | timestamptz, nullable | 실행권 만료 시각 |

의도·예시·Q&A 변경과 문서 삭제 시 판을 증가시킨다. 신규 문서 등록은 전송 지식을 변경하지 않아 판 잠금·증가 없이 저장한다. 개발 시드의 판 갱신·재실행 정책은 [개발용 데이터 입력](../../docs/database/development-seed.md)의 **3. 재실행 시 주의** 절을 따른다. 원본 변경과 같은 트랜잭션에서 전송 대기로 바꾸고, 커밋 후 별도 실행기로 전달한다. 시드 실행에서는 전송하지 않으며 다음 일반 서버 실행에서 대기 작업을 복구한다.

### 전체 전송 목록

판·의도·예시·Q&A는 하나의 DB 스냅샷으로 읽는다. 활성 의도 중 비활성 Q&A 또는 삭제된 문서를 대상으로 하는 의도와 그 예시는 전송 목록에서 제외한다. 색인 대기 문서의 의도는 유지하며 실제 검색 허용 여부는 문서의 색인 상태로 판단한다. 삭제 문서를 참조하는 Q&A는 답변을 유지하고 전송용 출처 제목·쪽수만 비운다. DB의 출처 연결은 관리 조회용으로 보존한다.

활성 Q&A는 전체를 포함하고 지정 사업은 ID 순서로 정렬한다. 사업별 열람 제한은 질문 요청의 허용 목록으로 적용한다.
의도·예시가 없거나 Q&A가 있는데 QA 의도가 없으면 전송을 중단한다. 지정 공개 범위의 사업 연결이 없는 경우에도 전체 공통으로 바꾸지 않고 중단한다. 원본을 자동 수정하지 않는다.

반영 상태·확인한 NLP 판·실패 코드·다음 시도 시각은 같은 상태 행에 보존한다. 실행권은 짧은 트랜잭션으로 임대하고 외부 호출 중 DB 잠금은 유지하지 않는다. 실행권이 만료되면 복구하며 이전 실행의 결과는 새 실행권·원본 변경·수동 재시도 예약을 덮어쓰지 않는다.
상태·재시도 API와 복구 정책은 [NLP 지식 관리 API](nlp-management.md)의 **NLP 반영 상태·재시도** 절을 따른다.
