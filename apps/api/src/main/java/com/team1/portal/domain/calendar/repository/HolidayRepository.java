package com.team1.portal.domain.calendar.repository;

import com.team1.portal.domain.calendar.entity.Holiday;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Optional;
import java.util.Set;

public interface HolidayRepository extends JpaRepository<Holiday, Long> {
    // 조회하는 기간의 공휴일과 회사 휴무일을 날짜순으로 읽는다.
    Page<Holiday> findAllByHolidayDateBetween(LocalDate from, LocalDate to, Pageable pageable);

    // 수정과 삭제가 겹치면 잠금 이후 휴일 버전을 확인한다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT h FROM Holiday h WHERE h.id = :id")
    Optional<Holiday> findLockedById(@Param("id") long id);

    // API·수동 휴일의 날짜를 중복 없이 조회해 영업일 계산기에 전달
    @Query("SELECT DISTINCT h.holidayDate FROM Holiday h")
    Set<LocalDate> findHolidayDates();
}
