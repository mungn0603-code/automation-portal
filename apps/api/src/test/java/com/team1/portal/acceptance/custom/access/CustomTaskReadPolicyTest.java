package com.team1.portal.acceptance.custom.access;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.course.dto.CreateCourseRequest;
import com.team1.portal.domain.course.entity.Course;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.entity.ViewerTargetRole;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CustomTaskReadPolicyTest {

    private final TaskReadPolicy policy = new TaskReadPolicy();

    // T023(승인 상태 검사 부분): 비로그인·승인 대기·비활성 사용자에게 공통 인증 오류 반환
    // 승인 대기 계정이 업무 API 호출 - 거부 (업무 화면 접근 불가)
    @Test
    void T023_rejectsUnavailableAccounts() {
        assertCode(ErrorCode.UNAUTHENTICATED, null);
        for (var status : List.of(UserStatus.PENDING, UserStatus.INACTIVE)) {
            var user = new AuthResponse.UserInfo("1", "a@example.com", "사용자", status, null, List.of(), List.of());
            assertCode(status == UserStatus.PENDING ? ErrorCode.APPROVAL_REQUIRED : ErrorCode.ACCOUNT_INACTIVE, user);
        }
    }

    // T037: 담당자의 폐쇄 조직 조회 거부를 권한 판정에서 검증
    // 담당자가 폐쇄 조직 과정 조회 - 보이지 않음
    @Test
    void T037_closedOrganizationRequiresActualLeaderOrAdmin() {
        var closed = course("3", true);
        assertTrue(policy.canRead(user(role(UserRoleType.LEADER, RoleScopeType.ORG_UNIT,
                LeaderType.ORG_UNIT, null, "1")), closed, area("9", false), false, false));
        assertFalse(policy.canRead(user(role(UserRoleType.ASSIGNEE, RoleScopeType.ORG_UNIT,
                null, null, "3")), closed, area("2", true), true, true));
        assertFalse(policy.canRead(user(role(UserRoleType.VIEWER, RoleScopeType.ALL,
                null, ViewerTargetRole.ADMIN, null)), closed, area("2", false), false, false));
    }

    // 공통 인증 오류 코드 검증
    private void assertCode(ErrorCode code, AuthResponse.UserInfo user) {
        var error = assertThrows(BusinessException.class, () ->
                policy.canRead(user, course("1", false), area("2", false), false, false));
        assertEquals(code, error.getErrorCode());
    }

    // 사용자 소속 조직1·지정 영역2와 역할들을 세션 응답으로 구성
    private static AuthResponse.UserInfo user(AuthResponse.RoleInfo... roles) {
        return new AuthResponse.UserInfo("1", "a@example.com", "사용자", UserStatus.ACTIVE,
                new AuthResponse.OrgUnitInfo("1", "조직1"),
                List.of(new AuthResponse.AreaInfo("2", "영역2")), List.of(roles));
    }

    // 역할별 조회 범위 시험값 생성
    private static AuthResponse.RoleInfo role(
            UserRoleType role, // 실제 역할
            RoleScopeType scope, // 조직 범위
            LeaderType leaderType, // 리더 유형
            ViewerTargetRole viewerTarget, // 열람할 화면 종류
            String orgId // 역할 적용 조직, ALL이면 null
    ) {
        return new AuthResponse.RoleInfo(role, scope, leaderType, viewerTarget,
                orgId == null ? null : new AuthResponse.OrgUnitInfo(orgId, "조직"),
                leaderType == LeaderType.AREA ? new AuthResponse.AreaInfo("2", "리더 지정 영역") : null);
    }

    // 종료일이 지난 과정도 조회 권한과 별개임을 확인할 과정 생성
    private static Course course(String orgId, boolean closed) {
        var org = new OrgUnit("조직", 0, true, closed);
        ReflectionTestUtils.setField(org, "id", Long.valueOf(orgId));
        return new Course(new Business("사업", 0, true), org,
                new CreateCourseRequest("1", "C1", orgId, "과정",
                        LocalDate.of(2020, 1, 1), LocalDate.of(2020, 3, 31), null, List.of()));
    }

    // 다른 영역 열람 허용 설정을 가진 영역 생성
    private static Area area(String id, boolean crossArea) {
        var area = new Area("A" + id, "영역" + id, 0, true, crossArea);
        ReflectionTestUtils.setField(area, "id", Long.valueOf(id));
        return area;
    }
}
