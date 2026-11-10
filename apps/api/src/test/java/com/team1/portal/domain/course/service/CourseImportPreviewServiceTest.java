package com.team1.portal.domain.course.service;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.course.repository.CourseAssigneeRepository;
import com.team1.portal.domain.course.repository.CourseRepository;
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

class CourseImportPreviewServiceTest {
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

    // 신규·변경·동일·오류 행은 서로 배타적으로 판정하고 입력 순서를 보존
    @Test
    void classifiesRowsWithoutChangingCourses() {
        var old = course(21L, "C-old", business, org);
        var changed = course(22L, "C-change", business, org);
        existing(old, changed);
        var result = preview(row(2, Map.of()), row(3, Map.of("external_key", "C-old")),
                row(5, Map.of("external_key", "C-change", "name", "변경한 이름")),
                row(6, Map.of("external_key", "C-error", "start_date", "잘못된 날")));

        assertEquals(List.of(ADDED, UNCHANGED, CHANGED, ERROR),
                result.rows().stream().map(CourseImportPreviewService.RowPreview::disposition).toList());
        assertEquals(List.of(2, 3, 5, 6), result.rows().stream()
                .map(CourseImportPreviewService.RowPreview::rowNumber).toList());
        assertEquals("예시 과정", changed.getName());
        assertEquals(0, changed.getVersion());
        verify(courses, never()).save(any());
        verify(courses, never()).saveAndFlush(any());
        verify(assignees, never()).saveAll(any());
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

    // 기존 과정의 선택 열 생략은 정원·배정을 유지하고 빈 셀은 명시적으로 제거
    @Test
    void distinguishesOmittedColumnsFromEmptyCells() {
        var old = course(21L, "C-1", business, org);
        existing(old);
        assigned(old, person);
        var omitted = preview(row(2, Map.of())).rows().getFirst();
        var cleared = preview(row(2, Map.of("capacity", "", "assignee_area1", ""))).rows().getFirst();

        assertEquals(UNCHANGED, omitted.disposition());
        assertEquals(30, omitted.normalizedInput().capacity());
        assertEquals(List.of(6L), omitted.normalizedInput().assignments().get("area1"));
        assertEquals(CHANGED, cleared.disposition());
        assertNull(cleared.normalizedInput().capacity());
        assertTrue(cleared.normalizedInput().assignments().get("area1").isEmpty());
        assertEquals(List.of("capacity", "assignee_area1"), cleared.changes().stream()
                .map(CourseImportPreviewService.Change::field).toList());
    }

    // 없는 이메일만 제외하고 한 셀의 제외 목록을 한 경고에 모으며 정상 공동 담당은 유지
    @Test
    void excludesUnknownEmailsAndKeepsKnownAssignees() {
        var result = preview(row(4, Map.of("assignee_area1",
                "USER@example.com;missing1@example.com;missing2@example.com;user@example.com"))).rows().getFirst();

        assertEquals(ADDED, result.disposition());
        assertEquals(List.of(6L), result.normalizedInput().assignments().get("area1"));
        assertEquals(1, result.warnings().size());
        var warning = result.warnings().getFirst();
        assertEquals("4:assignee_area1:UNKNOWN_ASSIGNEE", warning.key());
        assertTrue(warning.message().contains("missing1@example.com"));
        assertTrue(warning.message().contains("missing2@example.com"));
    }

    // 같은 공동 담당의 순서·대소문자·중복만 바뀌면 변경으로 세지 않음
    @Test
    void comparesNormalizedAssignmentSets() {
        var old = course(21L, "C-1", business, org);
        existing(old);
        assigned(old, person);
        var result = preview(row(2, Map.of("assignee_area1", "USER@example.com;user@example.com"))).rows().getFirst();
        assertEquals(UNCHANGED, result.disposition());
        assertTrue(result.changes().isEmpty());
    }

    // 신규 비활성·승인 대기 및 조직·역할·영역 후보 탈락은 경고로 무시하지 않고 오류 처리
    @Test
    void rejectsKnownIneligibleUsers() {
        for (var status : UserStatus.values()) {
            var invalid = entity(new User("user@example.com", "후보 아님", status, otherOrg), 7L);
            when(users.findAllByEmailIn(anyCollection())).thenReturn(List.of(invalid));
            when(users.findEligibleAssignees(anyCollection(), anyLong(), anyLong(), any(), any()))
                    .thenReturn(List.of());
            var result = preview(row(2, Map.of("assignee_area1", "user@example.com"))).rows().getFirst();
            assertEquals(ERROR, result.disposition(), status.name());
            assertTrue(result.errors().stream().anyMatch(issue -> issue.code().equals("INVALID_ASSIGNEE")));
            assertTrue(result.warnings().isEmpty());
        }
    }

    // 기존 비활성 담당자를 그대로 유지할 수 있지만 다른 조직으로 가져갈 수는 없음
    @Test
    void preservesInactiveAssignmentOnlyWithoutOrganizationMove() {
        var inactive = entity(new User("user@example.com", "기존 담당자", UserStatus.INACTIVE, org), 6L);
        var old = course(21L, "C-1", business, org);
        existing(old);
        assigned(old, inactive);
        when(users.findAllByEmailIn(anyCollection())).thenReturn(List.of(inactive));
        when(users.findEligibleAssignees(anyCollection(), anyLong(), anyLong(), any(), any()))
                .thenReturn(List.of());
        var same = preview(row(2, Map.of("assignee_area1", "user@example.com"))).rows().getFirst();
        var moved = preview(row(2, Map.of("org_unit", "조직 2"))).rows().getFirst();

        assertEquals(UNCHANGED, same.disposition());
        assertEquals(ERROR, moved.disposition());
        assertTrue(moved.errors().stream().anyMatch(issue -> issue.field().equals("assignee_area1")));
    }

    // 조직 이동 시 생략한 배정 열도 목적지 후보 조건을 다시 검사하고 명시적 해제는 허용
    @Test
    void revalidatesOmittedAssignmentsOnOrganizationMove() {
        var old = course(21L, "C-1", business, org);
        existing(old);
        assigned(old, person);
        var invalid = preview(row(2, Map.of("org_unit", "조직 2"))).rows().getFirst();
        var cleared = preview(row(2, Map.of("org_unit", "조직 2", "assignee_area1", ""))).rows().getFirst();

        assertEquals(ERROR, invalid.disposition());
        assertEquals(CHANGED, cleared.disposition());
        assertEquals(2L, cleared.normalizedInput().orgUnitId());
        assertTrue(cleared.normalizedInput().assignments().get("area1").isEmpty());
    }

    // 생략한 배정에 비활성 영역이 있으면 입력하지 않은 열 대신 조직 이동의 차단 원인을 안내
    @Test
    void explainsOmittedInactiveAreaOnOrganizationMove() {
        var old = course(21L, "C-1", business, org);
        existing(old);
        assigned(old, person);
        ReflectionTestUtils.setField(area, "active", false);
        when(areas.findAllByActiveTrueOrderBySortOrderAscIdAsc()).thenReturn(List.of());

        var same = preview(row(2, Map.of())).rows().getFirst();
        var moved = preview(row(2, Map.of("org_unit", "조직 2"))).rows().getFirst();

        assertEquals(UNCHANGED, same.disposition());
        assertEquals(ERROR, moved.disposition());
        var error = moved.errors().getFirst();
        assertEquals("INVALID_ASSIGNEE", error.code());
        assertEquals("org_unit", error.field());
        assertEquals("조직 이동 시 유지되는 기존 배정의 영역(area1)이 비활성 상태입니다. "
                + "기존 배정을 해제한 뒤 다시 미리보기해 주세요.", error.message());
    }

    // 목적지의 정상 후보로 배정을 교체하면 조직과 배정 변경을 함께 표시
    @Test
    void acceptsOrganizationMoveWithEligibleReplacement() {
        var old = course(21L, "C-1", business, org);
        var replacement = entity(new User("new@example.com", "새 담당자", UserStatus.ACTIVE, otherOrg), 7L);
        existing(old);
        assigned(old, person);
        when(users.findAllByEmailIn(anyCollection())).thenReturn(List.of(replacement));
        when(users.findEligibleAssignees(anyCollection(), eq(2L), eq(1L), any(), any()))
                .thenReturn(List.of(replacement));
        var result = preview(row(2, Map.of("org_unit", "조직 2", "assignee_area1", "new@example.com")))
                .rows().getFirst();
        assertEquals(CHANGED, result.disposition());
        assertEquals(List.of(7L), result.normalizedInput().assignments().get("area1"));
        assertEquals(List.of("org_unit", "assignee_area1"), result.changes().stream()
                .map(CourseImportPreviewService.Change::field).toList());
    }

    // 신규·이동 목적지는 활성·미폐쇄여야 하고 기존 비활성 조직의 그대로 입력은 허용
    @Test
    void distinguishesExistingOrganizationFromNewDestination() {
        for (boolean closed : List.of(false, true)) {
            ReflectionTestUtils.setField(org, "active", false);
            ReflectionTestUtils.setField(org, "closed", closed);
            when(courses.findAllByExternalKeyIn(anyCollection())).thenReturn(List.of());
            var rejected = preview(row(2, Map.of())).rows().getFirst();
            assertEquals(ERROR, rejected.disposition());
            assertTrue(rejected.errors().stream().anyMatch(issue -> issue.field().equals("org_unit")
                    && issue.message().equals(closed
                    ? "이 조직은 폐쇄된 상태입니다." : "이 조직은 비활성 상태입니다.")));
            existing(course(21L, "C-1", business, org));
            assertEquals(UNCHANGED, preview(row(2, Map.of())).rows().getFirst().disposition());
            assertEquals(CHANGED, preview(row(2, Map.of("name", "변경한 이름")))
                    .rows().getFirst().disposition());
        }
    }

    // 존재하지 않는 조직과 업로드 이후 비활성화된 영역은 행 오류로 수집
    @Test
    void rejectsUnresolvedOrganizationAndInactiveArea() {
        var result = preview(row(2, Map.of("org_unit", "없는 조직", "assignee_area2", ""))).rows().getFirst();
        assertEquals(ERROR, result.disposition());
        assertEquals(List.of("UNKNOWN_ORG_UNIT", "INVALID_AREA"), result.errors().stream()
                .map(CourseImportRowValidator.Issue::code).toList());
    }

    // 한국 날짜 기준 종료 과정은 변경 없는 재입력만 가능하며 오늘 종료 과정은 아직 수정 가능
    @Test
    void checksEndedCourseUsingKoreanDate() {
        var ended = course(21L, "C-1", business, org);
        ReflectionTestUtils.setField(ended, "endDate", LocalDate.of(2026, 11, 9));
        existing(ended);
        var same = preview(row(2, Map.of("end_date", "2026-11-09"))).rows().getFirst();
        var changed = preview(row(2, Map.of("end_date", "2026-11-09", "name", "변경"))).rows().getFirst();
        assertEquals(UNCHANGED, same.disposition());
        assertEquals(ERROR, changed.disposition());
        assertTrue(changed.errors().stream().anyMatch(issue -> issue.code().equals("ENDED_COURSE")));
        ReflectionTestUtils.setField(ended, "endDate", LocalDate.of(2026, 11, 10));
        assertEquals(CHANGED, preview(row(2, Map.of("end_date", "2026-11-10", "name", "변경")))
                .rows().getFirst().disposition());
    }

    // 보관된 과정은 동일 입력이어도 복원·재등록할 수 없음
    @Test
    void refusesArchivedCourse() {
        var old = course(21L, "C-1", business, org);
        ReflectionTestUtils.setField(old, "deletedAt", Instant.parse("2026-11-01T00:00:00Z"));
        existing(old);
        var result = preview(row(2, Map.of())).rows().getFirst();
        assertEquals(ERROR, result.disposition());
        assertEquals("ARCHIVED_COURSE", result.errors().getFirst().code());
    }

    // 동일 파일 중복 행과 값 오류도 참조 오류·경고와 함께 보존하며 경고 키는 행마다 구별
    @Test
    void collectsValueAndReferenceIssuesAcrossDuplicateRows() {
        var result = preview(row(2, Map.of("name", "", "org_unit", "없음", "assignee_area1", "missing@example.com")),
                row(3, Map.of("assignee_area1", "missing@example.com")));
        assertEquals(List.of(ERROR, ERROR), result.rows().stream()
                .map(CourseImportPreviewService.RowPreview::disposition).toList());
        assertTrue(result.rows().getFirst().errors().stream().anyMatch(issue -> issue.code().equals("UNKNOWN_ORG_UNIT")));
        assertEquals(2, result.rows().stream().flatMap(row -> row.warnings().stream())
                .map(CourseImportPreviewService.Warning::key).distinct().count());
    }

    // 파일에 없는 같은 사업의 과정은 안내만 하고 추가·변경 행으로 세지 않음
    @Test
    void reportsMissingCoursesSeparatelyAndReusesCandidateLookup() {
        var missing = course(24L, "C-missing", business, org);
        when(courses.findAllByBusiness_IdAndDeletedAtIsNullOrderByIdAsc(1L)).thenReturn(List.of(missing));
        var result = preview(row(2, Map.of("assignee_area1", "user@example.com")),
                row(3, Map.of("external_key", "C-2", "assignee_area1", "user@example.com")));
        assertEquals(2, result.rows().size());
        assertEquals(List.of(new CourseImportPreviewService.MissingCourse(24L, "C-missing", "예시 과정")),
                result.missingCourses());
        verify(users, times(1)).findEligibleAssignees(anyCollection(), anyLong(), anyLong(), any(), any());
    }

    // 공동 담당 이메일이 많아도 조회를 나누고 정상 이메일 해석 결과를 유지
    @Test
    void boundsEmailLookupBatchSize() {
        var emails = new java.util.ArrayList<String>();
        for (int i = 0; i < 1000; i++) {
            emails.add("missing" + i + "@example.com");
        }
        emails.add(person.getEmail());
        when(users.findAllByEmailIn(anyCollection())).thenAnswer(invocation -> {
            java.util.Collection<String> batch = invocation.getArgument(0);
            assertTrue(batch.size() <= 1000);
            return batch.contains(person.getEmail()) ? List.of(person) : List.of();
        });
        var result = preview(row(2, Map.of("assignee_area1", String.join(";", emails)))).rows().getFirst();
        verify(users, times(2)).findAllByEmailIn(anyCollection());
        assertEquals(ADDED, result.disposition());
        assertEquals(List.of(6L), result.normalizedInput().assignments().get("area1"));
        assertEquals(1, result.warnings().size());
    }

    // 비활성 사업에서도 기존 과정 재입력·수정을 허용하고 신규 행만 오류로 판정
    @Test
    void distinguishesExistingCoursesFromNewRowsInInactiveBusiness() {
        ReflectionTestUtils.setField(business, "active", false);
        existing(course(21L, "C-old", business, org));
        var result = preview(
                row(2, Map.of("external_key", "C-old")),
                row(3, Map.of("external_key", "C-new"))
        );
        assertEquals(UNCHANGED, result.rows().getFirst().disposition());
        assertEquals(ERROR, result.rows().getLast().disposition());
        assertTrue(result.rows().getLast().errors().stream()
                .anyMatch(issue -> issue.code().equals("INVALID_BUSINESS")));
        assertEquals(CHANGED, preview(row(2, Map.of(
                "external_key", "C-old", "name", "변경한 이름"
        ))).rows().getFirst().disposition());
    }

    // 원래 행·배정 계획·오류·경고를 호출자가 변경할 수 없도록 보존
    @Test
    void keepsPreviewCollectionsImmutable() {
        var result = preview(row(2, Map.of("assignee_area1", "user@example.com")));
        var row = result.rows().getFirst();
        assertThrows(UnsupportedOperationException.class, () -> result.rows().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.missingCourses().clear());
        assertThrows(UnsupportedOperationException.class, () -> row.errors().clear());
        assertThrows(UnsupportedOperationException.class, () -> row.normalizedInput().assignments().clear());
        assertThrows(UnsupportedOperationException.class, () -> row.normalizedInput().assignments().get("area1").clear());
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

    // 지정 영역의 기존 공동 담당 배정을 준비
    private void assigned(Course course, User user) {
        when(assignees.findAllByCourse_IdInOrderByCourse_IdAscArea_IdAscUser_IdAsc(anyCollection()))
                .thenReturn(List.of(new CourseAssignee(course, area, user)));
    }

    // DB를 사용하지 않는 엔티티 시험에서 생성 ID를 부여
    private static <T> T entity(T value, long id) {
        ReflectionTestUtils.setField(value, "id", id);
        return value;
    }
}
