package com.team1.portal.domain.user;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.user.dto.UserManagementQuery;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.service.UserManagementService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class UserManagementPersistenceTest {
    @Autowired
    private EntityManager em;

    @Autowired
    private UserManagementService service;

    private String key;
    private OrgUnit org;
    private User target;

    // 여러 상태·복수 역할·비활성 영역을 가진 사용자를 트랜잭션 안에 준비한다.
    @BeforeEach
    void setUp() {
        key = "manage-" + UUID.randomUUID();
        org = new OrgUnit(key, 0, true, false);
        var area = new Area(key, key, 0, false, true);
        em.persist(org);
        em.persist(area);
        target = new User(key + "Mixed@example.com", key + "A%_", UserStatus.ACTIVE, org);
        em.persist(target);
        em.persist(new UserArea(target, area));
        em.persist(new UserRole(target, UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null));
        em.persist(new UserRole(target, UserRoleType.VIEWER, RoleScopeType.ALL,
                null, null, ViewerTargetRole.ADMIN));
        em.persist(new User(key + "inactive@example.com", key + "B", UserStatus.INACTIVE, org));
        em.persist(new User(key + "pending@example.com", key + "C", UserStatus.PENDING, null));
        em.flush();
        em.clear();
    }

    // 상태·소속·역할을 함께 적용하고 대소문자·와일드카드 문자·페이지 전체 건수를 검증한다.
    @ParameterizedTest
    @CsvSource({"A%,1", "A%_,1", "MIXED,1", "A__,0", "missing,0"})
    void filtersLiteralSearchAndPreservesUserCount(String suffix, long count) {
        var user = admin();
        var result = service.list(user, new UserManagementQuery(
                UserStatus.ACTIVE, org.getId().toString(), UserRoleType.ADMIN, "  " + key + suffix + "  ", 0, 1
        ));
        assertEquals(count, result.totalElements());
        assertEquals(count, result.items().size());
        if (count == 1) {
            var item = result.items().getFirst();
            assertEquals(target.getId().toString(), item.id());
            assertEquals(2, item.roles().size());
            assertEquals(1, item.areas().size());
            var next = service.list(user, new UserManagementQuery(
                    UserStatus.ACTIVE, org.getId().toString(), UserRoleType.ADMIN, key + suffix, 1, 1
            ));
            assertEquals(1, next.totalElements());
            assertTrue(next.items().isEmpty());
        }
    }

    // 필터를 생략하면 조직 없는 승인 대기와 비활성 사용자도 함께 조회한다.
    @Test
    void listsAllStatesWithoutOrganizationFilter() {
        var user = admin();
        var allStates = service.list(user, new UserManagementQuery(null, null, null, key, 0, 20));
        assertEquals(3, allStates.totalElements());
        assertTrue(allStates.items().stream().anyMatch(item -> item.status() == UserStatus.PENDING
                && item.orgUnit() == null));
        assertTrue(allStates.items().stream().anyMatch(item -> item.status() == UserStatus.INACTIVE));
    }

    // 전체 사용자 관리 조회 권한을 가진 현재 관리자를 준비한다.
    private AuthResponse.UserInfo admin() {
        return new AuthResponse.UserInfo("1", "admin@example.com", "관리자", UserStatus.ACTIVE,
                null, List.of(), List.of(new AuthResponse.RoleInfo(
                        UserRoleType.ADMIN, RoleScopeType.ALL, null, null, null
                )));
    }
}
