package com.team1.portal.domain.task.service;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.LengthType;
import com.team1.portal.domain.calendar.service.ShiftReason;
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

    // 시작일 기준 마감이 날짜 범위를 넘으면 startDate 오류이며 저장하지 않음
    @Test
    void reportsStartDateForStartBasedOverflow() {
        assertOverflowField(ReferenceType.COURSE_START, "startDate");
    }

    // 종료일 기준 마감이 날짜 범위를 넘으면 endDate 오류이며 저장하지 않음
    @Test
    void reportsEndDateForEndBasedOverflow() {
        assertOverflowField(ReferenceType.COURSE_END, "endDate");
    }

    // 월 주기 계산이 날짜 범위를 넘으면 endDate 오류이며 저장하지 않음
    @Test
    void reportsEndDateForMonthlyCycleOverflow() {
        assertOverflowField(ReferenceType.MONTH_END, "endDate");
    }

    // 계산 불가능한 날짜 오류를 해당 기준 필드로 변환하는지 검증
    private void assertOverflowField(ReferenceType type, String field) {
        var course = course(LocalDate.MAX.toString(), LocalDate.MAX.toString());
        when(templates.findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(1L))
                .thenReturn(List.of(template(type, 1, null, null)));
        when(holidays.findHolidayDates()).thenReturn(Set.of());
        var error = assertThrows(com.team1.portal.global.exception.BusinessException.class,
                () -> service.generate(course));
        assertEquals(com.team1.portal.global.exception.ErrorCode.VALIDATION_ERROR, error.getErrorCode());
        assertEquals(field, error.getFieldErrors().getFirst().field());
        verifyNoInteractions(tasks);
    }

    // T040: 1/31~3/31의 마지막 월 주기 마감 4/7을 생성하고 단일 두 건과 합계 4건 확인
    // 2027-01-31 ~ 2027-03-31 과정, "월 주기 종료일 + 7일" 템플릿 - 마지막 주기 할 일 생성, 마감 2027-04-07
    @Test
    void T040_generatesFourTasksForContractExample() {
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

    // T038: 양끝 포함 180일 과정은 장기이며 longOffsetDays를 우선 적용
    // | T038 | 2027-01-01~06-29, 기본-2/장기-14/단기-7 | LONG, 선택 오프셋-14 |
    // 과정 2027-01-01 ~ 2027-06-29 (180일)	- 장기, offset_long 적용
    @Test
    void T038_longOffsetAt180Days() {
        assertBoundaryOffset("2027-06-29", LengthType.LONG, -14);
    }

    // T039: 양끝 포함 179일 과정은 단기이며 shortOffsetDays를 우선 적용
    // | T039 | 2027-01-01~06-28, 기본-2/장기-14/단기-7 | SHORT, 선택 오프셋-7 |
    // 과정 2027-01-01 ~ 2027-06-28 (179일) - 단기, offset_short 적용
    @Test
    void T039_shortOffsetAt179Days() {
        assertBoundaryOffset("2027-06-28", LengthType.SHORT, -7);
    }

    // T041: 종료일 뒤의 주말 마감도 생성하고 이전 영업일로 보정
    // | T041 | 1/31~3/31, 월 주기+3 | raw4/3(토), due4/2(금), 주기종료3/31 유지 |
    // 마지막 주기 마감이 종료일 뒤 주말에 걸림 - 생성하고 전 영업일로 당김
    @Test
    void T041_shiftsLastWeekendDeadlineAfterCourseEnd() {
        when(templates.findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(1L))
                .thenReturn(List.of(template(ReferenceType.MONTH_END, 3, null, null)));
        when(holidays.findHolidayDates()).thenReturn(Set.of());
        assertEquals(2, service.generate(course("2027-01-31", "2027-03-31")));
        var last = saved().getLast();
        assertEquals(LocalDate.of(2027, 3, 31), last.getPeriodEnd());
        assertEquals(LocalDate.of(2027, 4, 3), last.getRawDueDate());
        assertEquals(LocalDate.of(2027, 4, 2), last.getDueDate());
        assertEquals(Set.of(ShiftReason.WEEKEND), last.getDeadlineAdjustment().shiftReasons());
    }

    // 경계 날짜의 장단기와 생성 업무에 실제 선택한 오프셋을 함께 확인
    private void assertBoundaryOffset(
            String endDate, // 179일 또는180일의 종료일
            LengthType expectedLength, // 기대 장단기
            int expectedOffset // 선택해야 하는 오프셋
    ) {
        when(templates.findAllByBusiness_IdAndActiveTrueOrderBySortOrderAscIdAsc(1L))
                .thenReturn(List.of(template(ReferenceType.COURSE_START, -2, -14, -7)));
        when(holidays.findHolidayDates()).thenReturn(Set.of());
        var course = course("2027-01-01", endDate);
        assertEquals(expectedLength, course.getLengthType());
        assertEquals(1, service.generate(course));
        assertEquals(expectedOffset, saved().getFirst().getOffsetDaysSnapshot());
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
