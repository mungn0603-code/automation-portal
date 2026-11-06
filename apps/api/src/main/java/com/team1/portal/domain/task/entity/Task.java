package com.team1.portal.domain.task.entity;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.service.DeadlineResult;
import com.team1.portal.domain.calendar.service.MonthlyCycle;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import jakarta.persistence.*;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.time.LocalDate;
import java.util.stream.Collectors;

@Entity
@EntityListeners(AuditingEntityListener.class)
@Table(name = "tasks")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Task {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "business_id", nullable = false)
    private Business business;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "course_id", nullable = false)
    private Course course;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "template_id", nullable = false)
    private TaskTemplate template;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "area_id", nullable = false)
    private Area area;

    @Column(name = "template_revision", nullable = false)
    private int templateRevision;

    @Column(name = "template_version")
    private Long templateVersion;

    @Column(name = "schedule_revision", nullable = false)
    private int scheduleRevision;

    @Column(name = "is_superseded", nullable = false)
    private boolean superseded;

    @Column(name = "superseded_by_task_id")
    private Long supersededByTaskId;

    @Column(name = "performer_snapshot", columnDefinition = "text")
    private String performerSnapshot;

    @Column(name = "system_name_snapshot", columnDefinition = "text")
    private String systemNameSnapshot;

    @Column(name = "title_snapshot", nullable = false, length = 255)
    private String titleSnapshot;

    @Column(name = "phase_snapshot", length = 50)
    private String phaseSnapshot;

    @Enumerated(EnumType.STRING)
    @Column(name = "reference_type_snapshot", nullable = false, length = 30)
    private ReferenceType referenceTypeSnapshot;

    @Column(name = "offset_days_snapshot")
    private Integer offsetDaysSnapshot;

    @Column(name = "display_text_snapshot", columnDefinition = "text")
    private String displayTextSnapshot;

    @Column(name = "requires_review_snapshot", nullable = false)
    private boolean requiresReviewSnapshot;

    @Column(name = "occurrence_no", nullable = false)
    private int occurrenceNo;

    @Column(name = "period_start")
    private LocalDate periodStart;

    @Column(name = "period_end")
    private LocalDate periodEnd;

    @Column(name = "raw_due_date")
    private LocalDate rawDueDate;

    @Column(name = "due_date")
    private LocalDate dueDate;

    @Column(name = "shift_reason", columnDefinition = "text")
    private String shiftReason;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "deadline_adjustment", columnDefinition = "jsonb")
    private DeadlineResult deadlineAdjustment;

    @Column(nullable = false, length = 20)
    private String status = "TODO";

    @Version
    private long version;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @LastModifiedDate
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    // 생성 당시 템플릿·주기·마감 결과를 복사해 이후 규칙 변경과 분리
    public Task(
            Course course, // 신규 등록한 과정
            TaskTemplate template, // 생성에 사용한 활성 템플릿
            int occurrenceNo, // 단일·상시는 0, 월 주기는 1부터
            MonthlyCycle cycle, // 월 주기인 경우만 지정
            Integer offsetDays, // 장단기 우선순위로 선택한 달력일 오프셋
            DeadlineResult deadline // 상시 업무는 null
    ) {
        this.course = course;
        business = course.getBusiness();
        this.template = template;
        area = template.getArea();
        templateRevision = template.getRevision();
        templateVersion = template.getVersion();
        scheduleRevision = course.getScheduleRevision();
        performerSnapshot = template.getPerformer();
        systemNameSnapshot = template.getSystemName();
        titleSnapshot = template.getTitle();
        phaseSnapshot = template.getPhase();
        referenceTypeSnapshot = template.getReferenceType();
        offsetDaysSnapshot = offsetDays;
        displayTextSnapshot = template.getDisplayText();
        requiresReviewSnapshot = template.isRequiresReview();
        this.occurrenceNo = occurrenceNo;
        periodStart = cycle == null ? null : cycle.startDate();
        periodEnd = cycle == null ? null : cycle.endDate();
        deadlineAdjustment = deadline;
        rawDueDate = deadline == null ? null : deadline.rawDueDate();
        dueDate = deadline == null ? null : deadline.dueDate();
        shiftReason = deadline == null || deadline.shiftReasons().isEmpty() ? null
                : deadline.shiftReasons().stream().map(Enum::name).sorted().collect(Collectors.joining(","));
    }

    // 서비스에서 잠금·권한·버전 검사를 마친 업무를 완료로 변경
    public void complete() {
        if (!"TODO".equals(status) || superseded || referenceTypeSnapshot == ReferenceType.ALWAYS) {
            throw new IllegalStateException("완료할 수 없는 업무 상태입니다.");
        }
        status = "DONE";
    }

    // 서비스에서 현재 권한·버전 검사를 마친 확인 대상 완료 업무를 확인으로 변경
    public void review() {
        if (!"DONE".equals(status) || !requiresReviewSnapshot || superseded
                || referenceTypeSnapshot == ReferenceType.ALWAYS) {
            throw new IllegalStateException("확인할 수 없는 업무 상태입니다.");
        }
        status = "REVIEWED";
    }

}
