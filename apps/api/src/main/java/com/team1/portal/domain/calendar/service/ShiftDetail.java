package com.team1.portal.domain.calendar.service;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDate;
import java.util.Set;

// 마감 보정 중 건너뛴 날짜와 해당 날짜의 비영업일 사유
public record ShiftDetail(
        @JsonFormat(shape = JsonFormat.Shape.STRING)
        LocalDate date, // 건너뛴 날짜, 최종 영업일은 제외
        Set<ShiftReason> reasons // 주말·공휴일이 겹치면 두 사유를 함께 보존
) {
    // 계산 중 사용한 가변 사유 집합을 불변 복사해 보존
    public ShiftDetail {
        reasons = Set.copyOf(reasons);
    }
}
