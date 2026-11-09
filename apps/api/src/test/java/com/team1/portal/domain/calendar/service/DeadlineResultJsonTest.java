package com.team1.portal.domain.calendar.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class DeadlineResultJsonTest {
    // Hibernate 기본 JSON 설정에서도 날짜가 배열이 아닌 ISO 문자열로 저장되는지 검증
    @Test
    void storesIsoDatesWithDefaultTimestampSetting() throws Exception {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var result = new BusinessDayCalculator().calculate(
                LocalDate.of(2026, 10, 5), 0,
                Set.of(LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 3))
        );
        var json = mapper.readTree(mapper.writeValueAsString(result));
        assertEquals("2026-10-05", json.get("rawDueDate").asText());
        assertEquals("2026-10-02", json.get("dueDate").asText());
        assertEquals("2026-10-05", json.get("shiftDetails").get(0).get("date").asText());
        assertEquals(2, json.get("shiftDetails").get(2).get("reasons").size());
    }

    // 저장한 JSON을 읽어도 날짜별 복수 사유와 계산 결과가 동일하게 복원
    @Test
    void roundTripsAdjustmentSnapshot() throws Exception {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var result = new BusinessDayCalculator().calculate(
                LocalDate.of(2026, 10, 3), 0, Set.of(LocalDate.of(2026, 10, 3))
        );
        assertEquals(result, mapper.readValue(mapper.writeValueAsString(result), DeadlineResult.class));
    }
}
