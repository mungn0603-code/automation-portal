package com.team1.portal.domain.course.entity;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.organization.entity.OrgUnit;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.LocalDate;

@Entity
@Table(name = "courses")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Course {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "business_id", nullable = false)
    private Business business;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "org_unit_id", nullable = false)
    private OrgUnit orgUnit;

    @Column(name = "external_key", nullable = false, length = 100)
    private String externalKey;

    @Column(nullable = false, length = 255)
    private String name;

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate;

    @Column(name = "end_date", nullable = false)
    private LocalDate endDate;

    private Integer capacity;

    @Enumerated(EnumType.STRING)
    @Column(name = "length_type", nullable = false, length = 20)
    private LengthType lengthType;

    @Column(name = "schedule_revision", nullable = false)
    private int scheduleRevision = 1;

    // 기존 DB의 삭제·보관 표시에 사용. 삭제·복원 API는 후속 구현
    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(name = "last_imported_at")
    private Instant lastImportedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    // 검증한 참조와 입력으로 신규 과정을 만들고 장단기는 서버에서 결정
    public Course(
            Business business, // 활성 여부를 확인한 사업
            OrgUnit orgUnit, // 활성 여부를 확인한 담당 조직
            CreateCourseRequest request // 검증한 신규 등록값
    ) {
        this.business = business;
        this.orgUnit = orgUnit;
        externalKey = request.externalKey();
        name = request.name();
        startDate = request.startDate();
        endDate = request.endDate();
        capacity = request.capacity();
        lengthType = LengthType.from(startDate, endDate);
    }

    // 최초 저장 시 생성·수정 시각을 같은 값으로 기록
    @PrePersist
    private void onCreate() {
        createdAt = Instant.now();
        updatedAt = createdAt;
    }

    // 이후 과정 변경 시 수정 시각 갱신
    @PreUpdate
    private void onUpdate() {
        updatedAt = Instant.now();
    }
}
