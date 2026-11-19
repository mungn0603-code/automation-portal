# 완료 업무 불일치 API

일정·템플릿 변경 후 완료 업무를 덮어쓰지 않고 저장한 불일치를 조회한다.
현재는 활성 관리자 전용 목록·상세를 지원한다. 리더 범위 조회와 해결 처리는 후속 범위다.
세션 인증이 필요하며 응답은 Cache-Control: no-store다.

## 목록

`GET /api/admin/task-issues?businessId=1`

| 입력 | 조건 |
| --- | --- |
| businessId | 필수 양의 정수 ID, 비활성 사업 이력도 허용 |
| courseId | 선택, 해당 사업의 특정 과정만 조회 |
| issueType | 선택, SCHEDULE_MISMATCH 또는 TEMPLATE_MISMATCH |
| state | OPEN(기본)·RESOLVED·ALL |
| page / size | 기본 0/20, page≥0·size 1~100 |

필터 적용 후 발견 시각·ID 내림차순으로 반환한다. 보관 과정·완료 취소·대체 이후에도 저장 기록을 자동 숨기거나 해결 처리하지 않는다.
존재하는 사업에 조건에 맞는 기록이 없으면 200과 빈 items다. 다른 사업의 courseId는 빈 목록이며 해당 사업의 기록을 노출하지 않는다.

```json
{
  "items": [{
    "id": "7", "taskId": "9", "businessId": "1", "courseId": "3",
    "courseName": "예시 과정", "areaId": "2", "title": "완료 당시 업무",
    "issueType": "SCHEDULE_MISMATCH",
    "detectedScheduleRevision": 2, "detectedTemplateRevision": 1,
    "createdAt": "2026-11-19T00:00:00Z",
    "resolvedAt": null, "resolvedBy": null, "resolutionNote": null
  }],
  "page": 0, "size": 20, "totalElements": 1, "totalPages": 1
}
```

업무 제목은 저장 업무의 스냅샷이며 과정 이름은 현재 이름이다. resolvedBy는 기록된 해결 사용자 ID, 나머지 해결 정보는 미해결이면 null이다.

## 상세

`GET /api/admin/task-issues/{issueId}`

200으로 `{ "issue": 목록과 같은 정보, "details": { "before": 발견 당시 원래 완료 값, "expected": 당시 예상 발생분 배열 } }`을 반환한다.
expected는 대응 발생분이 없으면 빈 배열이다. details는 발견 당시 저장 원문이며 조회 시 현재 규칙으로 재계산하지 않는다.
목록·상세 조회는 완료 상태·업무 버전·발견/해결 기록을 바꾸지 않는다.

## 오류

- 400 VALIDATION_ERROR: 누락·잘못된 ID/필터/페이지 또는 Long·페이지 오프셋 범위 초과
- 401 UNAUTHENTICATED: 로그인 필요
- 403: 승인 대기·비활성 계정 또는 관리자 외 역할(관리자 화면 VIEWER 포함)
- 404 NOT_FOUND: 없는 사업 또는 없는 불일치 상세
