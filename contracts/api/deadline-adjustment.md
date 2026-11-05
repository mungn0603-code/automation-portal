# 마감일 보정 결과와 프론트 표시 규칙

## 범위

레퍼런스 HTML의 목록(S05)과 할 일 상세(S06) 표시를 위한 연동 초안입니다.
레퍼런스 상세 예시는 `원래 10/11(일), 10/9 공휴일이라 10/8로 당김`입니다.

현재 Java 계산 결과와 과정 등록 시 결과 저장을 구현했습니다. 할 일 목록·상세 조회는 저장된 보정 결과를 응답으로 제공합니다.
아래 JSON은 할 일 조회 응답의 보정 필드입니다. 별도 계산 API를 만들거나
프론트에서 영업일 계산을 구현할 필요는 없습니다.

## 필드와 예시

| 필드           | 의미                                                                              |
| -------------- | --------------------------------------------------------------------------------- |
| `rawDueDate`   | 보정 전 계산일. 기준일 + 달력일 오프셋, `YYYY-MM-DD`                              |
| `dueDate`      | 이전 영업일로 당긴 최종 마감일, `YYYY-MM-DD`                                      |
| `shiftReasons` | 전체 보정 사유의 중복 없는 요약. 배열 순서는 의미 없음                            |
| `shiftedDays`  | 앞당긴 달력 일수. 영업일 수가 아니며, 겹친 사유를 중복 계산하지 않음              |
| `shiftDetails` | 실제로 건너뛴 날짜별 사유. `rawDueDate`부터 하루씩 역순이며 최종 `dueDate`는 제외 |

사유 코드는 `WEEKEND`(토·일요일), `HOLIDAY`(공휴일·회사 휴무일)입니다.

R03 예시:

```json
{
  "rawDueDate": "2026-10-05",
  "dueDate": "2026-10-02",
  "shiftReasons": ["WEEKEND", "HOLIDAY"],
  "shiftedDays": 3,
  "shiftDetails": [
    { "date": "2026-10-05", "reasons": ["HOLIDAY"] },
    { "date": "2026-10-04", "reasons": ["WEEKEND"] },
    { "date": "2026-10-03", "reasons": ["WEEKEND", "HOLIDAY"] }
  ]
}
```

보정이 없으면 두 날짜가 같고 `shiftReasons=[]`, `shiftedDays=0`, `shiftDetails=[]`입니다.
R05처럼 토요일과 공휴일이 겹치면 상세 한 건에 두 사유를 기록하며 당긴 일수는 1입니다.

## 프론트 구현 안내

### 목록

- 최종 마감일·D-day 표시는 `dueDate`를 기준으로 합니다.
- 보정이 있을 때 레퍼런스처럼 `↤ 10/5`로 원래 날짜를 보조 표시합니다.
- 툴팁이나 상세 화면에서 아래 설명을 제공합니다. 모바일에서도 클릭·탭으로 확인 가능하게 합니다.
- 보정이 없으면 보정 안내를 숨깁니다.

### 상세

원래 날짜·요일, 구체적인 공휴일 날짜, 최종 마감일을 표시합니다.
요일은 `date`를 포맷해서 표시하고, 공휴일 여부는 서버가 준 `reasons`만 사용합니다.

R03 표시 예:

> 원래 10/5(월), 주말 및 10/3(토)·10/5(월) 공휴일을 피해 10/2(금)로 당김

공휴일이 없으면 `원래 12/6(일), 주말을 피해 12/4(금)로 당김`처럼 표시합니다.
공휴일만 있으면 주말 문구를 생략합니다. 길어지면 설명은 요약하고 날짜별 상세 목록을 제공해도 되지만, 원래 날짜와 사유를 사용자가 확인할 수 있어야 합니다.

프론트 타입과 포맷 함수 예시:

```ts
type ShiftReason = "WEEKEND" | "HOLIDAY";
type DeadlineAdjustment = {
  rawDueDate: string;
  dueDate: string;
  shiftReasons: ShiftReason[];
  shiftedDays: number;
  shiftDetails: { date: string; reasons: ShiftReason[] }[];
};

function formatDeadlineAdjustment(value: DeadlineAdjustment): string | null {
  if (value.shiftedDays === 0) return null;

  const showYear = value.rawDueDate.slice(0, 4) !== value.dueDate.slice(0, 4);
  const formatDate = (iso: string) => {
    const [year, month, day] = iso.split("-").map(Number);
    // 날짜만 있는 값을 포맷하기 위한 고정 시간대. 사용자 시간대로 날짜가 바뀌지 않게 함.
    const weekday = new Intl.DateTimeFormat("ko-KR", {
      weekday: "short",
      timeZone: "UTC",
    }).format(new Date(`${iso}T00:00:00Z`));
    return `${showYear ? `${year}/` : ""}${month}/${day}(${weekday})`;
  };

  const causes: string[] = [];
  if (value.shiftReasons.includes("WEEKEND")) causes.push("주말");
  const holidays = value.shiftDetails
    .filter((detail) => detail.reasons.includes("HOLIDAY"))
    .map((detail) => detail.date)
    .sort(); // 날짜 오름차순으로 설명
  if (holidays.length) {
    causes.push(`${holidays.map(formatDate).join("·")} 공휴일`);
  }

  return `원래 ${formatDate(value.rawDueDate)}, ${causes.join(" 및 ")}을 피해 ${formatDate(value.dueDate)}로 당김`;
}
```

날짜는 시각이 없는 업무 날짜입니다. 연도를 넘겨 당길 때는 양쪽 연도를 표시합니다.
프론트는 표시만 담당하고 공휴일 조회·마감 보정·당긴 일수를 재계산하지 않습니다.
현재는 공휴일명 없이 날짜와 종류만 제공하므로 특정 휴일 이름을 추정해 표시하지 않습니다.

## 백엔드 후속 연결

현재 `Set<LocalDate>` 입력에는 휴일 이름·종류가 없으므로 회사 휴무일도 `HOLIDAY`로
반환합니다. 별도 구분이 필요하면 입력 모델과 사유 코드를 함께 확장합니다.

기존 V1의 `tasks.shift_reason`은 문자열 컬럼으로 유지합니다. 신규 생성은 요약 코드를 쉼표로 연결해 저장하고, V4의 `tasks.deadline_adjustment` JSONB에 `DeadlineResult` 전체를 보존합니다. 상시 업무는 보정 결과도 null입니다.
V4 적용 전 행은 당시 상세를 복원할 수 없어 null로 유지합니다. 날짜별 상세를 현재 공휴일로 추정해 채우지 않습니다. 할 일 조회는 이 저장값을 응답으로 매핑합니다. 과거 일반 업무에 상세가 없으면 shiftReasons/shiftDetails=null로 반환하며, 빈 배열로 미보정을 의미하게 만들지 않습니다. V4의 실제 DB 적용·저장 검증은 별도 통합 시험으로 확인합니다.
과거 완료 작업의 보정 내역은 현재 공휴일 목록으로 재구성하지 않고 당시 결과를 보존해야 합니다.
