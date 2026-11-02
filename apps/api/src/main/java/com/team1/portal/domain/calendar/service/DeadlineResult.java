package com.team1.portal.domain.calendar.service;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * 영업일 계산의 결과 값
 *
 * record로 결과의 구성 요소와 값 비교를 명시하고, setter 없이 전달
 * 요약 사유와 당긴 일수는 목록 표시용
 *
 * @param rawDueDate 보정 전 계산일(기준일에 달력일 오프셋을 더한 날짜)
 * @param dueDate 최종 마감일(계산기가 반환하는 값은 rawDueDate보다 늦지 않음)
 * @param shiftReasons 전체 상세 사유의 합집합
 * @param shiftedDays 두 날짜 사이의 달력 일수
 * @param shiftDetails 건너뛴 날의 날짜·사유. 원래 계산일부터 역순이며 최종 영업일은 제외
 */
public record DeadlineResult(
        LocalDate rawDueDate,
        LocalDate dueDate,
        Set<ShiftReason> shiftReasons,
        long shiftedDays,
        List<ShiftDetail> shiftDetails
) {
    /**
     * 방어적 복사로 호출자가 원본 컬렉션이나 접근자로 결과를 변경하지 못하게 함
     * 각 상세 원소도 불변 record이므로 내부 사유까지 변경되지 않음
     */
    public DeadlineResult {

        shiftReasons = Set.copyOf(shiftReasons);
        shiftDetails = List.copyOf(shiftDetails);
    }
}
