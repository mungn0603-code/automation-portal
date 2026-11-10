package com.team1.portal.acceptance.custom.task;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.calendar.repository.HolidayRepository;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.LengthType;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.entity.Task;
import com.team1.portal.domain.task.repository.TaskRepository;
import com.team1.portal.domain.task.service.TaskGenerationService;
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
import static org.mockito.Mockito.*;

class CustomTaskGenerationServiceTest {

    private final TaskTemplateRepository templates = mock(TaskTemplateRepository.class);
    private final HolidayRepository holidays = mock(HolidayRepository.class);
    private final TaskRepository tasks = mock(TaskRepository.class);
    private final TaskGenerationService service = new TaskGenerationService(templates, holidays, tasks);
    private final Business business = new Business("사업", 0, true);
    private final Area area = new Area("A", "영역", 0, true, false);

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

    // 저장 직전 업무 목록을 캡처해 실제 생성값 검사
    @SuppressWarnings("unchecked")
    private List<Task> saved() {
        var captor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(tasks).saveAllAndFlush(captor.capture());
        return (List<Task>) captor.getValue();
    }
}
