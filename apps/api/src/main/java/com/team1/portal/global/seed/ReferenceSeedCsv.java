package com.team1.portal.global.seed;

import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.calendar.entity.HolidaySource;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

public final class ReferenceSeedCsv {
    // 운영 원본 목록만 읽는 유틸리티
    private ReferenceSeedCsv() {
    }

    public static final List<OrgUnitData> ORG_UNITS = SeedCsvReader.readOriginal(
            "org_units.csv", "name,order,active,public"
    ).stream().map(row -> new OrgUnitData(
            row.get(0), Integer.parseInt(row.get(1)), flag(row.get(2)), flag(row.get(3))
    )).toList();

    public static final List<AreaData> AREAS = SeedCsvReader.readOriginal(
            "areas.csv", "code,name,order,can_view_other_areas,active,delegation_enabled"
    ).stream().map(row -> new AreaData(
            row.get(0), row.get(1), Integer.parseInt(row.get(2)),
            flag(row.get(3)), flag(row.get(4)), flag(row.get(5))
    )).toList();

    public static final List<UserData> USERS = SeedCsvReader.readOriginal(
            "users.csv", "email,name,status,org_unit,areas"
    ).stream().map(row -> new UserData(
            row.get(0), row.get(1), switch (row.get(2)) {
                case "활성" -> UserStatus.ACTIVE;
                case "비활성" -> UserStatus.INACTIVE;
                case "승인 대기" -> UserStatus.PENDING;
                default -> throw new IllegalArgumentException("원본 사용자 상태를 확인해 주세요.");
            }, row.get(3).isEmpty() ? null : row.get(3),
            correctedUserAreas(row.get(0), row.get(4))
    )).toList();

    // FAQ에서 오류로 확인된 user13의 복수 영역을 영역 1로 정정하고 원본 CSV는 보존
    private static List<String> correctedUserAreas(String email, String areas) {
        if (email.equals("user13@example.com")) {
            return List.of("영역 1");
        }
        return areas.isEmpty() ? List.of() : List.of(areas.split(";"));
    }

    public static final List<RoleData> ROLES = SeedCsvReader.readOriginal(
            "user_roles.csv", "email,role,scope_type,scope_value"
    ).stream().map(row -> new RoleData(
            row.get(0), switch (row.get(1)) {
                case "관리자" -> UserRoleType.ADMIN;
                case "리더" -> UserRoleType.LEADER;
                case "담당자" -> UserRoleType.ASSIGNEE;
                case "열람 전용" -> UserRoleType.VIEWER;
                default -> throw new IllegalArgumentException("원본 사용자 역할을 확인해 주세요.");
            }, row.get(2), row.get(3)
    )).toList();

    // 입력 전 원본 파일 간 참조와 지원하는 역할 범위를 모두 확인
    public static void validate() {
        var orgs = ORG_UNITS.stream().map(OrgUnitData::name).collect(Collectors.toSet());
        var areaNames = AREAS.stream().map(AreaData::name).collect(Collectors.toSet());
        Map<String, UserData> users = USERS.stream().collect(Collectors.toMap(UserData::email, Function.identity()));
        if (orgs.size() != ORG_UNITS.size() || areaNames.size() != AREAS.size()
                || AREAS.stream().map(AreaData::code).distinct().count() != AREAS.size()) {
            throw new IllegalArgumentException("원본 조직·영역에 중복 값이 있습니다.");
        }
        for (var user : USERS) {
            if (!user.email().matches("[^@\\s]+@[^@\\s]+")
                    || !user.email().equals(user.email().toLowerCase(java.util.Locale.ROOT))
                    || user.name().isBlank() || user.name().length() > 100
                    || (user.orgUnitName() != null && !orgs.contains(user.orgUnitName()))
                    || !areaNames.containsAll(user.areaNames())
                    || user.areaNames().stream().distinct().count() != user.areaNames().size()) {
                throw new IllegalArgumentException("원본 사용자 참조를 확인해 주세요.");
            }
        }
        if (ROLES.stream().distinct().count() != ROLES.size()) {
            throw new IllegalArgumentException("원본 역할에 중복 행이 있습니다.");
        }
        for (var role : ROLES) {
            var user = users.get(role.email());
            if (user == null || user.status() == UserStatus.PENDING) {
                throw new IllegalArgumentException("원본 역할의 사용자 참조를 확인해 주세요.");
            }
            boolean valid = switch (role.role()) {
                case ADMIN, VIEWER -> role.scopeType().equals("전체") && role.scopeValue().isEmpty();
                case ASSIGNEE -> role.scopeType().isEmpty() && role.scopeValue().isEmpty()
                        && user.orgUnitName() != null;
                case LEADER -> user.orgUnitName() != null && (
                        role.scopeType().equals("조직 단위") && orgs.contains(role.scopeValue())
                        || role.scopeType().equals("영역") && areaNames.contains(role.scopeValue()));
            };
            if (!valid) {
                throw new IllegalArgumentException("원본 역할 범위를 확인해 주세요.");
            }
        }
    }

    // 사업 원본의 이름·순서·활성 여부를 읽음
    public static List<BusinessRow> businesses() {
        return parseBusinesses(SeedCsvReader.readOriginal("businesses.csv", "name,order,active"));
    }

    // 사업 이름·순서·활성 여부와 중복 검사
    static List<BusinessRow> parseBusinesses(List<List<String>> values) {
        List<BusinessRow> rows = new ArrayList<>();
        var names = new HashSet<String>();
        for (var fields : values) {
            String name = fields.get(0);
            String active = fields.get(2);
            if (name.isEmpty() || name.length() > 100 || !names.add(name)
                    || !(active.equals("Y") || active.equals("N"))) {
                throw new IllegalArgumentException("개발용 사업 CSV의 이름·활성 여부·중복을 확인해 주세요.");
            }
            try {
                rows.add(new BusinessRow(name, Integer.parseInt(fields.get(1)), active.equals("Y")));
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException("개발용 사업 CSV의 정렬 순서는 정수여야 합니다.");
            }
        }
        return List.copyOf(rows);
    }

    // 원본 날짜·명칭·출처를 읽고 날짜와 출처가 중복되면 입력 전에 거부
    public static List<HolidayRow> holidays() {
        var rows = SeedCsvReader.readOriginal("holidays.csv", "date,name,source").stream()
                .map(cells -> new HolidayRow(
                        LocalDate.parse(cells.get(0)), cells.get(1), switch (cells.get(2)) {
                            case "API" -> HolidaySource.API;
                            case "수동" -> HolidaySource.MANUAL;
                            default -> throw new IllegalArgumentException("원본 공휴일 출처를 확인해 주세요.");
                        }
                )).toList();
        if (rows.stream().map(row -> List.of(row.date(), row.source())).distinct().count() != rows.size()
                || rows.stream().anyMatch(row -> row.name().isBlank())) {
            throw new IllegalArgumentException("원본 공휴일의 중복·명칭을 확인해 주세요.");
        }
        return rows;
    }

    public record BusinessRow(
            String name, // 원본 사업 이름
            int sortOrder, // 표시 순서
            boolean active // 활성 여부
    ) {
    }

    public record HolidayRow(
            LocalDate date, // 원본 휴일 날짜
            String name, // 원본 휴일 이름
            HolidaySource source // API·수동 출처
    ) {
    }

    // 원본 Y/N 값을 임의 기본값 없이 읽음
    private static boolean flag(String value) {
        return switch (value) {
            case "Y" -> true;
            case "N" -> false;
            default -> throw new IllegalArgumentException("원본 플래그는 Y/N이어야 합니다.");
        };
    }

    public record OrgUnitData(
            String name, // 원본 조직 이름
            int sortOrder, // 표시 순서
            boolean active, // 활성 여부
            boolean publicVisible // 원본 공개 속성, 폐쇄 여부로 변환하지 않음
    ) {
    }

    public record AreaData(
            String code, // 원본 영역 코드
            String name, // 원본 영역 이름
            int sortOrder, // 표시 순서
            boolean allowCrossAreaView, // 타 영역 열람 허용
            boolean active, // 활성 여부
            boolean delegationEnabled // 원본 위임 속성, 현재 저장 필드 없음
    ) {
    }

    public record UserData(
            String email, // 원본 사용자 식별 키
            String name, // 원본 이름
            UserStatus status, // 원본 상태의 내부 코드
            String orgUnitName, // 소속 조직, 미지정 시 null
            List<String> areaNames // 담당 영역 이름 목록
    ) {
        // 원본 영역 목록을 외부에서 변경하지 못하도록 복사
        public UserData {
            areaNames = List.copyOf(areaNames);
        }
    }

    public record RoleData(
            String email, // 역할 사용자 이메일
            UserRoleType role, // 원본 역할의 내부 코드
            String scopeType, // 원본 범위 유형
            String scopeValue // 원본 조직·영역 이름
    ) {
    }
}
