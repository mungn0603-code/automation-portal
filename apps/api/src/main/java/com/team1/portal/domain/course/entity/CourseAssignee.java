package com.team1.portal.domain.course.entity;

import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.user.entity.User;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "course_assignees")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CourseAssignee {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "course_id", nullable = false)
    private Course course;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "area_id", nullable = false)
    private Area area;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    // 조직·영역·담당자 후보 검증을 마친 배정 한 건 생성
    public CourseAssignee(
            Course course, // 배정 대상 과정
            Area area, // 공동 담당할 업무 영역
            User user // 후보 조건을 확인한 담당자
    ) {
        this.course = course;
        this.area = area;
        this.user = user;
    }

    // 배정이 최초 저장된 시각 기록
    @PrePersist
    private void onCreate() {
        createdAt = Instant.now();
    }
}
