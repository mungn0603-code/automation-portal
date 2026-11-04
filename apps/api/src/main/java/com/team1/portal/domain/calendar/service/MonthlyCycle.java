package com.team1.portal.domain.calendar.service;

import java.time.LocalDate;
import java.util.Objects;

// 시작일과 종료일을 모두 포함하는 월 주기
public record MonthlyCycle(LocalDate startDate, LocalDate endDate) {
    public MonthlyCycle {
        // Objects.requireNonNull : 값이 null인지 확인하고, null이면 예외 발생
        Objects.requireNonNull(startDate, "주기 시작일은 필수");
        Objects.requireNonNull(endDate, "주기 종료일은 필수");
        if (endDate.isBefore(startDate)) {
            throw new IllegalArgumentException("주기 종료일은 시작일보다 빠를 수 없음");
        }
    }
}
