package com.team1.portal.domain.calendar.dto;

import com.team1.portal.domain.calendar.entity.Holiday;
import com.team1.portal.domain.calendar.entity.HolidaySource;

import java.time.LocalDate;
import java.util.List;

public record HolidayResponse(
        String id, // 환경의 휴일 식별자

        LocalDate date, // 휴일 날짜

        String name, // 표시 이름

        HolidaySource source, // 공공데이터 API 또는 수동 등록

        long version // 휴무 변경 충돌을 검사하는 현재 버전
) {
    // 저장한 휴일을 API 응답 형식으로 변환한다.
    public static HolidayResponse from(Holiday holiday) {
        return new HolidayResponse(
                holiday.getId().toString(), holiday.getHolidayDate(),
                holiday.getName(), holiday.getSource(), holiday.getVersion()
        );
    }

    public record Page(
            List<HolidayResponse> items, // 조회 기간에 속한 현재 페이지의 휴일

            int page, // 페이지 번호

            int size, // 페이지 크기

            long totalElements, // 기간 안의 휴일 기록 전체 수

            int totalPages // 전체 페이지 수
    ) {
    }

    public record Saved(
            HolidayResponse holiday, // 저장된 회사 휴무일

            Recalculation recalculation // 기존 업무에 반영한 마감 보정 건수
    ) {
    }

    public record Deleted(
            String id, // 삭제한 회사 휴무 ID

            Recalculation recalculation // 기존 업무에 반영한 마감 보정 건수
    ) {
    }

    public record Recalculation(
            int updatedTaskCount, // 마감 또는 보정 내역이 달라진 미완료 업무 수

            int deadlineChangedTaskCount // 그중 최종 마감일이 달라진 업무 수
    ) {
        public static final Recalculation NONE = new Recalculation(0, 0);
    }
}
