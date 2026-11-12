package com.team1.portal.domain.course.service;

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

    private Business business;
    private OrgUnit organization;
    private long firstId;
    private long lastId;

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
        save(business, organization, key + "-archived-EXTERNAL-MATCH", "교육 %_ 보관", true);
        em.flush();
    }

    // 이름·외부 키·문자 그대로 검색과 조직 조건을 페이지보다 먼저 적용한다.
    @ParameterizedTest
    @CsvSource({",false,3", "'  교육  ',false,2", "eXtErNaL-mAtCh,false,1", "%_,false,1", "없는 이름,false,0", "교육,true,1"})
    void filtersBeforeCountingAndPaging(String q, boolean filterOrganization, int total) {
        var admin = new AuthResponse.UserInfo(
                "1", "admin@example.com", "관리자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null))
        );
        String organizationId = filterOrganization ? organization.getId().toString() : null;
        var page = service.list(admin, business.getId().toString(), 0, 1, q, organizationId);
        assertEquals(total, page.totalElements());
        assertEquals(total, page.totalPages());
        if (total == 0) {
            assertTrue(page.items().isEmpty());
        } else {
            assertEquals(1, page.items().size());
            assertEquals(Long.toString(total == 1 ? firstId : lastId), page.items().getFirst().id());
        }
        var outside = service.list(admin, business.getId().toString(), total, 1, q, organizationId);
        assertTrue(outside.items().isEmpty());
        assertEquals(total, outside.totalElements());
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
