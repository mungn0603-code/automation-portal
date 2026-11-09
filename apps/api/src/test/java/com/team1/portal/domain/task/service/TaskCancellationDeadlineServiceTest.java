package com.team1.portal.domain.task.service;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.calendar.service.BusinessDayCalculator;
import com.team1.portal.domain.calendar.service.MonthlyCycle;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.LengthType;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TaskCancellationDeadlineServiceTest {
    private final HolidayRepository holidays = mock(HolidayRepository.class);
    private final TaskCancellationDeadlineService service = new TaskCancellationDeadlineService(holidays);

    // 변경된 일정·장기 오프셋·휴일을 쓰고 계산만으로 완료 당시 마감은 바꾸지 않음
    @Test
    void usesCurrentScheduleTemplateAndHolidays() {
        var task = task(ReferenceType.COURSE_END, 0);
        var previous = task.getDueDate();
        ReflectionTestUtils.setField(task.getCourse(), "endDate", LocalDate.of(2027, 8, 1));
        ReflectionTestUtils.setField(task.getCourse(), "lengthType", LengthType.LONG);
        ReflectionTestUtils.setField(task.getTemplate(), "longOffsetDays", 1);
        when(holidays.findHolidayDates()).thenReturn(Set.of(LocalDate.of(2027, 8, 2)));
        var result = service.calculate(task);
        assertEquals(1, result.offset());
        assertEquals(LocalDate.of(2027, 8, 2), result.deadline().rawDueDate());
        assertEquals(LocalDate.of(2027, 7, 30), result.deadline().dueDate());
        assertEquals(3, result.deadline().shiftedDays());
        assertEquals(previous, task.getDueDate());
    }

    // 월 주기는 현재 기간으로 계산하고 마지막 주기 마감이 종료일 뒤여도 당기지 않음
    @Test
    void recalculatesMonthlyCycleWithoutClampingDeadlineToCourseEnd() {
        var task = task(ReferenceType.MONTH_END, 3);
        ReflectionTestUtils.setField(task.getCourse(), "endDate", LocalDate.of(2027, 3, 20));
        ReflectionTestUtils.setField(task.getTemplate(), "defaultOffsetDays", 5);
        when(holidays.findHolidayDates()).thenReturn(Set.of());
        var result = service.calculate(task);
        assertEquals(LocalDate.of(2027, 3, 1), result.cycle().startDate());
        assertEquals(LocalDate.of(2027, 3, 20), result.cycle().endDate());
        assertEquals(LocalDate.of(2027, 3, 25), result.deadline().dueDate());
    }

    // 같은 기간이 새 일정에서 다른 번호가 되어도 실제 기간으로 찾아 계산
    @Test
    void findsSamePeriodAfterOccurrenceNumberChanges() {
        var task = task(ReferenceType.MONTH_END, 3);
        ReflectionTestUtils.setField(task.getCourse(), "startDate", LocalDate.of(2027, 2, 1));
        when(holidays.findHolidayDates()).thenReturn(Set.of());
        var result = service.calculate(task);
        assertEquals(LocalDate.of(2027, 3, 1), result.cycle().startDate());
        assertEquals(LocalDate.of(2027, 3, 31), result.cycle().endDate());
        assertEquals(2, result.occurrence());
    }

    // 예전 한 기간이 새 기간 여러 개와 겹치면 번호로 임의 선택하지 않음
    @Test
    void rejectsAmbiguousPeriodInsteadOfChoosingOldOccurrenceNumber() {
        var task = task(ReferenceType.MONTH_END, 2);
        ReflectionTestUtils.setField(task.getCourse(), "startDate", LocalDate.of(2027, 1, 15));
        assertConflict(task);
    }

    // 현재 일정에서 사라진 월 회차와 기준 종류 변경은 재구성 필요 충돌로 유지
    @Test
    void rejectsUnmappableOccurrenceAndChangedReferenceType() {
        var task = task(ReferenceType.MONTH_END, 3);
        ReflectionTestUtils.setField(task.getCourse(), "endDate", LocalDate.of(2027, 1, 20));
        assertConflict(task);
        var single = task(ReferenceType.COURSE_START, 0);
        ReflectionTestUtils.setField(single.getTemplate(), "referenceType", ReferenceType.COURSE_END);
        assertConflict(single);
    }

    // 비활성 템플릿도 기존 업무 취소는 허용하고 과거 마감 복원 대신 현재 규칙으로 계산
    @Test
    void inactiveTemplateUsesCurrentRulesWithoutBlockingCancellation() {
        var task = task(ReferenceType.COURSE_END, 0);
        var previous = task.getDueDate();
        task.complete();
        ReflectionTestUtils.setField(task.getTemplate(), "active", false);
        ReflectionTestUtils.setField(task.getTemplate(), "defaultOffsetDays", 2);
        ReflectionTestUtils.setField(task.getTemplate(), "title", "변경된 업무");
        ReflectionTestUtils.setField(task.getTemplate(), "requiresReview", false);
        when(holidays.findHolidayDates()).thenReturn(Set.of());

        var result = service.calculate(task);

        assertEquals(2, result.offset());
        assertEquals(LocalDate.of(2027, 4, 2), result.deadline().rawDueDate());
        assertEquals(previous, task.getDueDate());
        assertEquals("DONE", task.getStatus());
        task.cancelCompletion(result.offset(), result.occurrence(), result.cycle(), result.deadline());
        assertEquals("TODO", task.getStatus());
        assertEquals("변경된 업무", task.getTitleSnapshot());
        assertFalse(task.isRequiresReviewSnapshot());
        assertEquals(2, task.getOffsetDaysSnapshot());
        assertEquals(result.deadline().dueDate(), task.getDueDate());
    }

    // 날짜 범위를 넘는 계산은 상태를 수정하지 않고 충돌로 반환
    @Test
    void rejectsDateOverflowWithoutChangingSnapshot() {
        var task = task(ReferenceType.COURSE_END, 0);
        var previous = task.getDueDate();
        ReflectionTestUtils.setField(task.getCourse(), "endDate", LocalDate.MAX);
        ReflectionTestUtils.setField(task.getTemplate(), "defaultOffsetDays", 1);
        when(holidays.findHolidayDates()).thenReturn(Set.of());
        assertConflict(task);
        assertEquals(previous, task.getDueDate());
    }

    // 과거 계산 결과를 가진 단일 또는 월 주기 업무 생성
    private Task task(ReferenceType type, int occurrence) {
        var business = new Business("사업", 0, true);
        var org = new OrgUnit("조직", 0, true, false);
        var area = new Area("A", "영역", 0, true, false);
        var course = new Course(business, org, new CreateCourseRequest(
                "1", "C1", "1", "과정", LocalDate.of(2027, 1, 1), LocalDate.of(2027, 3, 31), null, List.of()));
        var template = new TaskTemplate(business, area, new CreateTemplateRequest(
                "1", "2", "T1", "업무", null, type, 0, null, null, null, null, null,
                true, 0, List.of(), List.of()));
        var cycle = type == ReferenceType.MONTH_END
                ? new MonthlyCycle(LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 31)) : null;
        return new Task(course, template, occurrence, cycle, 0,
                new BusinessDayCalculator().calculate(LocalDate.of(2027, 1, 1), 0, Set.of()));
    }

    // 계산할 수 없는 현재 규칙의 공통 충돌 코드 확인
    private void assertConflict(Task task) {
        assertEquals(ErrorCode.CONFLICT,
                assertThrows(BusinessException.class, () -> service.calculate(task)).getErrorCode());
    }
}
