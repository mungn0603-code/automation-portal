package com.team1.portal.domain.auth.seed;

import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.user.entity.RoleScopeType;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserArea;
import com.team1.portal.domain.user.entity.UserRole;
import com.team1.portal.domain.user.repository.UserAreaRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.domain.user.repository.UserRoleRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 기존 데이터는 덮어쓰지 않고, 이름까지 일치하는지 확인한 후 재사용
 * 새로 생성한 ID만 목록에 넣음
 * 트랜잭션 적용 진입 메서드로 private 메서드 호출
 */
@Service
@Profile("login-seed")
@RequiredArgsConstructor
public class LoginSeedService {
    private final OrgUnitRepository orgUnitRepository;
    private final AreaRepository areaRepository;
    private final UserRepository userRepository;
    private final UserAreaRepository userAreaRepository;
    private final UserRoleRepository userRoleRepository;

    // 전체 입력을 한 트랜잭션으로 처리. 중간에 실패하면 이번 입력 모두 롤백
    @Transactional
    public SeedResult apply() {
        List<Long> createdOrgUnitIds = new ArrayList<>();
        List<Long> createdAreaIds = new ArrayList<>();
        List<Long> createdUserIds = new ArrayList<>();

        // 코드로 실제 엔티티를 찾을 수 있도록 준비
        Map<String, OrgUnit> orgUnits = new HashMap<>();
        Map<String, Area> areas = new HashMap<>();

        for (var data : LoginSeedData.ORG_UNITS) {
            orgUnits.put(data.code(), prepareOrgUnit(data, createdOrgUnitIds));
        }

        for (var data : LoginSeedData.AREAS) {
            areas.put(data.code(), prepareArea(data, createdAreaIds));
        }

        for (var data : LoginSeedData.USERS) {
            prepareUser(data, orgUnits, areas, createdUserIds);
        }

        return new SeedResult(createdOrgUnitIds, createdAreaIds, createdUserIds);
    }

    // 기존 사용자는 연결 데이터까지 그대로 유지하고 건너뜀
    private void prepareUser(
            LoginSeedData.UserData data,
            Map<String, OrgUnit> orgUnits,
            Map<String, Area> areas,
            List<Long> createdUserIds
    ) {
        if (userRepository.findByEmail(data.email()).isPresent()) {
            return;
        }

        OrgUnit orgUnit = null;
        if (data.orgUnitCode() != null) {
            orgUnit = Objects.requireNonNull(
                    orgUnits.get(data.orgUnitCode()),
                    "시드에 정의되지 않은 조직 코드입니다."
            );
        }

        User user = userRepository.save(
                new User(data.email(), data.name(), data.status(), orgUnit)
        );
        createdUserIds.add(user.getId());

        // 새로 생성한 사용자에게만 담당 영역 연결
        for (String areaCode : data.areaCodes()) {
            Area area = Objects.requireNonNull(
                    areas.get(areaCode),
                    "시드에 정의되지 않은 영역 코드입니다."
            );
            userAreaRepository.save(new UserArea(user, area));
        }

        // 승인 대기 사용자는 역할 없음
        if (data.role() == null) {
            return;
        }

        RoleScopeType scopeType = switch (data.role()) {
            case ADMIN, VIEWER -> RoleScopeType.ALL;
            case ASSIGNEE, LEADER -> RoleScopeType.ORG_UNIT;
        };
        OrgUnit roleOrgUnit = scopeType == RoleScopeType.ALL ? null : orgUnit;

        userRoleRepository.save(new UserRole(user, data.role(), scopeType, roleOrgUnit));
    }

    // 이번 실행에서 생성한 데이터만 식별. 기존 데이터의 ID는 포함하지 않음
    public record SeedResult(
            List<Long> orgUnitIds,
            List<Long> areaIds,
            List<Long> userIds
    ) {
        public SeedResult {
            orgUnitIds = List.copyOf(orgUnitIds);
            areaIds = List.copyOf(areaIds);
            userIds = List.copyOf(userIds);
        }
    }

    // 기존 조직은 재사용하고, 없으면 생성. 이번에 생성한 ID는 별도로 수집
    private OrgUnit prepareOrgUnit(
            LoginSeedData.OrgUnitData data,
            List<Long> createdOrgUnitIds
    ) {
        var existing = orgUnitRepository.findByCode(data.code());

        if (existing.isPresent()) {
            OrgUnit orgUnit = existing.get();

            // 같은 코드가 다른 조직 이름으로 사용 중이면 임의로 연결하지 않음
            if (!orgUnit.getName().equals(data.name())) {
                throw new IllegalStateException(
                        "시드 조직 코드와 기존 조직 이름이 일치하지 않습니다: "
                                + data.code()
                );
            }

            return orgUnit;
        }

        OrgUnit orgUnit = orgUnitRepository.save(
                new OrgUnit(
                        data.code(),
                        data.name(),
                        data.sortOrder(),
                        true,
                        false
                )
        );

        createdOrgUnitIds.add(orgUnit.getId());
        return orgUnit;
    }

    // 기존 영역은 재사용하고, 없으면 생성
    private Area prepareArea(
            LoginSeedData.AreaData data,
            List<Long> createdAreaIds
    ) {
        var existing = areaRepository.findByCode(data.code());

        if (existing.isPresent()) {
            Area area = existing.get();

            if (!area.getName().equals(data.name())) {
                throw new IllegalStateException(
                        "시드 영역 코드와 기존 영역 이름이 일치하지 않습니다: "
                                + data.code()
                );
            }

            return area;
        }

        Area area = areaRepository.save(
                new Area(
                        data.code(),
                        data.name(),
                        data.sortOrder(),
                        true,
                        data.allowCrossAreaView()
                )
        );

        createdAreaIds.add(area.getId());
        return area;
    }
}
