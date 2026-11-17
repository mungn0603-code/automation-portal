package com.team1.portal.domain.task.service;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.tag.entity.TemplateTag;
import com.team1.portal.domain.task.entity.TaskIssue;
import com.team1.portal.domain.task.repository.TaskIssueRepository;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.dto.UpdateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.template.repository.TaskTemplateRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TaskRecalculationServiceTest {
    private final CourseRepository courses = mock(CourseRepository.class);
    private final TaskRepository tasks = mock(TaskRepository.class);
    private final TaskTemplateRepository templates = mock(TaskTemplateRepository.class);
    private final HolidayRepository holidays = mock(HolidayRepository.class);
    private final TaskIssueRepository issues = mock(TaskIssueRepository.class);
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Instant now = Instant.parse("2026-11-10T01:00:00Z");
    private final TaskRecalculationService service = new TaskRecalculationService(courses, tasks, templates,
            holidays, issues, new TaskRecalculationPlanner(), mapper, Clock.fixed(now, ZoneOffset.UTC));
    private final Business business = entity(new Business("사업", 0, true), 1L);
    private final Area area = entity(new Area("area1", "영역", 0, true, false), 1L);
    private final Course course = entity(new Course(business, new OrgUnit("조직", 0, true, false),
            new CreateCourseRequest("1", "C-1", "1", "과정", LocalDate.of(2027, 1, 1),
                    LocalDate.of(2027, 3, 31), null, List.of())), 1L);
    private final TaskTemplate template = entity(new TaskTemplate(business, area, new CreateTemplateRequest(
            "1", "1", "T-1", "업무", "운영", ReferenceType.MONTH_END, 0,
            null, null, null, null, null, true, 0, List.of(), List.of())), 1L);
    private List<Task> current;

    // 저장소는 대체하고 주기·판정·JSON 직렬화는 실제 구현 사용
    @BeforeEach
    void setUp() {
        current = new ArrayList<>();
        var values = new TaskScheduleCalculator().calculate(course.getStartDate(), course.getEndDate(),
                List.of(template), Set.of());
        for (int index = 0; index < values.size(); index++) {
            var value = values.get(index);
            current.add(entity(new Task(course, template, value.occurrence(), value.cycle(), value.offset(), value.deadline()),
                    index + 1L));
        }
        when(courses.findLockedById(1L)).thenReturn(Optional.of(course));
        when(tasks.findAllLockedByCourseId(1L)).thenReturn(current);
        when(templates.findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(1L)).thenReturn(List.of(template));
        when(holidays.findHolidayDates()).thenReturn(Set.of());
    }

    // 과정을 먼저 잠그고 업무를 잠근 뒤 대체 표시를 flush하고 새 발생분을 저장
    @Test
    void locksCourseBeforeTasksAndFlushesSupersededBeforeInserts() {
        course.changeSchedule(LocalDate.of(2027, 1, 15), course.getEndDate());
        doAnswer(invocation -> {
            assertTrue(current.stream().allMatch(Task::isSuperseded));
            return null;
        }).when(tasks).flush();
        var result = service.recalculateSchedule(1L);

        assertEquals(3, result.supersededTaskCount());
        assertEquals(3, result.createdTaskCount());
        assertEquals(0, result.updatedTaskCount());
        var order = inOrder(courses, tasks);
        order.verify(courses).findLockedById(1L);
        order.verify(tasks).findAllLockedByCourseId(1L);
        order.verify(tasks).flush();
        order.verify(tasks).saveAllAndFlush(any());
        verifyNoInteractions(issues);
    }

    // 같은 기간의 업무 ID를 유지하고 이동한 회차만 실질 변경으로 세며 완료 번호는 유지
    @Test
    void preservesExactCompletedPeriodAndUpdatesTodoOccurrence() {
        current.get(1).complete();
        course.changeSchedule(LocalDate.of(2027, 2, 1), course.getEndDate());
        var result = service.recalculateSchedule(1L);

        assertEquals(1, result.updatedTaskCount());
        assertEquals(0, result.deadlineChangedTaskCount());
        assertEquals(1, result.supersededTaskCount());
        assertEquals(1, result.preservedCompletedTaskCount());
        assertEquals(0, result.createdTaskCount());
        assertEquals(2, current.getLast().getOccurrenceNo());
        assertEquals(2, current.getLast().getScheduleRevision());
        assertEquals(2, current.get(1).getOccurrenceNo());
        assertEquals(1, current.get(1).getScheduleRevision());
        assertEquals("DONE", current.get(1).getStatus());
    }

    // 완료 불일치는 원본과 현재 계산값만 JSON으로 남기고 같은 개정의 기존 기록은 다시 만들지 않음
    @Test
    void recordsMismatchSnapshotsAndDeduplicatesCurrentRevision() {
        current.getFirst().complete();
        var original = current.getFirst().getDeadlineAdjustment();
        course.changeSchedule(LocalDate.of(2027, 1, 15), course.getEndDate());
        var saved = new ArrayList<TaskIssue>();
        when(issues.saveAllAndFlush(any())).thenAnswer(invocation -> {
            Iterable<TaskIssue> values = invocation.getArgument(0);
            values.forEach(saved::add);
            return saved;
        });
        var first = service.recalculateSchedule(1L);

        assertEquals(1, first.mismatchCount());
        assertEquals(1, saved.size());
        var issue = saved.getFirst();
        assertEquals(now, issue.getCreatedAt());
        assertEquals(2, issue.getDetectedScheduleRevision());
        assertEquals(1, issue.getDetectedTemplateRevision());
        var details = mapper.readTree(issue.getDetails());
        assertEquals("2027-01-01", details.get("before").get("periodStart").asString());
        assertEquals("2027-01-15", details.get("expected").get(0).get("periodStart").asString());
        assertFalse(issue.getDetails().contains("hibernateLazyInitializer"));
        assertSame(original, current.getFirst().getDeadlineAdjustment());
        when(issues.findAllByTask_Course_IdAndIssueTypeAndDetectedScheduleRevision(1L,
                TaskIssue.Type.SCHEDULE_MISMATCH, 2)).thenReturn(saved);
        // DB 조회처럼 이미 대체된 미완료를 제외하고 현재 완료만 두어 중복 기록 판정 확인
        when(tasks.findAllLockedByCourseId(1L)).thenReturn(List.of(current.getFirst()));
        assertEquals(0, service.recalculateSchedule(1L).mismatchCount());
        verify(issues, times(1)).saveAllAndFlush(any());
    }

    // 새 주기 생성은 기존 업무 마감 변경 건수에 포함하지 않음
    @Test
    void countsOnlyExistingTodoDeadlineChanges() {
        course.changeSchedule(course.getStartDate(), LocalDate.of(2027, 4, 30));
        var result = service.recalculateSchedule(1L);
        assertEquals(1, result.createdTaskCount());
        assertEquals(0, result.deadlineChangedTaskCount());
        assertEquals(0, result.updatedTaskCount());
        assertEquals(2, current.getFirst().getScheduleRevision());
    }

    // 단일 TODO의 실제 마감이 바뀌면 같은 ID로 갱신하고 최종 마감 변경으로 집계
    @Test
    void updatesExistingSingleTaskDeadline() {
        var endTemplate = entity(new TaskTemplate(business, area, new CreateTemplateRequest(
                "1", "1", "T-end", "종료 업무", "운영", ReferenceType.COURSE_END, 0,
                null, null, null, null, null, false, 0, List.of(), List.of())), 2L);
        var value = new TaskScheduleCalculator().calculate(course.getStartDate(), course.getEndDate(),
                List.of(endTemplate), Set.of()).getFirst();
        var old = entity(new Task(course, endTemplate, 0, null, value.offset(), value.deadline()), 4L);
        when(tasks.findAllLockedByCourseId(1L)).thenReturn(List.of(old));
        when(templates.findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(1L)).thenReturn(List.of(endTemplate));
        course.changeSchedule(course.getStartDate(), LocalDate.of(2027, 4, 1));
        var result = service.recalculateSchedule(1L);
        assertEquals(1, result.updatedTaskCount());
        assertEquals(1, result.deadlineChangedTaskCount());
        assertEquals(0, result.createdTaskCount());
        assertEquals(4L, old.getId());
        assertEquals(LocalDate.of(2027, 4, 1), old.getDueDate());
    }

    // 보관 과정과 없는 과정은 업무를 잠그거나 저장하기 전에 거부
    @Test
    void refusesMissingAndArchivedCourses() {
        assertEquals(ErrorCode.NOT_FOUND,
                assertThrows(BusinessException.class, () -> service.recalculateSchedule(2L)).getErrorCode());
        ReflectionTestUtils.setField(course, "deletedAt", now);
        assertEquals(ErrorCode.CONFLICT,
                assertThrows(BusinessException.class, () -> service.recalculateSchedule(1L)).getErrorCode());
        verifyNoInteractions(tasks, issues, templates);
    }

    // 업무 저장 실패는 삼키지 않고 상위 변경 트랜잭션에 전파하며 불일치 저장은 시작하지 않음
    @Test
    void propagatesTaskPersistenceFailure() {
        course.changeSchedule(LocalDate.of(2027, 1, 15), course.getEndDate());
        when(tasks.saveAllAndFlush(any())).thenThrow(new IllegalStateException("업무 저장 실패"));
        assertThrows(IllegalStateException.class, () -> service.recalculateSchedule(1L));
        verifyNoInteractions(issues);
    }

    // 불일치 저장 실패도 전체 변경의 롤백 원인이 되도록 전파
    @Test
    void propagatesIssuePersistenceFailure() {
        current.getFirst().complete();
        course.changeSchedule(LocalDate.of(2027, 1, 15), course.getEndDate());
        when(issues.saveAllAndFlush(any())).thenThrow(new IllegalStateException("불일치 저장 실패"));
        assertThrows(IllegalStateException.class, () -> service.recalculateSchedule(1L));
    }

    // 기존 상시 업무와 완료 업무는 잘못된 재계산·대체 호출을 스스로 거부
    @Test
    void entityRejectsMutatingCompletedAndAlwaysTasks() {
        var done = current.getFirst();
        done.complete();
        assertThrows(IllegalStateException.class, done::supersede);
        assertThrows(IllegalStateException.class, () -> done.recalculate(0, 0, null, done.getDeadlineAdjustment()));
        var alwaysTemplate = entity(new TaskTemplate(business, area, new CreateTemplateRequest(
                "1", "1", "T-always", "상시 업무", null, ReferenceType.ALWAYS, null,
                null, null, null, null, null, false, 0, List.of(), List.of())), 3L);
        var always = entity(new Task(course, alwaysTemplate, 0, null, null, null), 5L);
        assertThrows(IllegalStateException.class, always::supersede);
        assertThrows(IllegalStateException.class, () -> always.recalculate(0, 0, null, null));
    }

    // 일정 무변경은 개정 번호를 올리지 않고 잘못된 일정은 원래 값을 유지
    @Test
    void courseChangesRevisionOnlyForValidActualScheduleChanges() {
        assertFalse(course.changeSchedule(course.getStartDate(), course.getEndDate()));
        assertEquals(1, course.getScheduleRevision());
        assertThrows(IllegalArgumentException.class, () -> course.changeSchedule(course.getEndDate(), course.getStartDate()));
        assertEquals(LocalDate.of(2027, 1, 1), course.getStartDate());
        assertEquals(1, course.getScheduleRevision());
    }

    // 수정 대상의 TODO만 갱신하고 DONE·REVIEWED와 다른 템플릿은 보존하며 원인별 불일치를 기록
    @Test
    void updatesOnlyChangedTemplateAndPreservesCompletedSnapshots() {
        current.getFirst().complete();
        current.get(1).complete();
        current.get(1).review();
        var originalDeadline = current.getFirst().getDeadlineAdjustment();
        var otherTemplate = entity(new TaskTemplate(business, area, new CreateTemplateRequest(
                "1", "1", "OTHER", "다른 업무", null, ReferenceType.COURSE_END,
                0, null, null, null, null, null, false, 0, null, null
        )), 2L);
        var otherValue = new TaskScheduleCalculator().calculate(course.getStartDate(), course.getEndDate(),
                List.of(otherTemplate), Set.of()).getFirst();
        var other = entity(new Task(course, otherTemplate, 0, null,
                otherValue.offset(), otherValue.deadline()), 10L);
        current.add(other);
        var otherDeadline = other.getDeadlineAdjustment();
        var patch = mapper.readValue("""
                {"version":0,"title":"변경 업무","defaultOffsetDays":3,"documentIds":["7"]}
                """, UpdateTemplateRequest.class);
        template.changeSettings(area, patch.merge(template), true);
        ReflectionTestUtils.setField(template, "version", 1L);
        var saved = new ArrayList<TaskIssue>();
        when(issues.saveAllAndFlush(any())).thenAnswer(invocation -> {
            Iterable<TaskIssue> values = invocation.getArgument(0);
            values.forEach(saved::add);
            return saved;
        });

        var result = service.recalculateTemplate(1L, template);
        assertEquals(1, result.updatedTaskCount());
        assertEquals(1, result.deadlineChangedTaskCount());
        assertEquals(0, result.createdTaskCount());
        assertEquals(0, result.supersededTaskCount());
        assertEquals(2, result.preservedCompletedTaskCount());
        assertEquals(2, result.mismatchCount());
        assertEquals("업무", current.getFirst().getTitleSnapshot());
        assertEquals("DONE", current.getFirst().getStatus());
        assertEquals("REVIEWED", current.get(1).getStatus());
        assertTrue(current.getFirst().getDocumentIds().isEmpty());
        assertTrue(current.get(1).getDocumentIds().isEmpty());
        assertEquals(Set.of(7L), current.get(2).getDocumentIds());
        assertSame(originalDeadline, current.getFirst().getDeadlineAdjustment());
        assertEquals(1, current.getFirst().getTemplateRevision());
        assertEquals("변경 업무", current.get(2).getTitleSnapshot());
        assertEquals(2, current.get(2).getTemplateRevision());
        assertEquals(1L, current.get(2).getTemplateVersion());
        assertEquals("다른 업무", other.getTitleSnapshot());
        assertSame(otherDeadline, other.getDeadlineAdjustment());
        assertEquals(1, course.getScheduleRevision());
        assertEquals(2, saved.size());
        assertTrue(saved.stream().allMatch(issue -> issue.getIssueType() == TaskIssue.Type.TEMPLATE_MISMATCH
                && issue.getDetectedTemplateRevision() == 2 && issue.getDetectedScheduleRevision() == 1));
        var details = mapper.readTree(saved.getFirst().getDetails());
        assertEquals("업무", details.get("before").get("title").asString());
        assertEquals("변경 업무", details.get("expected").get(0).get("title").asString());
        assertEquals("7", details.get("expected").get(0).get("documentIds").get(0).asString());
        when(issues.findAllByTask_Course_IdAndIssueTypeAndDetectedScheduleRevision(
                1L, TaskIssue.Type.TEMPLATE_MISMATCH, 1)).thenReturn(saved);
        assertEquals(0, service.recalculateTemplate(1L, template).mismatchCount());
        verify(issues, times(1)).saveAllAndFlush(any());
        verifyNoInteractions(templates);
        var order = inOrder(courses, tasks);
        order.verify(courses).findLockedById(1L);
        order.verify(tasks).findAllLockedByCourseId(1L);
    }

    // 태그만 변경해도 TODO는 갱신하고 완료·확인 당시 태그와 마감을 보존한다.
    @Test
    void recalculatesTagOnlyChangesAndRecordsHistoricalNames() {
        current.getFirst().complete();
        current.get(1).complete();
        current.get(1).review();
        var deadline = current.getLast().getDueDate();
        var tag = mock(TemplateTag.class);
        when(tag.getId()).thenReturn(7L);
        when(tag.getName()).thenReturn("정산");
        var patch = mapper.readValue("{\"version\":0,\"tagIds\":[\"7\"]}", UpdateTemplateRequest.class);
        template.changeSettings(area, patch.merge(template), true, List.of(tag));
        var saved = new ArrayList<TaskIssue>();
        when(issues.saveAllAndFlush(any())).thenAnswer(invocation -> {
            Iterable<TaskIssue> values = invocation.getArgument(0);
            values.forEach(saved::add);
            return saved;
        });
        var result = service.recalculateTemplate(1L, template);
        assertEquals(1, result.updatedTaskCount());
        assertEquals(0, result.deadlineChangedTaskCount());
        assertEquals(2, result.preservedCompletedTaskCount());
        assertEquals(2, result.mismatchCount());
        assertTrue(current.getFirst().getTagNamesSnapshot().isEmpty());
        assertTrue(current.get(1).getTagNamesSnapshot().isEmpty());
        assertEquals(Map.of(7L, "정산"), current.getLast().getTagNamesSnapshot());
        assertEquals(deadline, current.getLast().getDueDate());
        var details = mapper.readTree(saved.getFirst().getDetails());
        assertTrue(details.get("before").get("tags").isEmpty());
        assertEquals("정산", details.get("expected").get(0).get("tags").get("7").asString());
    }

    // 비활성화는 해당 일반 TODO만 대체하고 완료와 다른 템플릿을 유지
    @Test
    void deactivationSupersedesOnlyTargetTodos() {
        current.getFirst().complete();
        var patch = mapper.readValue("{\"version\":0,\"isActive\":false}", UpdateTemplateRequest.class);
        template.changeSettings(area, patch.merge(template), false);
        var result = service.recalculateTemplate(1L, template);
        assertEquals(2, result.supersededTaskCount());
        assertEquals(1, result.preservedCompletedTaskCount());
        assertEquals(1, result.mismatchCount());
        assertEquals(0, result.createdTaskCount());
        assertEquals(0, result.updatedTaskCount());
        assertFalse(current.getFirst().isSuperseded());
        assertTrue(current.get(1).isSuperseded());
        assertTrue(current.get(2).isSuperseded());
        assertEquals("DONE", current.getFirst().getStatus());
        var order = inOrder(tasks);
        order.verify(tasks).flush();
        order.verify(tasks).saveAllAndFlush(any());
    }

    // 상시 표시 내용은 같은 task ID에서 갱신하고 날짜·상태·메모 연결 대상은 유지
    @Test
    void refreshesAlwaysTaskWithoutReplacingMemoTarget() {
        var alwaysTemplate = entity(new TaskTemplate(business, area, new CreateTemplateRequest(
                "1", "1", "ALWAYS", "문의 기록", null, ReferenceType.ALWAYS,
                null, null, null, null, null, null, false, 0, null, null
        )), 2L);
        var always = entity(new Task(course, alwaysTemplate, 0, null, null, null), 20L);
        when(tasks.findAllLockedByCourseId(1L)).thenReturn(List.of(always));
        var patch = mapper.readValue("{\"version\":0,\"title\":\"문의함\"}", UpdateTemplateRequest.class);
        var tag = mock(TemplateTag.class);
        when(tag.getId()).thenReturn(8L);
        when(tag.getName()).thenReturn("상시");
        alwaysTemplate.changeSettings(area, patch.merge(alwaysTemplate), true, List.of(tag));
        var result = service.recalculateTemplate(1L, alwaysTemplate);
        assertEquals(1, result.updatedTaskCount());
        assertEquals(0, result.deadlineChangedTaskCount());
        assertEquals(0, result.createdTaskCount());
        assertEquals(0, result.supersededTaskCount());
        assertEquals(20L, always.getId());
        assertEquals("문의함", always.getTitleSnapshot());
        assertEquals(Map.of(8L, "상시"), always.getTagNamesSnapshot());
        assertEquals(2, always.getTemplateRevision());
        assertEquals("TODO", always.getStatus());
        assertFalse(always.isSuperseded());
        assertNull(always.getDueDate());
        assertNull(always.getDeadlineAdjustment());
        assertNull(always.getPeriodStart());
        verifyNoInteractions(issues, templates);
    }

    // DB 없이 기존 엔티티 식별자를 준비
    private static <T> T entity(T value, long id) {
        ReflectionTestUtils.setField(value, "id", id);
        return value;
    }
}
