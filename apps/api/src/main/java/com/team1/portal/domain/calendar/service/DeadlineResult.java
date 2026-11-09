package com.team1.portal.domain.calendar.service;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

// 영업일 마감 계산 결과와 당시 보정 내역
public record DeadlineResult(
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        LocalDate rawDueDate, // 보정 전 계산일: 기준일 + 달력일 오프셋
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        LocalDate dueDate, // 최종 마감일, 보정 전 계산일보다 늦지 않음
        Set<ShiftReason> shiftReasons, // 날짜별 보정 사유의 합집합
        long shiftedDays, // 앞당긴 달력 일수, 영업일 수가 아님
        List<ShiftDetail> shiftDetails // 건너뛴 날짜·사유, 원래 계산일부터 역순이며 최종 마감일 제외
) {
    // 컬렉션을 불변 복사해 외부에서 계산 결과를 변경하지 못하도록 보존
    public DeadlineResult {
        shiftReasons = Set.copyOf(shiftReasons);
        shiftDetails = List.copyOf(shiftDetails);
    }
}
