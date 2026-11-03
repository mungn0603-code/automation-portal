package com.team1.portal.domain.calendar.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MonthlyCycleCalculatorTest {
    private final MonthlyCycleCalculator calculator = new MonthlyCycleCalculator();
    private final BusinessDayCalculator businessDayCalculator = new BusinessDayCalculator();

    // M01: 같은 날짜 전날까지 나누고 마지막 주기는 과정 종료일까지 유지
    // | M01 | 2026-10-22 ~ 2027-01-15 | 10/22~11/21, 11/22~12/21, 12/22~1/15 |
    @Test
    void M01_regular_monthly_cycles() {
        assertEquals(List.of(
                cycle("2026-10-22", "2026-11-21"),
                cycle("2026-11-22", "2026-12-21"),
                cycle("2026-12-22", "2027-01-15")
        ), calculate("2026-10-22", "2027-01-15"));
    }

    // M02·T006: 평년 1월 31일 시작은 2월 말일까지 포함하고 다음 주기는 3월 1일부터 생성
    // | M02 | 2027-01-31 ~ 2027-05-15 | 1/31~2/28, 3/1~3/31, 4/1~4/30, 5/1~5/15 |
    // 1월 31일 시작, 평년 - 1/31~2/28, 3/1~3/31 순서로 이어짐 (3/1~3/30 아님)
    @Test
    void M02_T006_january_31_in_common_year() {
        assertEquals(List.of(
                cycle("2027-01-31", "2027-02-28"),
                cycle("2027-03-01", "2027-03-31"),
                cycle("2027-04-01", "2027-04-30"),
                cycle("2027-05-01", "2027-05-15")
        ), calculate("2027-01-31", "2027-05-15"));
    }

    // M03: 윤년 1월 30일 시작은 2월 29일까지 포함
    // | M03 | 2028-01-30 ~ 2028-04-10 (윤년) | 1/30~2/29, 3/1~3/31, 4/1~4/10 |
    @Test
    void M03_january_30_in_leap_year() {
        assertEquals(List.of(
                cycle("2028-01-30", "2028-02-29"),
                cycle("2028-03-01", "2028-03-31"),
                cycle("2028-04-01", "2028-04-10")
        ), calculate("2028-01-30", "2028-04-10"));
    }

    // M04: 해가 바뀌어도 주기 시작일을 이어서 계산
    // | M04 | 2026-12-15 ~ 2027-02-20 (해 넘김) | 12/15~1/14, 1/15~2/14, 2/15~2/20 |
    @Test
    void M04_cycles_cross_year() {
        assertEquals(List.of(
                cycle("2026-12-15", "2027-01-14"),
                cycle("2027-01-15", "2027-02-14"),
                cycle("2027-02-15", "2027-02-20")
        ), calculate("2026-12-15", "2027-02-20"));
    }

    // M05: 주기 종료일은 토요일 그대로 두고 할 일 마감만 전 영업일로 보정
    // | M05 | M01 첫 주기 종료일 + 오프셋 0 | 주기 종료일은 11/21 그대로, 그 주기 할 일 마감은 11/20 (토요일 당김) |
    @Test
    void M05_shift_deadline_without_changing_cycle() {
        MonthlyCycle first = calculate("2026-10-22", "2027-01-15").getFirst();
        DeadlineResult result = businessDayCalculator.calculate(first.endDate(), 0, Set.of());

        assertEquals(LocalDate.parse("2026-11-21"), first.endDate());
        assertEquals(LocalDate.parse("2026-11-21"), result.rawDueDate());
        assertEquals(LocalDate.parse("2026-11-20"), result.dueDate());
        assertEquals(Set.of(ShiftReason.WEEKEND), result.shiftReasons());
    }

    // T007: 한 달보다 짧은 과정은 과정 기간 전체를 주기 하나로 반환
    // 과정 기간이 1개월보다 짧음 - 주기 1개 (시작일 ~ 종료일)
    @Test
    void T007_course_shorter_than_one_month() {
        assertEquals(List.of(cycle("2027-01-20", "2027-02-05")),
                calculate("2027-01-20", "2027-02-05"));
    }

    // T008: 시작일과 종료일이 같으면 하루짜리 주기 하나 생성
    // 과정 시작일과 종료일이 같은 날 - 주기 1개, 하루짜리
    @Test
    void T008_single_day_course() {
        assertEquals(List.of(cycle("2027-01-31", "2027-01-31")),
                calculate("2027-01-31", "2027-01-31"));
    }

    // T009: 8월 31일 시작은 9월 말일까지 포함한 뒤 10월 1일부터 연결
    // 8월 31일 시작 - 8/31~9/30, 10/1~10/31 순서로 이어짐
    @Test
    void T009_august_31_start() {
        assertEquals(List.of(
                cycle("2027-08-31", "2027-09-30"),
                cycle("2027-10-01", "2027-10-31")
        ), calculate("2027-08-31", "2027-10-31"));
    }

    // T040: 마지막 주기의 할 일 마감은 과정 종료일 뒤 날짜도 유지
    // 2027-01-31 ~ 2027-03-31 과정, "월 주기 종료일 + 7일" 템플릿 - 마지막 주기 할 일 생성, 마감 2027-04-07
    @Test
    void T040_deadline_after_course_end() {
        MonthlyCycle last = calculate("2027-01-31", "2027-03-31").getLast();
        DeadlineResult result = businessDayCalculator.calculate(last.endDate(), 7, Set.of());

        assertEquals(cycle("2027-03-01", "2027-03-31"), last);
        assertEquals(LocalDate.parse("2027-04-07"), result.rawDueDate());
        assertEquals(LocalDate.parse("2027-04-07"), result.dueDate());
    }

    // T041: 종료일 뒤 주말 마감도 기존 영업일 규칙으로 보정
    // 마지막 주기마감이 종료일 뒤 주말에 걸림 - 생성하고 전 영업일로 당
    @Test
    void T041_weekend_deadline_after_course_end() {
        MonthlyCycle last = calculate("2027-01-31", "2027-03-31").getLast();
        DeadlineResult result = businessDayCalculator.calculate(last.endDate(), 3, Set.of());

        assertEquals(LocalDate.parse("2027-04-03"), result.rawDueDate());
        assertEquals(LocalDate.parse("2027-04-02"), result.dueDate());
        assertEquals(Set.of(ShiftReason.WEEKEND), result.shiftReasons());
    }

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

    private List<MonthlyCycle> calculate(String start, String end) {
        return calculator.calculate(LocalDate.parse(start), LocalDate.parse(end));
    }

    private MonthlyCycle cycle(String start, String end) {
        return new MonthlyCycle(LocalDate.parse(start), LocalDate.parse(end));
    }
}
