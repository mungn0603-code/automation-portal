package com.team1.portal.global.seed;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SeedCsvReaderTest {
    // 공통 파서가 BOM·빈 줄·마지막 빈 선택값을 보존
    @Test
    void preservesEmptyOptionalCells() {
        var rows = SeedCsvReader.parse(List.of("\uFEFFa,b,c", "", " x ,y,"), "a,b,c");
        assertEquals(List.of(List.of("x", "y", "")), rows);
    }

    // 잘못된 헤더·열 수·따옴표 형식은 부분 입력 전에 거부
    @Test
    void rejectsUnsupportedInput() {
        for (var lines : List.of(
                List.of("wrong", "a,b"),
                List.of("a,b", "x"),
                List.of("a,b", "\"x\",y"),
                List.of("a,b")
        )) {
            assertThrows(IllegalArgumentException.class, () -> SeedCsvReader.parse(lines, "a,b"));
        }
    }

    // CSV로 옮겨도 기존 최소 계정·조직·영역 구성 유지
    @Test
    void csvKeepsMinimumLoginFixture() {
        LoginSeedCsv.validate();
        assertEquals(2, LoginSeedCsv.ORG_UNITS.size());
        assertEquals(1, LoginSeedCsv.AREAS.size());
        assertEquals(List.of(
                "admin01@example.com", "lead01@example.com", "viewer01@example.com",
                "user01@example.com", "user14@example.com", "new01@example.com"
        ), LoginSeedCsv.USERS.stream().map(LoginSeedCsv.UserData::email).toList());
    }

    // 누락된 리소스는 조용히 빈 목록으로 처리하지 않음
    @Test
    void missingResourceFails() {
        assertThrows(IllegalArgumentException.class, () -> SeedCsvReader.resource("missing.csv", "name"));
    }
}
