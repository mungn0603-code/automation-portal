package com.team1.portal.domain.task.entity;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.service.DeadlineResult;
import com.team1.portal.domain.calendar.service.MonthlyCycle;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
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

    @ElementCollection
    @CollectionTable(name = "task_documents", joinColumns = @JoinColumn(name = "task_id"))
    @Column(name = "document_id", nullable = false)
    @BatchSize(size = 100)
    private Set<Long> documentIds = new LinkedHashSet<>();

    @ElementCollection
    @CollectionTable(name = "task_tags", joinColumns = @JoinColumn(name = "task_id"))
    @MapKeyColumn(name = "tag_id")
    @Column(name = "tag_name", nullable = false, length = 50)
    @BatchSize(size = 100)
    private Map<Long, String> tagNamesSnapshot = new LinkedHashMap<>();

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
        if (!documentIds.equals(template.getDocumentIds())) {
            documentIds.clear();
            documentIds.addAll(template.getDocumentIds());
        }
        copyTagSnapshot();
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


    // 완료 기록은 보존한 채 미완료로 돌리고 현재 일정·템플릿의 계산 결과를 적용
    public void cancelCompletion(
            int offset, // 현재 장단기 조건으로 선택한 오프셋
            int occurrence, // 실제 기간으로 찾은 현재 회차, 단일 업무는 0
            MonthlyCycle cycle, // 현재 일정의 해당 월 주기, 단일 업무는 null
            DeadlineResult deadline // 현재 휴일로 계산한 마감과 보정 내역
    ) {
        if ((!"DONE".equals(status) && !"REVIEWED".equals(status)) || superseded
                || referenceTypeSnapshot == ReferenceType.ALWAYS) {
            throw new IllegalStateException("완료를 취소할 수 없는 업무 상태입니다.");
        }
        status = "TODO";
        applyCurrentRule(offset, occurrence, cycle, deadline);
    }

    // 현재 일반 TODO만 같은 기준 종류의 계산 결과로 갱신하고 완료·상시 원본은 거부
    public void recalculate(
            int offset, // 현재 장단기 조건 오프셋
            int occurrence, // 대응한 현재 회차
            MonthlyCycle cycle, // 실제 월 기간, 단일 업무는 null
            DeadlineResult deadline // 현재 휴일로 보정한 마감
    ) {
        if (!"TODO".equals(status) || superseded || referenceTypeSnapshot == ReferenceType.ALWAYS
                || template.getReferenceType() != referenceTypeSnapshot) {
            throw new IllegalStateException("재계산할 수 없는 업무 상태입니다.");
        }
        applyCurrentRule(offset, occurrence, cycle, deadline);
        area = template.getArea();
    }

    // 휴일만 바뀌면 TODO의 계산일과 템플릿·월 기간 스냅샷은 유지한다.
    public boolean applyHolidayDeadline(DeadlineResult deadline) {
        if (!"TODO".equals(status) || superseded || rawDueDate == null
                || !rawDueDate.equals(deadline.rawDueDate())) {
            throw new IllegalStateException("현재 미완료 업무의 마감만 보정할 수 있습니다.");
        }
        String reasons = reasonCodes(deadline);
        if (Objects.equals(deadlineAdjustment, deadline) && Objects.equals(dueDate, deadline.dueDate())
                && Objects.equals(shiftReason, reasons)) {
            return false;
        }
        deadlineAdjustment = deadline;
        dueDate = deadline.dueDate();
        shiftReason = reasons;
        return true;
    }

    // 같은 상시 task의 표시 설정만 갱신하고 누적 메모·상태·기간은 유지
    public void refreshAlwaysSnapshot() {
        if (!"TODO".equals(status) || superseded || referenceTypeSnapshot != ReferenceType.ALWAYS
                || template.getReferenceType() != ReferenceType.ALWAYS || !template.isActive()) {
            throw new IllegalStateException("갱신할 수 없는 상시 업무입니다.");
        }
        applyTemplateSnapshot();
        area = template.getArea();
    }

    // 비활성화한 상시 업무를 메모와 같은 ID로 보존하고 추가 작성을 막음
    public void retireAlways() {
        if (!"TODO".equals(status) || superseded || referenceTypeSnapshot != ReferenceType.ALWAYS) {
            throw new IllegalStateException("보존 처리할 수 없는 상시 업무입니다.");
        }
        superseded = true;
    }

    // 유효하지 않은 일반 TODO를 삭제하지 않고 기존 스냅샷과 함께 대체 표시
    public void supersede() {
        if (!"TODO".equals(status) || superseded || referenceTypeSnapshot == ReferenceType.ALWAYS) {
            throw new IllegalStateException("대체할 수 없는 업무 상태입니다.");
        }
        superseded = true;
    }

    // 완료 취소와 미완료 재계산이 같은 현재 규칙 스냅샷을 반영
    private void applyCurrentRule(
            int offset, // 선택한 달력일 오프셋
            int occurrence, // 현재 회차
            MonthlyCycle cycle, // 월 주기의 실제 기간
            DeadlineResult deadline // 보정 전후 날짜·사유
    ) {
        applyTemplateSnapshot();
        offsetDaysSnapshot = offset;
        occurrenceNo = occurrence;
        periodStart = cycle == null ? null : cycle.startDate();
        periodEnd = cycle == null ? null : cycle.endDate();
        deadlineAdjustment = deadline;
        rawDueDate = deadline.rawDueDate();
        dueDate = deadline.dueDate();
        shiftReason = reasonCodes(deadline);
    }

    // 보정 사유를 저장에 사용하는 정렬된 코드로 변환한다.
    private static String reasonCodes(DeadlineResult deadline) {
        return deadline.shiftReasons().isEmpty() ? null
                : deadline.shiftReasons().stream().map(Enum::name).sorted().collect(Collectors.joining(","));
    }

    // 현재 템플릿의 개정과 표시 설정을 공통으로 복사
    private void applyTemplateSnapshot() {
        templateRevision = template.getRevision();
        templateVersion = template.getVersion();
        scheduleRevision = course.getScheduleRevision();
        performerSnapshot = template.getPerformer();
        systemNameSnapshot = template.getSystemName();
        titleSnapshot = template.getTitle();
        phaseSnapshot = template.getPhase();
        displayTextSnapshot = template.getDisplayText();
        requiresReviewSnapshot = template.isRequiresReview();
        if (!documentIds.equals(template.getDocumentIds())) {
            documentIds.clear();
            documentIds.addAll(template.getDocumentIds());
        }
        copyTagSnapshot();
    }

    // 내용이 다를 때만 태그를 복사해 다른 설정의 변경에서 불필요한 컬렉션 갱신을 피한다.
    private void copyTagSnapshot() {
        var current = template.tagSnapshot();
        if (!tagNamesSnapshot.equals(current)) {
            tagNamesSnapshot.clear();
            tagNamesSnapshot.putAll(current);
        }
    }

    // 영역이 바뀐 완료를 취소할 때 이전 영역의 기록은 스냅샷 그대로 대체 보존
    public void cancelCompletionAsRetired() {
        if ((!"DONE".equals(status) && !"REVIEWED".equals(status)) || superseded
                || referenceTypeSnapshot == ReferenceType.ALWAYS) {
            throw new IllegalStateException("대체 보존할 수 없는 완료 업무입니다.");
        }
        status = "TODO";
        superseded = true;
    }

    // 같은 현재 업무가 있으면 취소된 원본만 대체 TODO로 보관하고 그 업무에 연결
    public void cancelCompletionAsSuperseded(Long successorId) {
        if ((!"DONE".equals(status) && !"REVIEWED".equals(status)) || superseded
                || referenceTypeSnapshot == ReferenceType.ALWAYS || successorId == null
                || successorId.equals(id)) {
            throw new IllegalStateException("대체할 수 없는 완료 업무입니다.");
        }
        status = "TODO";
        superseded = true;
        supersededByTaskId = successorId;
    }

    // 대체 보존한 취소 원본을 유일한 현재 발생분에 연결하며 당시 스냅샷은 유지한다.
    public void linkSupersededTask(Long successorId) {
        if (!superseded || !"TODO".equals(status) || successorId == null || successorId.equals(id)) {
            throw new IllegalStateException("연결할 수 없는 대체 업무입니다.");
        }
        supersededByTaskId = successorId;
    }

    // 확인 취소는 완료 상태·완료 당시 업무 스냅샷을 유지
    public void cancelReview() {
        if (!"REVIEWED".equals(status) || superseded || referenceTypeSnapshot == ReferenceType.ALWAYS) {
            throw new IllegalStateException("확인을 취소할 수 없는 업무 상태입니다.");
        }
        status = "DONE";
    }

}
