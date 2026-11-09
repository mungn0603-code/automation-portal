package com.team1.portal.domain.calendar.entity;

// 공휴일·회사 휴무일이 등록된 출처
public enum HolidaySource {
    API, // 외부 공휴일 API로 수집
    MANUAL // 관리자가 수동 등록
}
