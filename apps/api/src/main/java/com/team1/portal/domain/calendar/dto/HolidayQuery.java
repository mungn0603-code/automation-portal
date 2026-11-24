package com.team1.portal.domain.calendar.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;

public record HolidayQuery(
        @NotNull
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        LocalDate from, // 조회 시작일, 포함

        @NotNull
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
        LocalDate to, // 조회 종료일, 포함

        @Min(0)
        Integer page, // 기본 0

        @Min(1)
        @Max(100)
        Integer size // 기본 20
) {
    // 생략된 페이지 값을 기본값으로 채운다.
    public HolidayQuery {
        page = page == null ? 0 : page;
        size = size == null ? 20 : size;
    }
}
