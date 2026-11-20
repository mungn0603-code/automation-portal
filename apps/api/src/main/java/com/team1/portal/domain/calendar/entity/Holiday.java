package com.team1.portal.domain.calendar.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

@Entity
@Table(name = "holidays")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Holiday {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "holiday_date", nullable = false)
    private LocalDate holidayDate;

    @Column(nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private HolidaySource source;

    @Version
    @Column(nullable = false)
    private long version;

    // 관리자 입력을 회사 휴무일 출처로 저장한다.
    public Holiday(LocalDate date, String name) {
        this.holidayDate = date;
        this.name = name;
        this.source = HolidaySource.MANUAL;
    }

    // 실제 날짜나 이름이 달라진 경우만 변경한다.
    public boolean change(LocalDate date, String name) {
        if (holidayDate.equals(date) && this.name.equals(name)) {
            return false;
        }
        this.holidayDate = date;
        this.name = name;
        return true;
    }
}
