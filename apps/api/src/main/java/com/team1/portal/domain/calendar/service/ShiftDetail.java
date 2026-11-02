package com.team1.portal.domain.calendar.service;

import java.time.LocalDate;
import java.util.Set;

/**
 * 보정 중 건너뛴 날짜 한 건과 해당 날짜가 비영업일인 이유
 * 날짜를 함께 보존해야 "10/9 공휴일 때문에 당김"처럼 실제 근거를 표시할 수 있음
 * 같은 날 주말과 공휴일이 겹칠 수 있으므로 단일 사유 대신 집합으로 표현
 */
public record ShiftDetail(
        LocalDate date,
        Set<ShiftReason> reasons
) {
    public ShiftDetail {
        // 계산 중 사용한 가변 EnumSet을 결과로 노출하지 않음
        reasons = Set.copyOf(reasons);
    }
}
