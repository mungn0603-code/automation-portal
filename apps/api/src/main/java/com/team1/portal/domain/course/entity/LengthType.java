package com.team1.portal.domain.course.entity;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

public enum LengthType {
    LONG,
    SHORT;

    // 시작·종료일을 포함한 달력 일수로 180일 경계를 판정
    public static LengthType from(LocalDate startDate, LocalDate endDate) {
        Objects.requireNonNull(startDate, "시작일은 필수입니다.");
        Objects.requireNonNull(endDate, "종료일은 필수입니다.");
        if (endDate.isBefore(startDate)) {
            throw new IllegalArgumentException("종료일은 시작일보다 빠를 수 없습니다.");
        }
        return ChronoUnit.DAYS.between(startDate, endDate) + 1 >= 180 ? LONG : SHORT;
    }
}
