package com.team1.portal.acceptance.custom.calendar;

import com.team1.portal.domain.calendar.service.MonthlyCycle;
import com.team1.portal.domain.calendar.service.MonthlyCycleCalculator;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CustomMonthlyCycleCalculatorTest {

    private final MonthlyCycleCalculator calculator = new MonthlyCycleCalculator();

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

    // 문자열 날짜를 월 주기 계산 입력으로 변환
    private List<MonthlyCycle> calculate(String start, String end) {
        return calculator.calculate(LocalDate.parse(start), LocalDate.parse(end));
    }

    // 기대하는 월 주기의 시작일·종료일 구성
    private MonthlyCycle cycle(String start, String end) {
        return new MonthlyCycle(LocalDate.parse(start), LocalDate.parse(end));
    }
}
