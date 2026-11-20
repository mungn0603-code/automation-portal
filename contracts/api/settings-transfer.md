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
- 적용 API는 구현 예정이다. `dryRun=true`가 없는 요청은 400이다.
