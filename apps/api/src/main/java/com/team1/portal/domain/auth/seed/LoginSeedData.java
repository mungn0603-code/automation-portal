package com.team1.portal.domain.auth.seed;

import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;

import java.util.List;

public final class LoginSeedData {
    private LoginSeedData() {
        // 고정 데이터만 제공하므로 객체 만들 필요 없음
    }

    // 조직 CSV에는 code가 없어서 시드에서 사용할 고정 코드 지정
    public static final List<OrgUnitData> ORG_UNITS = List.of(
            new OrgUnitData("org1", "조직 단위 1", 1),
            new OrgUnitData("org2", "조직 단위 2", 2)
    );

    public static final List<AreaData> AREAS = List.of(
            new AreaData("area1", "영역 1", 1, true)
    );

    // 더미팩의 이메일·상태·역할을 기준으로 선정. 표시 이름은 중립 용어 사용
    public static final List<UserData> USERS = List.of(
            new UserData(
                    "admin01@example.com", "관리자 A",
                    UserStatus.ACTIVE, null,
                    List.of(), UserRoleType.ADMIN
            ),
            new UserData(
                    "lead01@example.com", "리더 A",
                    UserStatus.ACTIVE, "org1",
                    List.of(), UserRoleType.LEADER
            ),
            new UserData(
                    "viewer01@example.com", "열람 사용자 A",
                    UserStatus.ACTIVE, null,
                    List.of(), UserRoleType.VIEWER
            ),
            new UserData(
                    "user01@example.com", "담당자 A",
                    UserStatus.ACTIVE, "org1",
                    List.of("area1"), UserRoleType.ASSIGNEE
            ),
            new UserData(
                    "user14@example.com", "담당자 B",
                    UserStatus.INACTIVE, "org2",
                    List.of("area1"), UserRoleType.ASSIGNEE
            ),
            new UserData(
                    "new01@example.com", "승인 대기 사용자 A",
                    UserStatus.PENDING, null,
                    List.of(), null
            )
    );

    public record OrgUnitData(
            String code,
            String name,
            int sortOrder
    ) {
    }

    public record AreaData(
            String code,
            String name,
            int sortOrder,
            boolean allowCrossAreaView
    ) {
    }

    public record UserData(
            String email,
            String name,
            UserStatus status,
            String orgUnitCode, // 소속 조직 코드. 조직 미지정이면 null
            List<String> areaCodes, // 담당 영역 코드 목록
            UserRoleType role // 이 최소 시드에서는 사용자당 역할 하나. 승인 대기는 없음
    ) {
        public UserData {
            areaCodes = List.copyOf(areaCodes);
        }
    }
}
