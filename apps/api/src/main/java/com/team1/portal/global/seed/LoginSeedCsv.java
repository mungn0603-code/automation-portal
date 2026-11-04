package com.team1.portal.global.seed;

import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.ViewerTargetRole;

import java.util.List;

public final class LoginSeedCsv {
    // CSV에서 최소 목록을 준비하므로 객체 생성 불필요
    private LoginSeedCsv() {
    }

    // 같은 개발용 CSV 경로에서 조직·영역·사용자 최소 목록 준비
    public static final List<OrgUnitData> ORG_UNITS = SeedCsvReader.resource(
            "org-units.csv", "name,order"
    ).stream().map(row -> new OrgUnitData(
            required(row.get(0)),
            Integer.parseInt(row.get(1))
    )).toList();

    public static final List<AreaData> AREAS = SeedCsvReader.resource(
            "areas.csv", "code,name,order,allowCrossAreaView"
    ).stream().map(row -> new AreaData(
            required(row.get(0)),
            required(row.get(1)),
            Integer.parseInt(row.get(2)),
            flag(row.get(3))
    )).toList();

    public static final List<UserData> USERS = SeedCsvReader.resource(
            "users.csv", "email,name,status,orgUnitName,areaCodes,role,leaderType,viewerTargetRole"
    ).stream().map(row -> new UserData(
            required(row.get(0)),
            required(row.get(1)),
            UserStatus.valueOf(row.get(2)),
            optional(row.get(3)),
            row.get(4).isEmpty() ? List.of() : List.of(row.get(4).split(";")),
            row.get(5).isEmpty() ? null : UserRoleType.valueOf(row.get(5)),
            row.get(6).isEmpty() ? null : LeaderType.valueOf(row.get(6)),
            row.get(7).isEmpty() ? null : ViewerTargetRole.valueOf(row.get(7))
    )).toList();

    // DB 기동 전에 CSV 간 조직·영역 참조와 역할 조합 확인
    public static void validate() {
        var orgs = ORG_UNITS.stream().map(OrgUnitData::name).collect(java.util.stream.Collectors.toSet());
        var areas = AREAS.stream().map(AreaData::code).collect(java.util.stream.Collectors.toSet());
        var emails = new java.util.HashSet<String>();
        if (orgs.size() != ORG_UNITS.size() || areas.size() != AREAS.size()) {
            throw new IllegalArgumentException("개발용 조직·영역 CSV에 중복 값이 있습니다.");
        }
        for (var user : USERS) {
            if (!emails.add(user.email()) || !user.email().matches("[^@\\s]+@[^@\\s]+")
                    || !user.email().equals(user.email().toLowerCase(java.util.Locale.ROOT))
                    || user.name().length() > 255
                    || (user.orgUnitName() != null && !orgs.contains(user.orgUnitName()))
                    || !areas.containsAll(user.areaCodes())
                    || user.areaCodes().stream().distinct().count() != user.areaCodes().size()
                    || (user.role() == UserRoleType.LEADER) != (user.leaderType() != null)
                    || (user.role() == UserRoleType.VIEWER) != (user.viewerTargetRole() != null)
                    || ((user.role() == UserRoleType.LEADER || user.role() == UserRoleType.ASSIGNEE)
                        && user.orgUnitName() == null)
                    || (user.status() == UserStatus.PENDING && user.role() != null)) {
                throw new IllegalArgumentException("개발용 사용자 CSV의 참조·역할을 확인해 주세요.");
            }
        }
    }

    // 필수 문자열의 빈 값 거부
    private static String required(String value) {
        if (value.isEmpty()) {
            throw new IllegalArgumentException("개발용 CSV의 필수값이 비어 있습니다.");
        }
        return value;
    }

    // 선택 문자열의 빈 값을 null로 변환
    private static String optional(String value) {
        return value.isEmpty() ? null : value;
    }

    // Y/N 이외의 플래그 값 거부
    private static boolean flag(String value) {
        if (!value.equals("Y") && !value.equals("N")) {
            throw new IllegalArgumentException("개발용 CSV의 플래그는 Y/N이어야 합니다.");
        }
        return value.equals("Y");
    }

    public record OrgUnitData(
            String name, // 조직 이름과 연결 키
            int sortOrder // 목록 표시 순서
    ) {
    }

    public record AreaData(
            String code, // 영역 고유 코드
            String name, // 영역 표시 이름
            int sortOrder, // 목록 표시 순서
            boolean allowCrossAreaView // 다른 영역 사용자에게 열람 허용 여부
    ) {
    }

    public record UserData(
            String email, // 기존 사용자 식별에 사용할 이메일
            String name, // 신규 사용자 표시 이름
            UserStatus status, // 활성·승인 대기·비활성 상태
            String orgUnitName, // 소속 조직 이름. 조직 미지정이면 null
            List<String> areaCodes, // 담당 영역 코드 목록
            UserRoleType role, // 이 최소 시드에서는 사용자당 역할 하나. 승인 대기는 없음
            LeaderType leaderType, // 리더 역할의 범위 유형
            ViewerTargetRole viewerTargetRole // 열람 전용 역할의 화면 유형
    ) {
        // 영역 코드 목록을 복사해 생성 후 변경 차단
        public UserData {
            areaCodes = List.copyOf(areaCodes);
        }
    }
}
