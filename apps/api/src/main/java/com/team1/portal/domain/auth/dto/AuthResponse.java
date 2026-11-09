package com.team1.portal.domain.auth.dto;

import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.ViewerTargetRole;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;

import java.util.List;

// 로그인과 내 정보 조회에서 같이 쓰는 응답. 아래 record들은 응답에 필요한 타입끼리 묶어둔 것
public record AuthResponse(
        UserInfo user // JSON에서 { "user": { ... } } 형태로 감싸는 부분
) {
    // user 안에 들어갈 실제 사용자 정보
    public record UserInfo(
            String id, // DB의 Long id는 응답 만드는 쪽에서 문자열로 변환해서 넣어야 함
            String email,
            String name,
            UserStatus status, // enum 이름이 JSON 문자열로 나감. 예: PENDING → "PENDING"
            OrgUnitInfo orgUnit, // 소속 조직. 미지정이면 null 전달
            List<AreaInfo> areas, // 담당·열람용 영역. 리더 지정 영역은 roles[].area
            List<RoleInfo> roles // 부여된 역할들. 없으면 위와 동일하게 빈 목록 전달
    ) {
        public UserInfo { // 생성할 때 실행됨. 매개변수 선언은 record에 적힌 걸 그대로 사용
            areas = List.copyOf(areas); // 전달받은 목록을 복사해, 이후 원본이 바뀌어도 응답 내용 달라지지 않음. null 목록 허용 x
            roles = List.copyOf(roles);
        }
    }

    // 조직 정보는 id와 이름만 응답에 포함
    public record OrgUnitInfo(
            String id,
            String name
    ) {
    }

    // areas 배열에 들어가는 영역 하나의 구조
    public record AreaInfo(
            String id, // 지정 영역 ID
            String name, // 지정 영역 이름
            boolean allowCrossAreaView // 이 영역 담당자의 담당 과정 내 다른 영역 조회 허용 여부
    ) {
        // 열람 설정을 제공하지 않는 호출은 다른 영역 권한을 기본 부여하지 않음
        public AreaInfo(String id, String name) {
            this(id, name, false);
        }
    }

    // roles 배열에 들어가는 역할 하나의 구조. 한 사용자가 여러 역할을 가질 수 있음
    public record RoleInfo(
            UserRoleType role, // 무슨 역할인지. 예: LEADER
            RoleScopeType scopeType, // 어디까지 적용되는지. ALL 또는 ORG_UNIT
            LeaderType leaderType, // LEADER만 지정. 조직 단위·영역 리더의 처리 범위 구분
            ViewerTargetRole viewerTargetRole, // VIEWER만 지정. 열람할 화면 종류
            OrgUnitInfo orgUnit, // 역할 적용 조직. ALL이면 null
            AreaInfo area // 영역 리더의 지정 영역. 다른 역할은 null
    ) {
        // 영역을 사용하지 않는 기존 역할 응답 생성
        public RoleInfo(
                UserRoleType role,
                RoleScopeType scopeType,
                LeaderType leaderType,
                ViewerTargetRole viewerTargetRole,
                OrgUnitInfo orgUnit
        ) {
            this(role, scopeType, leaderType, viewerTargetRole, orgUnit, null);
        }
    }
}
