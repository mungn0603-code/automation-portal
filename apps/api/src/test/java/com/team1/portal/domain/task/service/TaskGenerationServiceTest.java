package com.team1.portal.domain.task.service;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.template.repository.TaskTemplateRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;

class TaskGenerationServiceTest {
    private final TaskTemplateRepository templates = mock(TaskTemplateRepository.class);
    private final HolidayRepository holidays = mock(HolidayRepository.class);
    private final TaskRepository tasks = mock(TaskRepository.class);
    private final TaskGenerationService service = new TaskGenerationService(templates, holidays, tasks);
    private final Business business = new Business("사업", 0, true);
    private final Area area = new Area("A", "영역", 0, true, false);

    // 명세의 1/31~3/31 두 주기에 단일 두 건을 더해 총 네 건 생성
    @Test
    void generatesFourTasksForContractExample() {
        var course = course("2027-01-31", "2027-03-31");
        when(templates.findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(1L)).thenReturn(List.of(
                template(ReferenceType.MONTH_END, 7, null, null),
                template(ReferenceType.COURSE_START, 0, null, null),
                template(ReferenceType.COURSE_END, 0, null, null)
        ));
        when(holidays.findHolidayDates()).thenReturn(Set.of());
        assertEquals(4, service.generate(course));
        var generated = saved();
        assertEquals(LocalDate.of(2027, 1, 31), generated.get(0).getPeriodStart());
        assertEquals(LocalDate.of(2027, 2, 28), generated.get(0).getPeriodEnd());
        assertEquals(1, generated.get(0).getOccurrenceNo());
        assertEquals(LocalDate.of(2027, 3, 1), generated.get(1).getPeriodStart());
        assertEquals(LocalDate.of(2027, 3, 31), generated.get(1).getPeriodEnd());
        assertEquals(LocalDate.of(2027, 4, 7), generated.get(1).getDueDate());
        assertEquals(2, generated.get(1).getOccurrenceNo());
        assertEquals(0, generated.get(2).getOccurrenceNo());
        assertNull(generated.get(2).getPeriodStart());
        assertEquals("TODO", generated.get(0).getStatus());
        assertEquals(1, generated.get(0).getTemplateRevision());
        assertEquals(0L, generated.get(0).getTemplateVersion());
    }

    // 단기는 조건별 값 우선, 장기 값이 없으면 기본값 사용
    @Test
    void appliesConditionalOffsetBeforeDefault() {
        var template = template(ReferenceType.COURSE_START, -2, null, -7);
        when(templates.findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(1L)).thenReturn(List.of(template));
        when(holidays.findHolidayDates()).thenReturn(Set.of());
        service.generate(course("2027-01-31", "2027-03-31"));
        assertEquals(-7, saved().getFirst().getOffsetDaysSnapshot());
        clearInvocations(tasks);
        service.generate(course("2027-01-01", "2027-12-31"));
        assertEquals(-2, saved().getFirst().getOffsetDaysSnapshot());
    }

    // 시작일 마감이 주말·휴일을 피한 당시 보정 상세를 보존
    @Test
    void preservesWeekendAndHolidayAdjustment() {
        when(templates.findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(1L))
                .thenReturn(List.of(template(ReferenceType.COURSE_START, 0, null, null)));
        when(holidays.findHolidayDates()).thenReturn(Set.of(LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 3)));
        service.generate(course("2026-10-05", "2026-10-31"));
        Task task = saved().getFirst();
        assertEquals(LocalDate.of(2026, 10, 5), task.getRawDueDate());
        assertEquals(LocalDate.of(2026, 10, 2), task.getDueDate());
        assertEquals(3, task.getDeadlineAdjustment().shiftedDays());
        assertEquals(3, task.getDeadlineAdjustment().shiftDetails().size());
        assertEquals(2, task.getDeadlineAdjustment().shiftDetails().get(2).reasons().size());
        assertEquals("HOLIDAY,WEEKEND", task.getShiftReason());
        assertEquals("업무", task.getTitleSnapshot());
        assertTrue(task.isRequiresReviewSnapshot());
        assertSame(area, task.getArea());
    }

    // 담당자가 없는 과정도 상시 업무를 마감 없이 한 건 생성
    @Test
    void generatesAlwaysWithoutDeadline() {
        when(templates.findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(1L))
                .thenReturn(List.of(template(ReferenceType.ALWAYS, null, null, null)));
        when(holidays.findHolidayDates()).thenReturn(Set.of());
        assertEquals(1, service.generate(course("2027-01-31", "2027-03-31")));
        var task = saved().getFirst();
        assertNull(task.getRawDueDate());
        assertNull(task.getDueDate());
        assertNull(task.getDeadlineAdjustment());
        assertNull(task.getOffsetDaysSnapshot());
        assertFalse(task.isRequiresReviewSnapshot());
        assertEquals(0, task.getOccurrenceNo());
    }

    // 템플릿이 없으면 휴일·업무 저장 쿼리 없이 0 반환
    @Test
    void returnsZeroWithoutTemplates() {
        when(templates.findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(1L)).thenReturn(List.of());
        assertEquals(0, service.generate(course("2027-01-31", "2027-03-31")));
        verifyNoInteractions(tasks, holidays);
    }

    // 업무 저장 예외를 삼키지 않아 등록 트랜잭션에 전파
    @Test
    void propagatesTaskPersistenceFailure() {
        when(templates.findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(1L))
                .thenReturn(List.of(template(ReferenceType.COURSE_END, 0, null, null)));
        when(holidays.findHolidayDates()).thenReturn(Set.of());
        when(tasks.saveAllAndFlush(anyList())).thenThrow(new IllegalStateException("저장 실패"));
        assertThrows(IllegalStateException.class, () -> service.generate(course("2027-01-31", "2027-03-31")));
    }

    // 저장 직전 업무 목록을 캡처해 실제 생성값 검사
    @SuppressWarnings("unchecked")
    private List<Task> saved() {
        var captor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(tasks).saveAllAndFlush(captor.capture());
        return (List<Task>) captor.getValue();
    }

    // 배정 없는 과정 입력으로 생성기를 시험
    private Course course(String start, String end) {
        ReflectionTestUtils.setField(business, "id", 1L);
        return new Course(
                business, new OrgUnit("조직", 0, true, false),
                new CreateCourseRequest("1", "C1", "1", "과정", LocalDate.parse(start), LocalDate.parse(end), null, List.of())
        );
    }

    // 기준일과 기본·장단기 오프셋을 가진 템플릿 생성
    private TaskTemplate template(
            ReferenceType reference, // 날짜 기준 또는 상시
            Integer common, // 기본 오프셋
            Integer longDays, // 장기 우선값
            Integer shortDays // 단기 우선값
    ) {
        return new TaskTemplate(business, area, new CreateTemplateRequest(
                "1", "1", "T1", "업무", "준비", reference, common, longDays, shortDays,
                "담당자", "시스템", "설명", reference != ReferenceType.ALWAYS, 0, List.of(), List.of()
        ));
    }
}
