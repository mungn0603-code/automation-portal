# 완료 업무 불일치 API

일정·템플릿 변경 후 완료 업무를 덮어쓰지 않고 저장한 불일치를 조회한다.
관리자 전체 이력 조회와 리더 범위 조회를 지원한다. 해결 처리는 후속 범위다.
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

## 리더 범위 조회

- `GET /api/task-issues?businessId=1`
- `GET /api/task-issues/{issueId}`

관리자·실제 리더·리더 화면 열람 전용 VIEWER가 사용할 수 있다. 담당자 역할만 가진 계정과 다른 화면의 VIEWER는 403이다.
필터·페이지·응답 구조는 관리자 경로와 같다. 목록 건수도 업무 조회 권한을 적용한 뒤 계산하며 상세는 같은 조건으로 검사한다.
활성 사업의 미보관 과정만 포함한다. 비활성 사업은 404, 존재하지만 범위 밖이거나 보관 과정의 불일치 상세는 403이다.

| 역할 | 조회 범위 |
| --- | --- |
| 조직 단위 리더 | 역할에 지정된 조직의 전체 영역 |
| 영역 리더 | 자기 소속 조직 전체 영역 및 다른 조직의 지정 영역 |
| 복수 리더 역할 | 각 조회 범위의 합집합, 불일치 중복 없음 |
| 리더 화면 VIEWER | 지정한 ALL·ORG_UNIT 열람 범위, 실제 리더 권한은 추가하지 않음 |

폐쇄 조직은 기존 업무 조회 정책에 따라 실제 리더·관리자는 조회하고 VIEWER는 제외한다.
조회 가능 여부는 현재 업무·역할 범위를 따르며 발견 당시 details는 그대로 반환한다. 영역 리더가 자기 조직의 다른 영역을 읽을 수 있어도 해결 권한이 생기는 것은 아니다.
관리자 전체 이력 경로는 기존처럼 비활성 사업·보관 과정을 포함하며 VIEWER에게 허용하지 않는다.
