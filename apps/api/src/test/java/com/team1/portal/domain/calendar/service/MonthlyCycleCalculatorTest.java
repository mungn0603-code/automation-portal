package com.team1.portal.domain.calendar.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MonthlyCycleCalculatorTest {

    private final MonthlyCycleCalculator calculator = new MonthlyCycleCalculator();

    // 다음 달에 같은 날짜가 있으면 그 날짜의 전날까지만 포함
    @Test
    void january_28_ends_first_cycle_on_february_27() {
        assertEquals(List.of(
                cycle("2027-01-28", "2027-02-27"),
                cycle("2027-02-28", "2027-03-15")
        ), calculate("2027-01-28", "2027-03-15"));
    }

    // 과정이 주기 경계에서 끝나면 다음 주기를 추가하지 않음
    @Test
    void end_on_cycle_boundary() {
        assertEquals(List.of(cycle("2026-10-22", "2026-11-21")),
                calculate("2026-10-22", "2026-11-21"));
    }

    // 종료일이 시작일보다 빠른 과정은 계산 거부
    @Test
    void reject_reversed_dates() {
        assertThrows(IllegalArgumentException.class,
                () -> calculate("2027-03-02", "2027-03-01"));
    }

    // 문자열 날짜를 월 주기 계산 입력으로 변환
    private List<MonthlyCycle> calculate(String start, String end) {
        return calculator.calculate(LocalDate.parse(start), LocalDate.parse(end));
    }

    // 기대하는 월 주기의 시작일·종료일 구성
    private MonthlyCycle cycle(String start, String end) {
        return new MonthlyCycle(LocalDate.parse(start), LocalDate.parse(end));
    }
}
