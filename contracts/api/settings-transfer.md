# 설정 내보내기와 가져오기

## 설정 내보내기

`GET /api/admin/export?kind=lists`

활성 관리자 세션으로 JSON 파일을 내려받는다. 성공 응답은 200이며 `Content-Disposition: attachment`와 `Cache-Control: no-store`를 사용한다. 서버 데이터는 변경하지 않는다.

| kind | 파일 | data |
| --- | --- | --- |
| `lists` | `portal-lists.json` | 사업 `businesses`, 영역 `areas`, 조직 단위 `orgUnits` 객체 |
| `templates` | `portal-templates.json` | 할 일 템플릿 배열 |
| `settings` | `portal-settings.json` | 질문 기록 보관 설정 객체 |
| `intents` | `portal-intents.json` | 의도와 예시 질문 배열 |
| `qa` | `portal-qa.json` | Q&A 배열 |

파일은 `schemaVersion`, `kind`, `data`로 구성한다. 현재 파일 버전은 1이다.

```json
{
  "schemaVersion": 1,
  "kind": "lists",
  "data": {
    "businesses": [{"name": "사업 1", "sortOrder": 0, "isActive": true}],
    "areas": [{"code": "AREA1", "name": "영역 1", "sortOrder": 0, "isActive": true, "allowCrossAreaView": false}],
    "orgUnits": [{"name": "조직 단위 1", "sortOrder": 0, "isActive": true, "isClosed": false}]
  }
}
```

비활성 사업·영역·조직·템플릿도 포함한다. 목록 항목은 표시 순서와 ID 순으로 정렬하고, 템플릿은 사업 이름과 템플릿 키 순으로 정렬한다. 파일에서 사업과 조직은 이름, 영역은 코드, 템플릿은 사업 이름과 템플릿 키로 식별한다. 환경별 DB ID·엔티티 버전·업무 이력은 파일에 포함하지 않는다.

템플릿에는 `businessName`, `areaCode`, `templateKey`, 제목·단계, 기준 종류·오프셋, 수행 주체·관련 시스템·표시 문구, 확인 필요 여부·표시 순서·활성 여부를 담는다. 태그는 `tagNames`에 사업 내 이름으로, 문서는 `documentTitles`에 삭제되지 않은 문서의 제목으로 담는다. 태그 자체와 문서 본문은 파일에 포함하지 않는다.

`kind`가 없거나 지원 범위 밖이면 400, 로그인 세션이 없으면 401, 관리자 권한 또는 계정 상태 조건을 충족하지 못하면 403이다. 오류 형식은 [공통 오류 규약](errors.md)을 따른다.

### 설정값·의도·Q&A

- `settings`의 `questionRetentionDays`는 질문 기록 보관 일수다. `null`은 자동 삭제 안 함을 뜻한다.
- `intents`는 `intentKey` 순으로 정렬한다. 이름·활성 여부·공개 범위와 등록 순서의 `exampleQuestions`를 담는다. `targetType`에 따라 Q&A는 `qaKey`, 문서는 `document`, 화면은 `screenPath`로 기록한다.
- `qa`는 `qaKey` 순으로 정렬한다. 등록된 질문·답변, 활성 여부, 공개 범위, `sourceDocument`와 `sourcePage`를 담는다.
- 의도와 Q&A의 공개 범위는 `businessScope`와 `businessNames`로 표현한다. `ALL`은 빈 사업 이름 배열을 사용한다. 문서 참조는 `title`과 `isDeleted`를 포함한다. 같은 제목으로 다시 등록한 문서와 원래 삭제된 문서를 구분하기 위해 삭제 여부도 보존한다.

설정 파일에는 저장된 사용자 질문 기록, 응답 로그, 운영 환경변수와 비밀값을 포함하지 않는다.

## 설정 가져오기 미리보기

`POST /api/admin/import?kind=templates&dryRun=true`

활성 관리자가 허용된 Origin에서 `multipart/form-data`의 `file`로 JSON 파일을 첨부한다. 요청의 `kind`와 파일의 `kind`는 같아야 한다. 파일은 최대 10MiB, 배열이나 목록을 합쳐 최대 10,000개 항목이다.

성공 응답은 200과 `schemaVersion`, `kind`, `itemCount`다. 예를 들어 템플릿 2개가 검증되면 `{"schemaVersion":1,"kind":"templates","itemCount":2}`를 반환한다. 설정값 파일은 한 항목으로 센다. 미리보기는 파일을 보관하거나 설정을 적용하지 않는다.

- 누락·미지원 필드, 지원하지 않는 버전, 중복 키, 마감 규칙과 공개 범위 위반은 400이다. 오류의 `fieldErrors`는 문제가 발견된 필드나 항목을 가리킨다.
- 템플릿은 대상 환경의 사업·영역·태그와 해당 사업에서 읽을 수 있는 문서가 필요하다. 의도·Q&A도 연결할 사업과 답변 대상 또는 출처 자료가 있어야 한다. 삭제된 문서 참조는 같은 이름의 새 문서로 자동 연결하지 않는다.
- `dryRun`에는 `true` 또는 `false`를 명시해야 한다. 누락하거나 다른 값을 입력하면 400이다.

## 설정 가져오기 적용

`POST /api/admin/import?kind=lists&dryRun=false`

미리보기와 같은 파일을 다시 첨부한다. 내보내기에서 지원하는 다섯 종류 모두 적용할 수 있다. 연결할 목록·문서와 Q&A를 먼저 대상 환경에 준비한다.

서버는 파일을 다시 검증하고 한 트랜잭션에서 적용한다. 목록은 사업 이름·영역 코드·조직 이름으로 찾아 새 항목을 추가하거나 기존 항목의 설정을 변경한다. 파일에 없는 항목은 유지한다. 같은 값의 재적용은 기존 ID와 버전을 유지한다. 영역 코드와 조직 폐쇄 여부도 파일의 값을 반영한다. `settings`는 질문 기록 보관 일수를 적용한다.

템플릿은 사업 이름과 템플릿 키로 일치하는 항목을 찾고, 영역 코드·태그명·문서 제목을 대상 환경의 참조로 연결한다. 새 템플릿은 파일의 활성 상태로 등록하며 다음 과정 생성부터 사용한다. 기존 템플릿이 바뀌면 일반 수정과 같은 규칙으로 미완료 업무를 재계산하고 완료 기록을 보존한다. 미등록 태그·문서는 먼저 대상 환경에 등록해야 한다.

의도와 Q&A는 각각 `intentKey`, `qaKey`로 일치하는 항목을 갱신한다. 같은 파일을 다시 적용해 변경사항이 없으면 지식 판을 유지한다. 의도의 예시 질문은 파일 순서를 따르며, 기존 순서에서 유지할 수 있는 항목의 ID는 보존한다. 실제 변경은 감사와 함께 저장되고, NLP 동기화는 저장이 성공한 뒤 진행된다.

성공 응답은 200과 `kind`, `itemCount`다. `itemCount`는 값이 같은 항목을 포함한 파일 항목 수다. 이름 충돌·동시 변경은 409로 응답하며, 적용 중 하나라도 실패하면 해당 파일의 변경과 감사 기록을 모두 롤백한다.
