package com.team1.portal.domain.task.service;

import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class TaskRecalculationPlanner {
    private final TaskScheduleCalculator calculator = new TaskScheduleCalculator();

    // 적용 전 일정으로 생성·갱신·대체 대상을 계산하고 기존 엔티티·완료 기록은 변경하지 않음
    public Plan plan(
            Course course, // 변경할 기존 과정
            LocalDate startDate, // 변경 후 시작일
            LocalDate endDate, // 변경 후 종료일
            List<TaskTemplate> templates, // 현재 사업의 활성 템플릿
            Set<LocalDate> holidays, // 이번 계산에 고정한 휴일
            List<Task> current // 기존 업무, 대체된 업무가 포함되어도 비교에서 제외
    ) {
        return plan(course, startDate, endDate, templates, holidays, current, false);
    }

    // 복원에서는 상시 업무 표시도 현재 템플릿에 맞추되 메모 원본은 건드리지 않는다.
    public Plan planRestoration(
            Course course, // 보관 해제한 과정
            List<TaskTemplate> templates, // 현재 사업의 활성 템플릿
            Set<LocalDate> holidays, // 복원 시점의 휴일
            List<Task> current // 완료·상시·대체 업무를 포함한 기존 업무
    ) {
        return plan(course, course.getStartDate(), course.getEndDate(), templates, holidays, current, true);
    }

    // 변경한 템플릿만 계산하며 다른 업무·상시 메모의 원본은 유지
    public Plan planTemplate(
            Course course, // 기존 일정으로 반영할 과정
            TaskTemplate template, // 변경 후 대상 템플릿
            Set<LocalDate> holidays, // 이번 계산에 고정한 휴일
            List<Task> current // 이 과정에서 잠근 현재 업무
    ) {
        if (template.getId() == null
                || !Objects.equals(course.getBusiness().getId(), template.getBusiness().getId())) {
            throw new IllegalArgumentException("같은 사업의 템플릿만 반영할 수 있습니다.");
        }
        var targets = current.stream()
                .filter(task -> Objects.equals(task.getTemplate().getId(), template.getId())).toList();
        return plan(course, course.getStartDate(), course.getEndDate(),
                template.isActive() ? List.of(template) : List.of(), holidays, targets, true);
    }

    // 일정 변경과 단일 템플릿 변경이 같은 발생분·완료 보존 규칙을 공유
    private Plan plan(
            Course course,
            LocalDate startDate,
            LocalDate endDate,
            List<TaskTemplate> templates,
            Set<LocalDate> holidays,
            List<Task> current,
            boolean refreshAlways // 템플릿 변경·복원에서는 상시 표시 내용도 갱신
    ) {
        if (course.getId() == null || templates.stream().anyMatch(template -> template.getId() == null
                || !template.isActive() || !Objects.equals(template.getBusiness().getId(), course.getBusiness().getId()))
                || templates.stream().map(TaskTemplate::getId).distinct().count() != templates.size()
                || current.stream().anyMatch(task -> task.getId() == null
                || !Objects.equals(task.getCourse().getId(), course.getId()))) {
            throw new IllegalArgumentException("해당 과정·사업의 적용 대상만 계산할 수 있습니다.");
        }
        // 기준 종류 전환은 별도 재구성 대상이며 현재 단일 업무 고유 제약을 우회해 중복 생성하지 않음
        var types = templates.stream().collect(Collectors.toMap(TaskTemplate::getId, TaskTemplate::getReferenceType));
        if (current.stream().anyMatch(task -> !task.isSuperseded()
                && types.containsKey(task.getTemplate().getId())
                && types.get(task.getTemplate().getId()) != task.getReferenceTypeSnapshot())) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var expected = calculator.calculate(startDate, endDate, templates, holidays);
        var byKey = new HashMap<Key, Task>();
        var live = current.stream().filter(task -> !task.isSuperseded())
                .sorted(java.util.Comparator.comparing(Task::getId)).toList();
        for (var task : live) {
            if (byKey.putIfAbsent(Key.from(task), task) != null) {
                throw new IllegalArgumentException("같은 실제 기간에 현재 업무가 둘 이상 있습니다.");
            }
        }
        var updates = new ArrayList<Update>();
        var creates = new ArrayList<TaskScheduleCalculator.Occurrence>();
        for (var occurrence : expected) {
            var old = byKey.remove(Key.from(occurrence));
            if (old == null) {
                creates.add(occurrence);
            } else if ("TODO".equals(old.getStatus())
                    && (refreshAlways || old.getReferenceTypeSnapshot() != ReferenceType.ALWAYS)) {
                updates.add(new Update(old, occurrence,
                        changed(old, occurrence) || old.getOccurrenceNo() != occurrence.occurrence(),
                        !Objects.equals(old.getDueDate(), occurrence.deadline() == null ? null : occurrence.deadline().dueDate())));
            }
        }
        var superseded = byKey.values().stream()
                .filter(task -> "TODO".equals(task.getStatus())
                        && (refreshAlways || task.getReferenceTypeSnapshot() != ReferenceType.ALWAYS))
                .sorted(java.util.Comparator.comparing(Task::getId)).toList();
        var completed = live.stream().filter(task -> "DONE".equals(task.getStatus()) || "REVIEWED".equals(task.getStatus()))
                .toList();
        var byTemplate = expected.stream().collect(Collectors.groupingBy(value -> value.template().getId()));
        var mismatches = new ArrayList<Mismatch>();
        for (var task : completed) {
            var sameTemplate = byTemplate.getOrDefault(task.getTemplate().getId(), List.of());
            var exact = sameTemplate.stream().filter(value -> Key.from(value).equals(Key.from(task))).findFirst();
            if (exact.isEmpty() || changed(task, exact.get())) {
                var related = exact.isPresent() ? List.of(exact.get()) : sameTemplate.stream()
                        .filter(value -> overlaps(task, value)).toList();
                mismatches.add(new Mismatch(task, related));
            }
        }
        return new Plan(List.copyOf(updates), List.copyOf(creates), superseded, completed, List.copyOf(mismatches));
    }

    // 개정 번호만 달라진 경우를 제외하고 실제 표시·기간·마감 결과 변경을 비교
    private static boolean changed(Task old, TaskScheduleCalculator.Occurrence next) {
        var template = next.template();
        return !Objects.equals(old.getArea().getId(), template.getArea().getId())
                || !Objects.equals(old.getTitleSnapshot(), template.getTitle())
                || !Objects.equals(old.getPhaseSnapshot(), template.getPhase())
                || !Objects.equals(old.getPerformerSnapshot(), template.getPerformer())
                || !Objects.equals(old.getSystemNameSnapshot(), template.getSystemName())
                || !Objects.equals(old.getDisplayTextSnapshot(), template.getDisplayText())
                || old.isRequiresReviewSnapshot() != template.isRequiresReview()
                || !old.getDocumentIds().equals(template.getDocumentIds())
                || !old.getTagNamesSnapshot().equals(template.tagSnapshot())
                || !Objects.equals(old.getOffsetDaysSnapshot(), next.offset())
                || !Objects.equals(old.getRawDueDate(), next.deadline() == null ? null : next.deadline().rawDueDate())
                || !Objects.equals(old.getDueDate(), next.deadline() == null ? null : next.deadline().dueDate())
                || !Objects.equals(old.getDeadlineAdjustment(), next.deadline());
    }

    // 동일 기간이 사라진 완료 업무는 겹치는 새 주기를 불일치 안내에 함께 남김
    private static boolean overlaps(Task old, TaskScheduleCalculator.Occurrence next) {
        return old.getReferenceTypeSnapshot() == ReferenceType.MONTH_END && next.cycle() != null
                && !old.getPeriodStart().isAfter(next.cycle().endDate())
                && !old.getPeriodEnd().isBefore(next.cycle().startDate());
    }

    private record Key(Long templateId, ReferenceType type, LocalDate start, LocalDate end) {
        // 회차 번호 대신 템플릿·기준 종류·실제 기간으로 현재 업무를 식별
        private static Key from(Task task) {
            return new Key(task.getTemplate().getId(), task.getReferenceTypeSnapshot(),
                    task.getPeriodStart(), task.getPeriodEnd());
        }

        // 새로 계산한 발생분도 같은 기간 기준으로 비교
        private static Key from(TaskScheduleCalculator.Occurrence occurrence) {
            return new Key(occurrence.template().getId(), occurrence.template().getReferenceType(),
                    occurrence.cycle() == null ? null : occurrence.cycle().startDate(),
                    occurrence.cycle() == null ? null : occurrence.cycle().endDate());
        }
    }

    public record Plan(
            List<Update> updates, // 같은 발생분의 TODO, 실제 내용 변화와 개정 정보 갱신을 구분
            List<TaskScheduleCalculator.Occurrence> creates, // 기존 완료·미완료와 같은 기간이 없는 발생분
            List<Task> superseded, // 새 일정에 없는 기존 TODO, 삭제 대신 대체할 대상
            List<Task> completed, // 기간·회차·상태를 그대로 보존할 완료 업무
            List<Mismatch> mismatches // 저장 전 불일치 후보, 실제 신규 기록 수와 구분
    ) {
    }

    public record Update(
            Task task, // 보존할 기존 업무 ID·이력
            TaskScheduleCalculator.Occurrence occurrence, // 반영할 계산값
            boolean contentChanged, // 단순 개정 정보 갱신을 제외한 실질 변경
            boolean deadlineChanged // 기존 TODO의 최종 마감 변경
    ) {
    }

    public record Mismatch(
            Task task, // 덮어쓰지 않을 원래 완료 업무
            List<TaskScheduleCalculator.Occurrence> expected // 동일·겹치는 새 발생분, 대응이 없으면 빈 목록
    ) {
    }
}
