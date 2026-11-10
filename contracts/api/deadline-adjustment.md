# 마감일 보정 결과와 프론트 표시 규칙

## 범위

할 일 목록·상세는 서버에 저장된 보정 결과를 반환한다. 프론트는 표시만 담당하며 영업일·당긴 일수를 재계산하지 않는다.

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
  rawDueDate: string | null;
  dueDate: string | null;
  shiftReasons: ShiftReason[] | null;
  shiftedDays: number;
  shiftDetails: { date: string; reasons: ShiftReason[] }[] | null;
};

function formatDeadlineAdjustment(value: DeadlineAdjustment): string | null {
  // 상시 업무·미보정·보정 상세가 없는 과거 업무는 안내를 만들지 않는다.
  if (!value.rawDueDate || !value.dueDate || value.shiftedDays === 0
      || value.shiftReasons === null || value.shiftDetails === null) return null;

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

// task는 할 일 상세 응답의 task 객체다. 반환값이 null이면 보정 안내를 숨긴다.
const adjustmentText = formatDeadlineAdjustment(task);
// 위 R03 응답: 원래 10/5(월), 주말 및 10/3(토)·10/5(월) 공휴일을 피해 10/2(금)로 당김
```


날짜는 시각 없는 업무 날짜다. 사용자 시간대로 날짜가 바뀌지 않게 포맷하고 연도를 넘겨 보정하면 양쪽 연도를 표시한다.
공휴일명은 제공하지 않으므로 이름을 추정하지 않는다.

## 저장값이 없는 경우

- 회사 휴무일도 HOLIDAY로 반환하며 별도 이름·종류는 제공하지 않는다.
- 과거 일반 업무에 보정 상세가 없으면 shiftReasons/shiftDetails=null이다. 미보정의 []와 구분하고 현재 휴일로 추정하지 않는다.
- ALWAYS는 rawDueDate/dueDate=null, shiftReasons/shiftDetails=[], shiftedDays=0이다.
- 완료 당시 보정 결과는 현재 휴일로 덮어쓰지 않는다.
