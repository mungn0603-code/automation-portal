package com.team1.portal.domain.task.service;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.calendar.service.DeadlineResult;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.entity.TaskIssue;
import com.team1.portal.domain.task.repository.TaskIssueRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.template.repository.TaskTemplateRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class TaskRecalculationService {
    private final CourseRepository courses;
    private final TaskRepository tasks;
    private final TaskTemplateRepository templates;
    private final HolidayRepository holidays;
    private final TaskIssueRepository issues;
    private final TaskRecalculationPlanner planner;
    private final ObjectMapper mapper;
    private final Clock clock;

    // 일정 변경 트랜잭션 안에서만 실행하며 실패하면 과정 변경·업무·불일치를 함께 롤백
    @Transactional(propagation = Propagation.MANDATORY)
    public Result recalculateSchedule(Long courseId) {
        return recalculateCurrentRules(courseId, false);
    }

    // 보관 중 바뀐 일반·상시 템플릿과 휴일을 반영하며 완료·메모 원본은 보존한다.
    @Transactional(propagation = Propagation.MANDATORY)
    public Result recalculateRestoredCourse(Long courseId) {
        return recalculateCurrentRules(courseId, true);
    }

    // 일정 변경·복원이 동일한 과정→업무 잠금과 저장 흐름을 사용한다.
    private Result recalculateCurrentRules(Long courseId, boolean restoration) {
        var course = courses.findLockedById(courseId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (course.getDeletedAt() != null) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var current = tasks.findAllLockedByCourseId(courseId);
        var active = templates.findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(course.getBusiness().getId());
        var dates = holidays.findHolidayDates();
        var plan = restoration ? planner.planRestoration(course, active, dates, current)
                : planner.plan(course, course.getStartDate(), course.getEndDate(), active, dates, current);

        return apply(course, plan, TaskIssue.Type.SCHEDULE_MISMATCH);
    }

    // 템플릿 변경 트랜잭션에서 해당 템플릿 업무만 반영하고 보관 과정은 거부
    @Transactional(propagation = Propagation.MANDATORY)
    public Result recalculateTemplate(Long courseId, TaskTemplate template) {
        var course = courses.findLockedById(courseId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (course.getDeletedAt() != null) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var current = tasks.findAllLockedByCourseId(courseId);
        var plan = planner.planTemplate(course, template, holidays.findHolidayDates(), current);
        return apply(course, plan, TaskIssue.Type.TEMPLATE_MISMATCH);
    }

    // 같은 저장 순서로 대체·갱신·생성·완료 불일치를 한 트랜잭션에 반영
    private Result apply(Course course, TaskRecalculationPlanner.Plan plan, TaskIssue.Type issueType) {
        // 고유 인덱스를 해제한 뒤 새 발생분을 저장해 JPA의 INSERT 우선 flush 순서를 피함
        plan.superseded().forEach(task -> {
            if (task.getReferenceTypeSnapshot() == ReferenceType.ALWAYS) {
                task.retireAlways();
            } else {
                task.supersede();
            }
        });
        if (!plan.superseded().isEmpty()) {
            tasks.flush();
        }
        for (var update : plan.updates()) {
            var value = update.occurrence();
            if (update.task().getReferenceTypeSnapshot() == ReferenceType.ALWAYS) {
                update.task().refreshAlwaysSnapshot();
            } else {
                update.task().recalculate(value.offset(), value.occurrence(), value.cycle(), value.deadline());
            }
        }
        var created = plan.creates().stream().map(value -> new Task(course, value.template(),
                value.occurrence(), value.cycle(), value.offset(), value.deadline())).toList();
        tasks.saveAllAndFlush(created);

        int mismatchCount = 0;
        if (!plan.mismatches().isEmpty()) {
            var existing = issues.findAllByTask_Course_IdAndIssueTypeAndDetectedScheduleRevision(
                            course.getId(), issueType, course.getScheduleRevision()).stream()
                    .map(issue -> issue.getTask().getId() + ":" + issue.getDetectedTemplateRevision())
                    .collect(Collectors.toSet());
            var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
            var additions = plan.mismatches().stream().filter(value -> !existing.contains(
                            value.task().getId() + ":" + value.task().getTemplate().getRevision()))
                    .map(value -> issue(value, course, issueType, now)).toList();
            if (!additions.isEmpty()) {
                issues.saveAllAndFlush(additions);
                mismatchCount = additions.size();
            }
        }
        int updatedCount = (int) plan.updates().stream().filter(TaskRecalculationPlanner.Update::contentChanged).count();
        int deadlineCount = (int) plan.updates().stream().filter(TaskRecalculationPlanner.Update::deadlineChanged).count();
        return new Result(
                updatedCount, deadlineCount, created.size(),
                plan.superseded().size(), plan.completed().size(), mismatchCount
        );
    }

    // 원래 완료와 대응하는 현재 계산값만 복사해 저장할 불일치 근거 구성
    private TaskIssue issue(
            TaskRecalculationPlanner.Mismatch mismatch, // 그대로 보존할 완료와 현재 발생분
            Course course, // 기존 일정과 개정을 가진 과정
            TaskIssue.Type issueType, // 변경 원인
            Instant at // 이번 불일치 기록 시각
    ) {
        var expected = mismatch.expected().stream().map(value -> Snapshot.from(new Task(
                course, value.template(), value.occurrence(), value.cycle(), value.offset(), value.deadline()
        ))).toList();
        var details = new Details(Snapshot.from(mismatch.task()), expected);
        return new TaskIssue(mismatch.task(), issueType, mapper.writeValueAsString(details), at);
    }

    public record Result(
            int updatedTaskCount, // 개정 정보만 갱신한 경우를 제외한 기존 TODO 실질 변경 수
            int deadlineChangedTaskCount, // 그중 최종 마감일이 바뀐 수
            int createdTaskCount, // 새로 저장한 업무 수
            int supersededTaskCount, // 이번에 대체 표시한 기존 TODO 수
            int preservedCompletedTaskCount, // 원형 보존한 DONE·REVIEWED 수
            int mismatchCount // 중복을 제외하고 이번에 저장한 불일치 수
    ) {
        // 여러 과정의 실제 반영 건수를 누적하며 정수 범위 초과는 전체 변경 실패로 처리
        public Result plus(Result other) {
            return new Result(
                    Math.addExact(updatedTaskCount, other.updatedTaskCount),
                    Math.addExact(deadlineChangedTaskCount, other.deadlineChangedTaskCount),
                    Math.addExact(createdTaskCount, other.createdTaskCount),
                    Math.addExact(supersededTaskCount, other.supersededTaskCount),
                    Math.addExact(preservedCompletedTaskCount, other.preservedCompletedTaskCount),
                    Math.addExact(mismatchCount, other.mismatchCount)
            );
        }
    }

    private record Details(
            Snapshot before, // 덮어쓰지 않은 원래 완료 스냅샷
            List<Snapshot> expected // 동일·겹치는 현재 발생분, 대응이 없으면 빈 목록
    ) {
    }

    private record Snapshot(
            Long areaId, // 적용 영역
            String title, // 업무 제목
            String phase, // 업무 단계
            String performer, // 수행자 표기
            String systemName, // 시스템 표기
            String displayText, // 보조 설명
            boolean requiresReview, // 확인 필요 여부
            ReferenceType referenceType, // 기준 종류
            int occurrenceNo, // 해당 일정의 회차 번호

            @JsonFormat(shape = JsonFormat.Shape.STRING)
            LocalDate periodStart, // 월 주기 시작일, 그 외 null

            @JsonFormat(shape = JsonFormat.Shape.STRING)
            LocalDate periodEnd, // 월 주기 종료일, 그 외 null

            Integer offsetDays, // 적용 오프셋

            @JsonFormat(shape = JsonFormat.Shape.STRING)
            LocalDate rawDueDate, // 보정 전 마감

            @JsonFormat(shape = JsonFormat.Shape.STRING)
            LocalDate dueDate, // 최종 마감

            DeadlineResult adjustment, // 상세 보정 내역
            int scheduleRevision, // 적용 일정 개정
            int templateRevision, // 적용 템플릿 개정
            Long templateVersion, // 적용 템플릿 버전, 과거 미기록 행은 null
            List<String> documentIds, // 이 판의 연결 문서 ID

            Map<Long, String> tags // 이 판의 태그 ID·이름
    ) {
        // JPA 엔티티를 JSON으로 직접 직렬화하지 않고 불일치에 필요한 값만 복사
        private static Snapshot from(Task task) {
            return new Snapshot(task.getArea().getId(), task.getTitleSnapshot(), task.getPhaseSnapshot(),
                    task.getPerformerSnapshot(), task.getSystemNameSnapshot(), task.getDisplayTextSnapshot(),
                    task.isRequiresReviewSnapshot(), task.getReferenceTypeSnapshot(), task.getOccurrenceNo(),
                    task.getPeriodStart(), task.getPeriodEnd(), task.getOffsetDaysSnapshot(),
                    task.getRawDueDate(), task.getDueDate(), task.getDeadlineAdjustment(),
                    task.getScheduleRevision(), task.getTemplateRevision(), task.getTemplateVersion(),
                    task.getDocumentIds().stream().sorted().map(Object::toString).toList(),
                    Map.copyOf(task.getTagNamesSnapshot()));
        }
    }
}
