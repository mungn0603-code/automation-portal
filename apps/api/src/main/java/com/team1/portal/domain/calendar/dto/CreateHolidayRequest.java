package com.team1.portal.domain.calendar.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;

public record CreateHolidayRequest(
        @NotNull
        LocalDate date, // 회사 휴무 날짜

        @NotBlank
        @Size(max = 100)
        String name // 휴무 표시 이름
) {
    // 표시 이름의 앞뒤 공백을 제거하고 길이 검증에 전달한다.
    public CreateHolidayRequest {
        if (name != null) {
            name = name.strip();
        }
    }
}
