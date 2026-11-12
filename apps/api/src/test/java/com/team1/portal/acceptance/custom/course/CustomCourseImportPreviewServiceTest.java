package com.team1.portal.acceptance.custom.course;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
import com.team1.portal.domain.course.service.CourseImportCsvReader;
import com.team1.portal.domain.course.service.CourseImportPreviewService;
import com.team1.portal.domain.course.service.CourseImportRowValidator;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.team1.portal.domain.course.entity.CourseImportRow.Disposition.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CustomCourseImportPreviewServiceTest {

    private final CourseRepository courses = mock(CourseRepository.class);
    private final CourseAssigneeRepository assignees = mock(CourseAssigneeRepository.class);
    private final OrgUnitRepository organizations = mock(OrgUnitRepository.class);
    private final AreaRepository areas = mock(AreaRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final Business business = entity(new Business("사업 1", 0, true), 1L);
    private final OrgUnit org = entity(new OrgUnit("조직 1", 0, true, false), 1L);
    private final OrgUnit otherOrg = entity(new OrgUnit("조직 2", 0, true, false), 2L);
    private final Area area = entity(new Area("area1", "영역 1", 0, true, false), 1L);
    private final User person = entity(new User("user@example.com", "담당자", UserStatus.ACTIVE, org), 6L);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-09T15:00:00Z"), ZoneOffset.UTC);
    private final CourseImportPreviewService service = new CourseImportPreviewService(
            new CourseImportRowValidator(), courses, assignees, organizations, areas, users, clock);

    // 파일 단위 참조 조회는 메모리 객체로 대체하며 DB 저장은 수행하지 않음
    @BeforeEach
    void references() {
        when(organizations.findAllByNameIn(anyCollection())).thenReturn(List.of(org, otherOrg));
        when(areas.findAllByActiveTrueOrderBySortOrderAscIdAsc()).thenReturn(List.of(area));
        when(users.findAllByEmailIn(anyCollection())).thenReturn(List.of(person));
        when(users.findEligibleAssignees(anyCollection(), eq(1L), eq(1L), any(), any()))
                .thenReturn(List.of(person));
    }

    // T044: 다른 사업의 충돌은 ID·버전·변경 전 값·배정을 노출하지 않음
    // 다른 사업에 같은 외부 키가 있는 과정을 CSV로 가져오기 - 오류, 미리보기에 사유 표시 (같은 사업 기존 키는 갱신)
    @Test
    void T044_rejectsForeignExternalKeyWithoutExposingCourseDetails() {
        var foreignBusiness = entity(new Business("다른 사업", 0, true), 2L);
        var foreign = course(99L, "C-1", foreignBusiness, org);
        existing(foreign);
        var result = preview(row(2, Map.of())).rows().getFirst();

        assertEquals(ERROR, result.disposition());
        assertNull(result.courseId());
        assertNull(result.courseVersion());
        assertNull(result.normalizedInput().orgUnitId());
        assertTrue(result.normalizedInput().assignments().isEmpty());
        assertTrue(result.changes().isEmpty());
        assertEquals("EXTERNAL_KEY_CONFLICT", result.errors().getFirst().code());
        verifyNoInteractions(assignees);
    }

    // 파서 출력과 같은 단일 파일로 미리보기 판정을 요청
    private CourseImportPreviewService.Preview preview(CourseImportCsvReader.Row... rows) {
        return service.preview(business, new CourseImportCsvReader.ParsedCsv(
                List.copyOf(rows[0].values().keySet()), List.of(rows)));
    }

    // 필수 입력은 기존 과정과 같게 두고 시험할 열만 교체
    private CourseImportCsvReader.Row row(int number, Map<String, String> overrides) {
        var values = new LinkedHashMap<>(Map.of(
                "external_key", "C-1", "business", "사업 1", "name", "예시 과정",
                "start_date", "2026-11-01", "end_date", "2027-03-31", "org_unit", "조직 1"));
        values.putAll(overrides);
        return new CourseImportCsvReader.Row(number, values);
    }

    // 저장된 과정과 같은 엔티티를 만들고 테스트용 ID만 부여
    private Course course(long id, String key, Business owner, OrgUnit organization) {
        return entity(new Course(owner, organization, new CreateCourseRequest(
                owner.getId().toString(), key, organization.getId().toString(), "예시 과정",
                LocalDate.of(2026, 11, 1), LocalDate.of(2027, 3, 31), 30, List.of())), id);
    }

    // 외부 키와 사업별 기존 과정 조회를 준비
    private void existing(Course... values) {
        when(courses.findAllByExternalKeyIn(anyCollection())).thenReturn(List.of(values));
        when(courses.findAllByBusiness_IdAndDeletedAtIsNullOrderByIdAsc(1L)).thenReturn(List.of(values).stream()
                .filter(course -> course.getBusiness().getId().equals(1L) && course.getDeletedAt() == null).toList());
    }

    // DB를 사용하지 않는 엔티티 시험에서 생성 ID를 부여
    private static <T> T entity(T value, long id) {
        ReflectionTestUtils.setField(value, "id", id);
        return value;
    }
}
