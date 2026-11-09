package com.team1.portal.domain.calendar.repository;

import com.team1.portal.domain.calendar.entity.Holiday;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDate;
import java.util.Set;

public interface HolidayRepository extends JpaRepository<Holiday, Long> {
    // API·수동 휴일의 날짜를 중복 없이 조회해 영업일 계산기에 전달
    @Query("SELECT DISTINCT h.holidayDate FROM Holiday h")
    Set<LocalDate> findHolidayDates();
}
