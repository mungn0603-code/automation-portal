package com.team1.portal.domain.calendar.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SpecialDayClientTest {
    private static final YearMonth MONTH = YearMonth.of(2026, 10);

    // 같은 날짜의 휴일은 이름을 합쳐 한 행으로 만들고 휴일이 아닌 항목은 제외한다.
    @Test
    void parsesHolidaysByDate() {
        byte[] body = reply("00", 3, """
                <item><locdate>20261003</locdate><dateName>개천절</dateName><isHoliday>Y</isHoliday></item>
                <item><locdate>20261003</locdate><dateName>추가 휴일</dateName><isHoliday>Y</isHoliday></item>
                <item><locdate>20261004</locdate><dateName>기념일</dateName><isHoliday>N</isHoliday></item>
                """);

        assertThat(SpecialDayClient.parse(body, MONTH)).containsOnlyKeys(LocalDate.of(2026, 10, 3));
        assertThat(SpecialDayClient.parse(body, MONTH).get(LocalDate.of(2026, 10, 3)))
                .isEqualTo("개천절 / 추가 휴일");
    }

    // 정상적인 공휴일 없는 달은 비어 있는 월 결과로 처리한다.
    @Test
    void acceptsEmptySuccessfulMonth() {
        assertThat(SpecialDayClient.parse(reply("00", 0, ""), MONTH)).isEmpty();
    }

    // 오류 응답과 일부 항목만 담긴 응답은 저장 가능한 월 결과로 처리하지 않는다.
    @ParameterizedTest
    @CsvSource({"30,0", "00,1", "00,101"})
    void rejectsFailedOrIncompleteResponse(String resultCode, int total) {
        assertThatThrownBy(() -> SpecialDayClient.parse(reply(resultCode, total, ""), MONTH))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("특일 API에서 완전한 월별 공휴일 응답을 받지 못했습니다.");
    }

    // 테스트용 공공데이터 응답을 XML 바이트로 구성한다.
    private byte[] reply(String resultCode, int total, String rows) {
        return """
                <response>
                  <header><resultCode>%s</resultCode></header>
                  <body><totalCount>%d</totalCount><items>%s</items></body>
                </response>
                """.formatted(resultCode, total, rows).getBytes(StandardCharsets.UTF_8);
    }
}
