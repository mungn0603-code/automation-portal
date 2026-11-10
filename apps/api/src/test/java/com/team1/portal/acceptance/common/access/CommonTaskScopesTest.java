package com.team1.portal.acceptance.common.access;

import com.team1.portal.domain.task.service.TaskListPersistenceSupport;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.ViewerTargetRole;
import org.junit.jupiter.api.Test;

import java.util.List;

class CommonTaskScopesTest extends TaskListPersistenceSupport {

    // P01(조회 부분)·T037·T051·T056(조회 부분): 역할별 all 목록과 상세 권한을 비교하고 작은 페이지로 실제 count 쿼리 실행
    // 조직 단위 1 리더가 조직 단위 2 과정의 요약, 할 일, 확인 API 호출 - 거부 (전체 공개 조직 단위가 아니면)
    // 담당자가 폐쇄 조직 과정 조회 - 보이지 않음
    // 같은 사람이 조직 2의 영역 1 할 일 조회 - 거부
    // 영역 2 리더(조직 단위 리더 아님)가 자기 조직의 영역 1 할 일 조회 - 성공 (보기만, 확인 버튼 없음)
    @Test
    void P01_T037_T051_T056_roleScopesMatchDetailAndPageCounts() {
        var assignee = user(role(UserRoleType.ASSIGNEE, null, null, ownOrg));
        var orgLeader = role(UserRoleType.LEADER, LeaderType.ORG_UNIT, null, ownOrg);
        var areaLeader = role(UserRoleType.LEADER, LeaderType.AREA, null, ownOrg);
        assertScope(assignee, "all", List.of(0, 2));
        assertScope(user(orgLeader), "all", List.of(0, 1, 2, 6, 7, 8));
        assertScope(user(areaLeader), "all", List.of(0, 1, 2, 3, 5, 6, 7, 8));
        assertScope(user(orgLeader, areaLeader), "all", List.of(0, 1, 2, 3, 5, 6, 7, 8));
        assertScope(user(role(UserRoleType.ADMIN, null, null, null)), "all",
                List.of(0, 1, 2, 3, 4, 5, 6, 7, 8));
        assertScope(user(role(UserRoleType.VIEWER, null, ViewerTargetRole.ASSIGNEE, ownOrg)),
                "all", List.of(0, 2));
        assertScope(user(role(UserRoleType.VIEWER, null, ViewerTargetRole.LEADER, ownOrg)),
                "all", List.of(0, 1, 2));
        assertScope(user(role(UserRoleType.VIEWER, null, ViewerTargetRole.ADMIN, null)),
                "all", List.of(0, 1, 2, 3, 4, 5));
    }
}
