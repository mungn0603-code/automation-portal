# 관리자 감사 기록

`GET /api/admin/audit-logs`

활성 관리자 세션으로 저장된 시스템·관리 변경 감사를 조회한다. 성공 응답은 200이며 `Cache-Control: no-store`를 반환한다.

| 필터 | 설명 |
| --- | --- |
| `action` | 행위 코드와 정확히 일치하는 기록. 예를 들어 `COURSE_UPDATE` |
| `targetType` | 대상 종류와 정확히 일치하는 기록. 예를 들어 `COURSE` |
| `targetId` | 양의 대상 ID. 지정할 때 `targetType`도 필요 |
| `from` | 시작 시각 포함. 예를 들어 `2026-11-20T00:00:00Z` |
| `to` | 종료 시각 제외. 두 시각을 지정하면 `from < to` |
| `page`, `size` | 기본 0/20, 페이지 크기 1~100 |

생략한 필터는 적용하지 않는다. 필터가 맞는 기록을 생성 시각과 ID 내림차순으로 정렬한다. 응답은 `items`, `page`, `size`, `totalElements`, `totalPages`로 구성한다. 각 항목에는 문자열 `id`, `actorId`, `targetId`와 `action`, `targetType`, `createdAt`이 포함된다. 시스템이 수행한 기록의 `actorId`는 null이다. 변경 전후 JSON과 사용자 이름·이메일, 업무 메모는 제공하지 않는다.

입력 오류는 400, 세션이 없으면 401, 관리자 권한이나 활성 상태 조건을 충족하지 못하면 403이다. 오류 형식은 [공통 오류 규약](errors.md)을 따른다. 할 일 완료·확인·취소는 [할 일 이력 API](tasks.md)에서 조회할 수 있다.
