# Spring 관리자용 NLP 지식 관리 API

프론트가 Spring의 `/api/admin/nlp/**`를 호출하는 관리 API다. Spring 백엔드에서 관리하는 명세다.

활성 관리자에게 제공한다. 관리자 화면 열람 전용 계정도 실제 관리자 역할이 필요하다.
현재 의도·초기 예시 등록과 의도·예시·지식 판 조회를 제공한다. 수정·삭제·기존 의도에 예시 추가·Q&A 관리·NLP 동기화는 후속 구현이다.
저장 컬럼과 대상 연결은 [Spring 저장 구조](nlp-spring-storage.md), 지식 전송은 [NLP 지식 교체 계약](nlp-kb.md)을 따른다.

## 1. 공통 페이지

| 쿼리 | 규칙 |
| --- | --- |
| page | 기본 0. 0 이상 정수, page × size는 int 최댓값 이하 |
| size | 기본 20. 1~100 |

items와 page·size·totalElements·totalPages를 반환한다. ID는 문자열이며 항목 ID 오름차순이다.
페이지 범위를 넘으면 빈 items와 전체 건수를 반환한다. 모든 성공 응답은 Cache-Control: no-store다.

## 2. 의도 목록

`GET /api/admin/nlp/intents`

비활성 의도·사업과 색인 대기·삭제된 문서의 대상 연결도 관리 정보로 조회한다.
검색용 허용 목록은 질문 API에서 별도로 계산한다.

| items 필드 | 의미 |
| --- | --- |
| id / intentKey / name | Spring 의도 ID / NLP 키 / 표시 이름 |
| businessScope | ALL / SELECTED |
| businesses | 지정 공개 사업의 id·name·active. 사업 ID 순 |
| target | type(QA / DOC / SCREEN)과 종류별 연결 값 |
| active | 의도 활성 상태 |
| exampleCount | 해당 의도의 등록 예시 수 |

대상은 QA면 qaId·qaKey, DOC면 documentId·documentTitle, SCREEN이면 path를 채운다. 다른 종류의 값은 null이다.

## 3. 의도별 예시

`GET /api/admin/nlp/intents/{intentId}/examples`

intentId는 목록에서 받은 Spring 의도 ID다. 응답은 intentId와 공통 페이지 구조를 사용한다.
items의 각 항목은 예시 id와 example(원문)을 포함한다.
기존 의도의 예시가 없으면 200·빈 목록이고, 의도 자체가 없으면 404다. 비활성 의도의 예시도 조회한다.

## 4. 지식 판 조회

`GET /api/admin/nlp/knowledge`

Spring 원본 지식의 revision과 updatedAt을 반환한다. 초기 판은 1이다.

```json
{"revision": 1, "updatedAt": "2026-11-11T00:00:00Z"}
```

NLP의 반영 판은 `/health`의 kb_revision으로 확인한다. 이 응답의 revision은 Spring DB 기준이다.
의도·초기 예시 등록 시 판을 1 증가시킨다. 시드 변경과 판 증가 연결·NLP 전달은 후속 구현이다.

## 5. 의도·초기 예시 등록

`POST /api/admin/nlp/intents`

```json
{
  "revision": 1,
  "intentKey": "annual_leave",
  "name": "연차 신청",
  "businessScope": "SELECTED",
  "businessIds": ["1"],
  "targetType": "SCREEN",
  "qaId": null,
  "documentId": null,
  "path": "/my-tasks",
  "active": true,
  "examples": ["연차는 어디서 신청하나요?"]
}
```

- revision은 지식 판 조회에서 받은 양수다. 판 충돌·intentKey 중복은 409이며 최신 목록과 판을 확인한 뒤 재요청한다.
- intentKey·name은 공백이 아닌 문자열이며 각각 최대 100·255자다. 키는 대소문자와 공백을 포함한 입력 그대로 비교·저장한다.
- businessScope은 ALL 또는 SELECTED다. businessIds는 필수 목록이며 ALL이면 비어 있어야 하고 SELECTED이면 중복 없는 활성 사업 ID가 하나 이상 필요하다.
- targetType은 QA·DOC·SCREEN 중 하나다. QA는 존재하는 qaId, DOC는 삭제되지 않은 documentId, SCREEN은 path만 채우고 나머지 연결 값은 null로 둔다. 문서 색인 준비 여부·Q&A 활성 상태와 의도 활성 상태는 별개다.
- path는 `/`로 시작하는 내부 경로다. `//` 시작·`://`·역슬래시·제어 문자는 허용하지 않는다. 공개 대상의 실제 접근 권한은 질문 API에서 별도로 검사한다.
- active와 examples는 필수다. examples는 빈 목록도 허용하며 각 원문은 공백이 아닌 최대 500자 문자열이다. 같은 의도 안의 동일 원문은 중복 등록할 수 없다.
- 모든 ID는 선행 0 없는 양수 문자열이며 DB ID 범위 안이어야 한다.

성공 시 201과 `{"id":"17","revision":2}`를 반환한다. 의도·공개 사업·예시·판 증가·감사는 함께 저장되며 실패하면 모두 롤백된다.

## 6. 오류

| HTTP | code | 조건 |
| --- | --- | --- |
| 400 | VALIDATION_ERROR | ID·페이지·등록 입력 및 연결 조건 오류 |
| 401 | UNAUTHENTICATED | 세션 없음·만료 |
| 403 | APPROVAL_REQUIRED / ACCOUNT_INACTIVE / ACCESS_DENIED | 계정 상태·관리자 역할 제한 |
| 404 | NOT_FOUND | 예시 조회의 의도 없음·등록 답변 대상 없음 |
| 409 | CONFLICT | 지식 판 충돌·의도 키 중복 |
| 500 | INTERNAL_ERROR | 서버 처리 오류 |

오류 응답 구조는 [공통 오류](errors.md)를 따른다.
