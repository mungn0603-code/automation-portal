package com.team1.portal.domain.task.service;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.Arrays;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class TaskRecalculationPlannerTest {
    private final TaskRecalculationPlanner planner = new TaskRecalculationPlanner();
    private final TaskScheduleCalculator calculator = new TaskScheduleCalculator();
    private final Business business = entity(new Business("사업", 0, true), 1L);
    private final Area area = entity(new Area("area1", "영역", 0, true, false), 1L);
    private final OrgUnit org = entity(new OrgUnit("조직", 0, true, false), 1L);

    // 일정이 같으면 생성·대체·불일치가 없고 TODO도 실질 변경으로 세지 않음
    @Test
    void identicalScheduleProducesNoMaterialChanges() {
        var course = course("2027-01-01", "2027-03-31");
        var templates = List.of(template(1, ReferenceType.COURSE_START), template(2, ReferenceType.MONTH_END));
        var old = tasks(course, templates);
        var result = plan(course, course.getStartDate(), course.getEndDate(), templates, Set.of(), old);

        assertEquals(old.size(), result.updates().size());
        assertTrue(result.updates().stream().noneMatch(TaskRecalculationPlanner.Update::contentChanged));
        assertTrue(result.creates().isEmpty());
        assertTrue(result.superseded().isEmpty());
        assertTrue(result.mismatches().isEmpty());
    }

    // 월 주기 연장은 같은 실제 기간의 업무 ID를 유지하고 새 주기만 생성
    @Test
    void extendingCourseCreatesOnlyNewPeriods() {
        var course = course("2027-01-01", "2027-02-28");
        var templates = List.of(template(1, ReferenceType.MONTH_END));
        var old = tasks(course, templates);
        var result = plan(course, course.getStartDate(), LocalDate.of(2027, 3, 31), templates, Set.of(), old);

        assertEquals(2, result.updates().size());
        assertEquals(1, result.creates().size());
        assertEquals(LocalDate.of(2027, 3, 1), result.creates().getFirst().cycle().startDate());
        assertTrue(result.superseded().isEmpty());
        assertEquals(List.of(1L, 2L), result.updates().stream().map(update -> update.task().getId()).toList());
    }

    // 월 주기 축소는 사라진 TODO만 대체 대상으로 남기며 원본을 직접 바꾸지 않음
    @Test
    void shrinkingCourseSupersedesOnlyRemovedTodos() {
        var course = course("2027-01-01", "2027-03-31");
        var templates = List.of(template(1, ReferenceType.MONTH_END));
        var old = tasks(course, templates);
        var result = plan(course, course.getStartDate(), LocalDate.of(2027, 2, 28), templates, Set.of(), old);

        assertEquals(2, result.updates().size());
        assertEquals(List.of(old.getLast()), result.superseded());
        assertFalse(old.getLast().isSuperseded());
        assertEquals("TODO", old.getLast().getStatus());
        assertTrue(result.creates().isEmpty());
    }

    // 시작일을 한 달 옮기면 회차 번호가 달라도 같은 실제 완료 기간을 다시 만들지 않음
    @Test
    void matchesCompletedMonthByPeriodRatherThanOccurrenceNumber() {
        var course = course("2027-01-01", "2027-03-31");
        var templates = List.of(template(1, ReferenceType.MONTH_END));
        var old = tasks(course, templates);
        old.get(1).complete();
        var result = plan(course, LocalDate.of(2027, 2, 1), course.getEndDate(), templates, Set.of(), old);

        assertEquals(List.of(old.get(1)), result.completed());
        assertTrue(result.creates().isEmpty());
        assertTrue(result.mismatches().isEmpty());
        assertEquals(2, old.get(1).getOccurrenceNo());
        assertEquals("DONE", old.get(1).getStatus());
        assertEquals(old.getFirst(), result.superseded().getFirst());
        assertEquals(2, result.updates().getFirst().occurrence().occurrence());
        assertTrue(result.updates().getFirst().contentChanged());
    }

    // 완료 기간이 새 주기와 겹쳐도 완료 스냅샷은 유지하고 새 기간과 불일치 후보를 구분
    @Test
    void preservesCompletedSnapshotWhenNewPeriodsOverlap() {
        var course = course("2027-01-01", "2027-02-28");
        var templates = List.of(template(1, ReferenceType.MONTH_END));
        var old = tasks(course, templates);
        old.getFirst().complete();
        old.getFirst().review();
        var oldDeadline = old.getFirst().getDeadlineAdjustment();
        var result = plan(course, LocalDate.of(2027, 1, 15), course.getEndDate(), templates, Set.of(), old);

        assertEquals(2, result.creates().size());
        assertEquals(1, result.superseded().size());
        assertEquals(List.of(old.getFirst()), result.completed());
        assertEquals(1, result.mismatches().size());
        assertEquals(1, result.mismatches().getFirst().expected().size());
        assertEquals(LocalDate.of(2027, 1, 15), result.mismatches().getFirst().expected().getFirst().cycle().startDate());
        assertSame(oldDeadline, old.getFirst().getDeadlineAdjustment());
        assertEquals(LocalDate.of(2027, 1, 1), old.getFirst().getPeriodStart());
        assertEquals("REVIEWED", old.getFirst().getStatus());
    }

    // 마감이 바뀐 완료 업무는 업데이트하지 않고 불일치로 남기며 미완료만 갱신 대상으로 판정
    @Test
    void separatesCompletedMismatchFromTodoDeadlineChange() {
        var course = course("2027-01-04", "2027-03-31");
        var templates = List.of(template(1, ReferenceType.COURSE_START), template(2, ReferenceType.COURSE_START));
        var old = tasks(course, templates);
        old.getFirst().complete();
        var result = plan(course, LocalDate.of(2027, 1, 5), course.getEndDate(), templates, Set.of(), old);

        assertEquals(1, result.updates().size());
        assertTrue(result.updates().getFirst().contentChanged());
        assertTrue(result.updates().getFirst().deadlineChanged());
        assertEquals(1, result.mismatches().size());
        assertEquals(LocalDate.of(2027, 1, 4), old.getFirst().getDueDate());
        assertEquals(LocalDate.of(2027, 1, 4), old.getLast().getDueDate());
        assertEquals(LocalDate.of(2027, 1, 4), course.getStartDate());
    }

    // 장단기 경계를 넘는 새 일정은 현재 템플릿의 조건별 오프셋과 휴일 보정을 사용
    @Test
    void usesNewLengthAndHolidaySetWithoutChangingPeriodBoundaries() {
        var course = course("2027-01-01", "2027-06-28");
        var template = template(1, ReferenceType.COURSE_END);
        ReflectionTestUtils.setField(template, "longOffsetDays", -1);
        ReflectionTestUtils.setField(template, "shortOffsetDays", -2);
        var old = tasks(course, List.of(template));
        var result = plan(course, course.getStartDate(), LocalDate.of(2027, 6, 29), List.of(template),
                Set.of(LocalDate.of(2027, 6, 28)), old);
        var calculated = result.updates().getFirst().occurrence();

        assertEquals(-1, calculated.offset());
        assertEquals(LocalDate.of(2027, 6, 28), calculated.deadline().rawDueDate());
        assertEquals(LocalDate.of(2027, 6, 25), calculated.deadline().dueDate());
        assertEquals(3, calculated.deadline().shiftedDays());
        assertTrue(result.updates().getFirst().contentChanged());
        assertFalse(result.updates().getFirst().deadlineChanged());
        assertNull(calculated.cycle());
    }

    // 개정 정보만 달라졌으면 실질 변경·완료 불일치로 세지 않음
    @Test
    void ignoresRevisionOnlyDifferencesInMaterialChangeCounts() {
        var course = course("2027-01-01", "2027-03-31");
        var templates = List.of(template(1, ReferenceType.COURSE_START), template(2, ReferenceType.COURSE_END));
        var old = tasks(course, templates);
        old.getLast().complete();
        templates.forEach(template -> {
            ReflectionTestUtils.setField(template, "revision", 2);
            ReflectionTestUtils.setField(template, "version", 1L);
        });
        ReflectionTestUtils.setField(course, "scheduleRevision", 2);
        var result = plan(course, course.getStartDate(), course.getEndDate(), templates, Set.of(), old);

        assertFalse(result.updates().getFirst().contentChanged());
        assertFalse(result.updates().getFirst().deadlineChanged());
        assertTrue(result.mismatches().isEmpty());
        assertEquals(1, old.getFirst().getScheduleRevision());
        assertEquals(1, old.getLast().getTemplateRevision());
    }

    // 활성 목록에서 빠진 일반 TODO는 대체하고 완료·상시 업무는 그대로 보존
    @Test
    void retainsAlwaysAndCompletedTasksWhenNoOccurrenceRemains() {
        var course = course("2027-01-01", "2027-03-31");
        var old = tasks(course, List.of(template(1, ReferenceType.ALWAYS),
                template(2, ReferenceType.COURSE_START), template(3, ReferenceType.COURSE_END)));
        old.getLast().complete();
        var result = plan(course, course.getStartDate(), course.getEndDate(), List.of(), Set.of(), old);

        assertEquals(List.of(old.get(1)), result.superseded());
        assertEquals(List.of(old.getLast()), result.completed());
        assertTrue(result.mismatches().getFirst().expected().isEmpty());
        assertFalse(old.getFirst().isSuperseded());
        assertTrue(result.creates().isEmpty());
        assertTrue(result.updates().isEmpty());
    }

    // 이전 대체 업무는 비교에 넣지 않고 현재 발생분을 새로 생성
    @Test
    void excludesAlreadySupersededTasks() {
        var course = course("2027-01-01", "2027-03-31");
        var templates = List.of(template(1, ReferenceType.COURSE_START));
        var old = tasks(course, templates);
        ReflectionTestUtils.setField(old.getFirst(), "superseded", true);
        var result = plan(course, course.getStartDate(), course.getEndDate(), templates, Set.of(), old);
        assertEquals(1, result.creates().size());
        assertTrue(result.updates().isEmpty());
        assertTrue(result.superseded().isEmpty());
    }

    // 다른 과정·사업 입력이나 중복된 현재 발생분은 조용히 합치지 않고 거부
    @Test
    void rejectsMixedOrDuplicateInputs() {
        var course = course("2027-01-01", "2027-03-31");
        var template = template(1, ReferenceType.COURSE_START);
        var old = tasks(course, List.of(template));
        assertThrows(IllegalArgumentException.class, () -> plan(course, course.getStartDate(), course.getEndDate(),
                List.of(template, template), Set.of(), old));
        assertThrows(IllegalArgumentException.class, () -> plan(course, course.getStartDate(), course.getEndDate(),
                List.of(template), Set.of(), List.of(old.getFirst(), old.getFirst())));
        var another = course("2027-01-01", "2027-03-31");
        ReflectionTestUtils.setField(another, "id", 2L);
        assertThrows(IllegalArgumentException.class, () -> plan(another, another.getStartDate(), another.getEndDate(),
                List.of(template), Set.of(), old));
        ReflectionTestUtils.setField(template, "business", entity(new Business("다른 사업", 0, true), 2L));
        assertThrows(IllegalArgumentException.class, () -> plan(course, course.getStartDate(), course.getEndDate(),
                List.of(template), Set.of(), old));
        ReflectionTestUtils.setField(template, "business", business);
        ReflectionTestUtils.setField(template, "active", false);
        assertThrows(IllegalArgumentException.class, () -> plan(course, course.getStartDate(), course.getEndDate(),
                List.of(template), Set.of(), old));
    }

    // 기준 전환은 새 발생분을 생성하고 이전 TODO만 대체하며 완료 스냅샷은 보존한다.
    @ParameterizedTest
    @MethodSource("referenceTransitions")
    void plansReferenceTransitionWithoutMutatingOriginals(
            ReferenceType originalType, // 변경 전 저장된 업무 기준
            ReferenceType nextType, // 새 템플릿 기준
            boolean completed // 상시 외 업무의 완료 여부
    ) {
        var course = course("2027-01-01", "2027-03-31");
        var template = template(1, originalType);
        var old = tasks(course, List.of(template));
        if (completed) {
            old.forEach(Task::complete);
        }
        var deadlines = old.stream().map(Task::getDueDate).toList();
        ReflectionTestUtils.setField(template, "referenceType", nextType);
        ReflectionTestUtils.setField(template, "defaultOffsetDays", nextType == ReferenceType.ALWAYS ? null : 0);
        var result = plan(course, course.getStartDate(), course.getEndDate(), List.of(template), Set.of(), old);
        assertEquals(nextType == ReferenceType.MONTH_END ? 3 : 1, result.creates().size());
        assertTrue(result.updates().isEmpty());
        assertEquals(completed ? List.of() : old, result.superseded());
        assertEquals(completed ? old : List.of(), result.completed());
        assertEquals(completed ? old.size() : 0, result.mismatches().size());
        result.mismatches().forEach(value -> assertEquals(result.creates(), value.expected()));
        assertEquals(deadlines, old.stream().map(Task::getDueDate).toList());
        old.forEach(task -> {
            assertEquals(completed ? "DONE" : "TODO", task.getStatus());
            assertEquals(originalType, task.getReferenceTypeSnapshot());
            assertFalse(task.isSuperseded());
        });
    }

    // 서로 다른 기준 조합에 일반 업무 완료 여부와 상시 미완료 상태를 제공한다.
    private static Stream<Arguments> referenceTransitions() {
        return Arrays.stream(ReferenceType.values()).flatMap(before ->
                Arrays.stream(ReferenceType.values()).filter(after -> before != after)
                        .flatMap(after -> (before == ReferenceType.ALWAYS ? Stream.of(false) : Stream.of(false, true))
                                .map(completed -> Arguments.of(before, after, completed))));
    }

    // 같은 기준으로 돌아오면 기존 완료 발생분을 재사용하고 다른 기준의 TODO만 대체한다.
    @Test
    void returningToCompletedReferenceDoesNotDuplicateOccurrence() {
        var course = course("2027-01-01", "2027-03-31");
        var template = template(1, ReferenceType.COURSE_START);
        var completed = tasks(course, List.of(template)).getFirst();
        completed.complete();
        ReflectionTestUtils.setField(template, "referenceType", ReferenceType.COURSE_END);
        var pending = tasks(course, List.of(template)).getFirst();
        ReflectionTestUtils.setField(pending, "id", 2L);
        ReflectionTestUtils.setField(template, "referenceType", ReferenceType.COURSE_START);
        var result = planner.planTemplate(course, template, Set.of(), List.of(completed, pending));
        assertTrue(result.creates().isEmpty());
        assertTrue(result.updates().isEmpty());
        assertTrue(result.mismatches().isEmpty());
        assertEquals(List.of(completed), result.completed());
        assertEquals(List.of(pending), result.superseded());
        assertFalse(pending.isSuperseded());
    }

    // 계산 결과 목록은 호출자가 추가·삭제할 수 없도록 보존
    @Test
    void returnsImmutablePlanLists() {
        var course = course("2027-01-01", "2027-03-31");
        var result = plan(course, course.getStartDate(), course.getEndDate(),
                List.of(template(1, ReferenceType.COURSE_START)), Set.of(), List.of());
        assertThrows(UnsupportedOperationException.class, () -> result.creates().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.superseded().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.completed().clear());
    }

    // 복원은 상시 표시·휴일을 갱신하거나 비활성 상시를 대체하되 완료 원본은 변경하지 않는다.
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void restorationPlansCurrentRulesIncludingAlwaysWithoutMutatingHistory(boolean retireAlways) {
        var course = course("2027-01-04", "2027-03-31");
        var always = template(1, ReferenceType.ALWAYS);
        var completedTemplate = template(2, ReferenceType.COURSE_END);
        var todoTemplate = template(3, ReferenceType.COURSE_START);
        var old = tasks(course, List.of(always, completedTemplate, todoTemplate));
        var completed = old.stream().filter(task -> task.getTemplate() == completedTemplate).findFirst().orElseThrow();
        completed.complete();
        var alwaysTask = old.stream().filter(task -> task.getTemplate() == always).findFirst().orElseThrow();
        var todo = old.stream().filter(task -> task.getTemplate() == todoTemplate).findFirst().orElseThrow();
        String title = completed.getTitleSnapshot();
        ReflectionTestUtils.setField(always, "title", "현재 상시 규칙");
        ReflectionTestUtils.setField(completedTemplate, "title", "현재 완료 규칙");
        var templates = retireAlways ? List.of(completedTemplate, todoTemplate)
                : List.of(always, completedTemplate, todoTemplate);
        var result = planner.planRestoration(course, templates, Set.of(todo.getDueDate()), old);
        assertEquals(List.of(completed), result.completed());
        assertEquals(1, result.mismatches().size());
        assertEquals(title, completed.getTitleSnapshot());
        assertEquals("DONE", completed.getStatus());
        assertFalse(alwaysTask.isSuperseded());
        assertTrue(result.creates().isEmpty());
        var todoUpdate = result.updates().stream().filter(update -> update.task() == todo).findFirst().orElseThrow();
        assertTrue(todoUpdate.deadlineChanged());
        if (retireAlways) {
            assertEquals(List.of(alwaysTask), result.superseded());
        } else {
            var update = result.updates().stream().filter(value -> value.task() == alwaysTask).findFirst().orElseThrow();
            assertTrue(update.contentChanged());
            assertFalse(update.deadlineChanged());
        }
    }

    // 계획기의 입력 조건을 유지하며 새 일정과 현재 업무를 전달
    private TaskRecalculationPlanner.Plan plan(
            Course course, // 변경 대상 과정
            LocalDate start, // 새 시작일
            LocalDate end, // 새 종료일
            List<TaskTemplate> templates, // 활성 템플릿
            Set<LocalDate> holidays, // 계산용 휴일
            List<Task> old // 기존 업무
    ) {
        return planner.plan(course, start, end, templates, holidays, old);
    }

    // 기존 신규 생성과 동일한 계산 결과로 저장된 업무 스냅샷을 준비
    private List<Task> tasks(Course course, List<TaskTemplate> templates) {
        var values = calculator.calculate(course.getStartDate(), course.getEndDate(), templates, Set.of());
        var tasks = new java.util.ArrayList<Task>();
        for (int index = 0; index < values.size(); index++) {
            var value = values.get(index);
            tasks.add(entity(new Task(course, value.template(), value.occurrence(), value.cycle(),
                    value.offset(), value.deadline()), index + 1L));
        }
        return List.copyOf(tasks);
    }

    // 같은 사업·영역의 활성 템플릿을 기준 종류별로 준비
    private TaskTemplate template(long id, ReferenceType type) {
        return entity(new TaskTemplate(business, area, new CreateTemplateRequest("1", "1", "T-" + id,
                "업무 " + id, "운영", type, type == ReferenceType.ALWAYS ? null : 0,
                null, null, null, null, null, type != ReferenceType.ALWAYS, 0, List.of(), List.of())), id);
    }

    // 동일 과정 ID와 변경 전 일정을 가진 입력 준비
    private Course course(String start, String end) {
        return entity(new Course(business, org, new CreateCourseRequest("1", "C-1", "1", "과정",
                LocalDate.parse(start), LocalDate.parse(end), null, List.of())), 1L);
    }

    // DB에 접근하지 않고 시험용 식별자를 부여
    private static <T> T entity(T value, long id) {
        ReflectionTestUtils.setField(value, "id", id);
        return value;
    }
}
