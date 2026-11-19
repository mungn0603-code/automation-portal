package com.team1.portal.domain.course.service;

import com.team1.portal.domain.course.dto.CourseListFilter;
import com.team1.portal.domain.course.dto.CourseListFilter.ProgressStatus;
import com.team1.portal.domain.course.entity.CourseAssignee;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.template.entity.TaskTemplate;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.Clock;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class CourseListPersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private CourseService service;

    @Autowired
    private Clock clock;

    private Business business;
    private OrgUnit organization;
    private long firstId;
    private long lastId;
    private long archivedId;

    // 사업·조직·보관 여부가 다른 과정을 준비하고 시험 뒤 전체 롤백한다.
    @BeforeEach
    void setUp() {
        String key = UUID.randomUUID().toString();
        business = new Business("목록 " + key, 0, true);
        var otherBusiness = new Business("다른 사업 " + key, 0, true);
        organization = new OrgUnit("종료 조직 " + key, 0, false, true);
        var otherOrganization = new OrgUnit("다른 조직 " + key, 0, true, false);
        for (var entity : List.of(business, otherBusiness, organization, otherOrganization)) {
            em.persist(entity);
        }
        firstId = save(business, organization, key + "-EXTERNAL-MATCH", "교육 %_ A", false);
        save(business, otherOrganization, key + "-DEF", "다른 과정", false);
        lastId = save(business, otherOrganization, key + "-GHI", "교육 B", false);
        save(otherBusiness, organization, key + "-other-EXTERNAL-MATCH", "교육 %_ 타 사업", false);
        archivedId = save(business, organization, key + "-archived-EXTERNAL-MATCH", "교육 %_ 보관", true);
        em.flush();
    }

    // 이름·외부 키·문자 그대로 검색과 조직 조건을 페이지보다 먼저 적용한다.
    @ParameterizedTest
    @CsvSource({",false,3,,,false", "'  교육  ',false,2,,,false", "eXtErNaL-mAtCh,false,1,,,false",
            "%_,false,1,,,false", "없는 이름,false,0,,,false", "교육,true,1,,,false",
            ",false,3,false,false,false", ",false,0,true,,false", ",false,1,,,true",
            "교육,true,1,,,true", "없는 이름,false,0,,,true"})
    void filtersBeforeCountingAndPaging(
            String q, boolean filterOrganization, int total, Boolean unassigned, Boolean review, boolean archived
    ) {
        var admin = new AuthResponse.UserInfo(
                "1", "admin@example.com", "관리자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null))
        );
        String organizationId = filterOrganization ? organization.getId().toString() : null;
        var filter = new CourseListFilter(q, organizationId, null, unassigned, null, review);
        String state = archived ? "archived" : "active";
        var page = service.list(admin, business.getId().toString(), 0, 1, filter, state);
        assertEquals(total, page.totalElements());
        assertEquals(total, page.totalPages());
        if (total == 0) {
            assertTrue(page.items().isEmpty());
        } else {
            assertEquals(1, page.items().size());
            var course = page.items().getFirst();
            assertEquals(Long.toString(archived ? archivedId : total == 1 ? firstId : lastId), course.id());
            assertEquals(archived, course.archivedAt() != null);
            if (archived) {
                assertTrue(course.isReadOnly());
            }
        }
        var outside = service.list(admin, business.getId().toString(), total, 1, filter, state);
        assertTrue(outside.items().isEmpty());
        assertEquals(total, outside.totalElements());
    }

    // KST 시작일·종료일 당일과 하루짜리 과정은 진행 중이며 전후 날짜는 예정·종료로 구분한다.
    @ParameterizedTest
    @CsvSource({"UPCOMING,1", "ONGOING,3", "ENDED,1"})
    void filtersProgressAtInclusiveDateBoundaries(ProgressStatus progress, int expected) {
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")));
        String key = "progress-" + UUID.randomUUID();
        var dates = List.of(
                List.of(today.minusDays(10), today.minusDays(1)),
                List.of(today.minusDays(10), today),
                List.of(today, today.plusDays(10)),
                List.of(today, today),
                List.of(today.plusDays(1), today.plusDays(10))
        );
        for (int index = 0; index < dates.size(); index++) {
            em.persist(new Course(business, organization, new CreateCourseRequest(
                    business.getId().toString(), key + index, organization.getId().toString(), key,
                    dates.get(index).getFirst(), dates.get(index).getLast(), 10, List.of()
            )));
        }
        em.flush();
        var filter = new CourseListFilter(key, organization.getId().toString(), progress, null, null, null);
        var page = service.list(admin(), business.getId().toString(), 0, 1, filter);
        assertEquals(expected, page.totalElements());
        assertEquals(expected, page.totalPages());
        var course = page.items().getFirst();
        switch (progress) {
            case UPCOMING -> assertTrue(course.startDate().isAfter(today));
            case ONGOING -> assertTrue(!course.startDate().isAfter(today) && !course.endDate().isBefore(today));
            case ENDED -> assertTrue(course.endDate().isBefore(today));
        }
    }

    // 미배정·비활성 담당자의 OR 체크박스와 개별 true·false·AND 조건을 페이지 전에 적용한다.
    @ParameterizedTest
    @CsvSource({"true,,,0;5,true", "false,,,1;2;3;4,true", ",true,,2;3;5,true", ",false,,0;1;4,true",
            ",,true,0;2;3;5,true", ",,false,1;4,true", "true,true,,5,true", "false,false,true,,true",
            "true,,false,,true", ",,true,2;3;5,false", "true,,,,false"})
    void filtersAssignmentReviewWithoutCountingPendingAsInactive(
            Boolean unassigned, Boolean inactive, Boolean review, String expectedIndexes, boolean hasActiveTemplate
    ) {
        String key = "af-" + UUID.randomUUID().toString().replace("-", "");
        var area = new Area(key, "배정 영역 " + key, 0, true, false);
        var inactiveArea = new Area(key + "-inactive", "비활성 영역 " + key, 1, false, false);
        var ignoredArea = new Area(key + "-ignored", "템플릿 비활성 영역 " + key, 2, true, false);
        em.persist(area);
        em.persist(inactiveArea);
        em.persist(ignoredArea);
        // 같은 영역의 복수 템플릿은 미배정 과정 수를 중복 집계하지 않는다.
        template(area, key + "-1", hasActiveTemplate);
        template(area, key + "-2", hasActiveTemplate);
        template(inactiveArea, key + "-3", true);
        template(ignoredArea, key + "-4", false);
        var activeUser = new User(key + "-active@example.com", "활성", UserStatus.ACTIVE, organization);
        var inactiveUser = new User(key + "-inactive@example.com", "비활성", UserStatus.INACTIVE, organization);
        var pendingUser = new User(key + "-pending@example.com", "승인 대기", UserStatus.PENDING, organization);
        em.persist(activeUser);
        em.persist(inactiveUser);
        em.persist(pendingUser);
        var courses = new ArrayList<Course>();
        for (int index = 0; index < 6; index++) {
            var course = new Course(business, organization, new CreateCourseRequest(
                    business.getId().toString(), key + index, organization.getId().toString(), key,
                    LocalDate.of(2030, 1, 1), LocalDate.of(2030, 2, 1), 10, List.of()
            ));
            em.persist(course);
            courses.add(course);
        }
        em.persist(new CourseAssignee(courses.get(1), area, activeUser));
        em.persist(new CourseAssignee(courses.get(2), area, inactiveUser));
        em.persist(new CourseAssignee(courses.get(3), area, activeUser));
        em.persist(new CourseAssignee(courses.get(3), area, inactiveUser));
        em.persist(new CourseAssignee(courses.get(4), area, pendingUser));
        em.persist(new CourseAssignee(courses.get(5), inactiveArea, inactiveUser));
        em.flush();
        List<String> expectedIds = expectedIndexes == null ? List.of()
                : Arrays.stream(expectedIndexes.split(";")).map(Integer::parseInt)
                        .sorted(java.util.Comparator.reverseOrder())
                        .map(index -> courses.get(index).getId().toString()).toList();
        var filter = new CourseListFilter(key, organization.getId().toString(), null, unassigned, inactive, review);
        var page = service.list(admin(), business.getId().toString(), 0, 1, filter);
        assertEquals(expectedIds.size(), page.totalElements());
        assertEquals(expectedIds.size(), page.totalPages());
        var full = service.list(admin(), business.getId().toString(), 0, 20, filter);
        assertEquals(expectedIds, full.items().stream().map(value -> value.id()).toList());
        if (!expectedIds.isEmpty()) {
            assertEquals(expectedIds.getFirst(), page.items().getFirst().id());
        } else {
            assertTrue(page.items().isEmpty());
        }
    }

    // 판정에 필요한 활성·비활성 템플릿을 실제 저장한다.
    private void template(Area area, String key, boolean active) {
        var template = new TaskTemplate(business, area, new CreateTemplateRequest(
                business.getId().toString(), area.getId().toString(), key, "필터 검증", null,
                ReferenceType.COURSE_START, 0, null, null, null, null, null, false, 0, List.of(), List.of()
        ));
        ReflectionTestUtils.setField(template, "active", active);
        em.persist(template);
    }

    // 쓰기 없이 조회 가능한 실제 관리자 역할을 구성한다.
    private AuthResponse.UserInfo admin() {
        return new AuthResponse.UserInfo("1", "admin@example.com", "관리자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null)));
    }

    // 템플릿·배정 없이 목록 검증에 필요한 과정만 저장한다.
    private long save(
            Business owner, // 소속 사업
            OrgUnit orgUnit, // 현재 조직
            String key, // 고유 외부 키
            String name, // 검색할 과정명
            boolean archived // 보관 과정 제외 검증 여부
    ) {
        var course = new Course(owner, orgUnit, new CreateCourseRequest(
                owner.getId().toString(), key, orgUnit.getId().toString(), name,
                LocalDate.of(2030, 1, 1), LocalDate.of(2030, 2, 1), 10, List.of()
        ));
        if (archived) {
            ReflectionTestUtils.setField(course, "deletedAt", Instant.now());
        }
        em.persist(course);
        return course.getId();
    }
}
