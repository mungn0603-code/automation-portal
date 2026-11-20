# 설정 내보내기와 가져오기

## 설정 내보내기

`GET /api/admin/export?kind=lists`

활성 관리자 세션으로 JSON 파일을 내려받는다. 성공 응답은 200이며 `Content-Disposition: attachment`와 `Cache-Control: no-store`를 사용한다. 서버 데이터는 변경하지 않는다.

| kind | 파일 | data |
| --- | --- | --- |
| `lists` | `portal-lists.json` | 사업 `businesses`, 영역 `areas`, 조직 단위 `orgUnits` 객체 |
| `templates` | `portal-templates.json` | 할 일 템플릿 배열 |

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

`settings`, `intents`, `qa` 내보내기와 파일 가져오기는 구현 예정이다.
