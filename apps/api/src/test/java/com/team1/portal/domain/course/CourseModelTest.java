package com.team1.portal.domain.course;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CourseAssignees;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.LengthType;
import com.team1.portal.domain.organization.entity.OrgUnit;
import jakarta.validation.Validation;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CourseModelTest {
    // T038·T039(장단기 판정 부분): 양끝 포함 179일은 단기, 180일부터 장기로 판정
    @Test
    void T038_T039_classifiesInclusiveLengthBoundary() {
        LocalDate start = LocalDate.of(2027, 1, 1);
        assertEquals(LengthType.SHORT, LengthType.from(start, start.plusDays(178)));
        assertEquals(LengthType.LONG, LengthType.from(start, start.plusDays(179)));
        assertEquals(LengthType.LONG, LengthType.from(start, start.plusDays(180)));
        assertEquals(LengthType.SHORT, LengthType.from(start, start));
    }

    // 윤일도 달력 일수에 포함하고 연도를 넘는 기간도 같은 경계 적용
    @Test
    void includesLeapDayAndYearBoundary() {
        LocalDate leapStart = LocalDate.of(2028, 1, 1);
        assertEquals(LengthType.SHORT, LengthType.from(leapStart, LocalDate.of(2028, 6, 27)));
        assertEquals(LengthType.LONG, LengthType.from(leapStart, LocalDate.of(2028, 6, 28)));
        LocalDate yearStart = LocalDate.of(2027, 11, 1);
        assertEquals(LengthType.LONG, LengthType.from(yearStart, yearStart.plusDays(179)));
    }

    // 역전된 날짜와 누락 날짜로 장단기를 계산하지 않음
    @Test
    void rejectsInvalidPeriod() {
        LocalDate day = LocalDate.of(2027, 1, 1);
        assertThrows(IllegalArgumentException.class, () -> LengthType.from(day, day.minusDays(1)));
        assertThrows(NullPointerException.class, () -> LengthType.from(null, day));
        assertThrows(NullPointerException.class, () -> LengthType.from(day, null));
    }

    // 신규 과정의 장단기·일정 개정·버전은 서버 기본값 사용
    @Test
    void initializesCourseWithServerDefaults() {
        var course = new Course(
                new Business("사업", 0, true),
                new OrgUnit("조직", 0, true, false),
                request(null, null)
        );
        assertEquals("C-1", course.getExternalKey());
        assertEquals("과정", course.getName());
        assertEquals(LengthType.SHORT, course.getLengthType());
        assertEquals(1, course.getScheduleRevision());
        assertEquals(0, course.getVersion());
        assertNull(course.getCapacity());
        assertNull(course.getDeletedAt());
        assertNull(course.getLastImportedAt());
    }

    // 배정 생략·미배정 영역·정원 0은 허용
    @Test
    void allowsUnassignedCourseAndZeroCapacity() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertTrue(validator.validate(request(null, null)).isEmpty());
            assertTrue(validator.validate(request(List.of(new CourseAssignees("1", List.of())), 0)).isEmpty());
        }
    }

    // null 배정 항목과 잘못된 중첩 ID·정원은 필드 경로로 검증
    @Test
    void rejectsInvalidNestedInput() {
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            var assignments = new ArrayList<CourseAssignees>();
            assignments.add(null);
            assertFalse(validator.validate(request(assignments, 0)).isEmpty());
            assertFalse(validator.validate(request(List.of(new CourseAssignees("0", List.of("abc"))), -1)).isEmpty());
            var errors = validator.validate(request(List.of(new CourseAssignees("1", null)), 0));
            assertTrue(errors.stream().anyMatch(error -> error.getPropertyPath().toString().equals("assignees[0].userIds")));
        }
    }

    // 호출자가 목록을 변경해도 등록 당시 배정 입력은 바뀌지 않음
    @Test
    void copiesAssignmentCollections() {
        var users = new ArrayList<>(List.of("3", "4"));
        var assignment = new CourseAssignees("1", users);
        var assignments = new ArrayList<>(List.of(assignment));
        var request = request(assignments, null);
        users.clear();
        assignments.clear();
        assertEquals(List.of("3", "4"), request.assignees().getFirst().userIds());
        assertThrows(UnsupportedOperationException.class, () -> request.assignees().clear());
        assertThrows(UnsupportedOperationException.class, () -> assignment.userIds().clear());
    }

    // 공통 시험 입력을 생성하며 배정과 정원만 케이스별 지정
    private static CreateCourseRequest request(
            List<CourseAssignees> assignees, // 영역별 배정 입력
            Integer capacity // 정원 입력
    ) {
        return new CreateCourseRequest(
                "1",
                " C-1 ",
                "2",
                " 과정 ",
                LocalDate.of(2027, 1, 31),
                LocalDate.of(2027, 3, 31),
                capacity,
                assignees
        );
    }
}
