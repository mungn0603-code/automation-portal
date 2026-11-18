package com.team1.portal.domain.course.entity;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.organization.entity.OrgUnit;
import jakarta.persistence.*;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.time.LocalDate;

@Entity
@EntityListeners(AuditingEntityListener.class)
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

    // 처리 이력이 있는 과정을 보존하고 일반 목록에서 제외하는 보관 시각
    @Column(name = "deleted_at")
    private Instant deletedAt;

    @Column(name = "last_imported_at")
    private Instant lastImportedAt;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @LastModifiedDate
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

    // 상위 서비스가 잠금·버전을 검사한 활성 과정을 이력과 함께 보관한다.
    public void archive(Instant archivedAt) {
        java.util.Objects.requireNonNull(archivedAt);
        if (deletedAt != null) {
            throw new IllegalStateException("이미 보관된 과정입니다.");
        }
        deletedAt = archivedAt;
    }

    // 보관 시각만 해제하며 기존 일정·배정·처리 이력은 유지한다.
    public void restore() {
        if (deletedAt == null) {
            throw new IllegalStateException("보관된 과정만 복원할 수 있습니다.");
        }
        deletedAt = null;
    }

    // 검증한 이름·정원만 변경하며 일정·개정·배정은 그대로 유지
    public boolean changeDetails(String name, Integer capacity) {
        if (name == null || name.isBlank() || name.length() > 255 || (capacity != null && capacity < 0)) {
            throw new IllegalArgumentException("과정 이름과 정원을 확인해 주세요.");
        }
        if (this.name.equals(name) && java.util.Objects.equals(this.capacity, capacity)) {
            return false;
        }
        this.name = name;
        this.capacity = capacity;
        return true;
    }

    // CSV 적용에서 검증한 목적지로만 이동하며 일정 개정은 유지
    public boolean changeOrganization(com.team1.portal.domain.organization.entity.OrgUnit orgUnit) {
        java.util.Objects.requireNonNull(orgUnit);
        if (this.orgUnit.getId().equals(orgUnit.getId())) {
            return false;
        }
        if (!orgUnit.isActive() || orgUnit.isClosed()) {
            throw new IllegalArgumentException("활성·미폐쇄 조직만 이동할 수 있습니다.");
        }
        this.orgUnit = orgUnit;
        return true;
    }

    // 상위 변경 서비스가 잠금·권한·버전을 검사한 일정만 반영하고 실제 변경일 때 개정 증가
    public boolean changeSchedule(LocalDate startDate, LocalDate endDate) {
        java.util.Objects.requireNonNull(startDate);
        java.util.Objects.requireNonNull(endDate);
        if (endDate.isBefore(startDate)) {
            throw new IllegalArgumentException("종료일은 시작일보다 빠를 수 없습니다.");
        }
        if (this.startDate.equals(startDate) && this.endDate.equals(endDate)) {
            return false;
        }
        int revision = Math.incrementExact(scheduleRevision);
        this.startDate = startDate;
        this.endDate = endDate;
        lengthType = LengthType.from(startDate, endDate);
        scheduleRevision = revision;
        return true;
    }

}
