package com.team1.portal.domain.calendar.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

public record UpdateHolidayRequest(
        @NotNull
        @PositiveOrZero
        Long version, // 현재 휴무 버전

        LocalDate date, // 새 휴무일, 생략 또는 null이면 유지

        @Size(min = 1, max = 100)
        String name // 새 이름, 생략 또는 null이면 유지
) {
    // 수정 이름은 앞뒤 공백을 제거한 값으로 검증한다.
    public UpdateHolidayRequest {
        if (name != null) {
            name = name.strip();
        }
    }
}
