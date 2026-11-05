package com.team1.portal.global.seed;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.user.entity.*;
import com.team1.portal.domain.user.repository.UserAreaRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.domain.user.repository.UserRoleRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
@Profile("development-seed")
@RequiredArgsConstructor
public class ReferenceSeedService {
    private final BusinessRepository businesses;
    private final JdbcTemplate jdbc;
    private final OrgUnitRepository orgUnitRepository;
    private final AreaRepository areaRepository;
    private final UserRepository userRepository;
    private final UserAreaRepository userAreaRepository;
    private final UserRoleRepository userRoleRepository;

    // 사업·조직·영역·계정·복수 역할·공휴일을 원본에 맞춰 반영
    @Transactional
    public Result apply(
            List<ReferenceSeedCsv.BusinessRow> businessRows, // 검증한 원본 사업
            List<ReferenceSeedCsv.HolidayRow> holidayRows // 검증한 원본 공휴일
    ) {
        var createdBusinessIds = new ArrayList<Long>();
        int existingBusinesses = 0;
        for (var row : businessRows) {
            var existing = businesses.findByName(row.name());
            if (existing.isPresent()) {
                existing.get().applySeedData(row.sortOrder(), row.active());
                existingBusinesses++;
            } else {
                var created = businesses.save(new Business(row.name(), row.sortOrder(), row.active()));
                createdBusinessIds.add(created.getId());
            }
        }
        businesses.flush();
        List<Long> createdOrgUnitIds = new ArrayList<>();
        List<Long> createdAreaIds = new ArrayList<>();
        List<Long> createdUserIds = new ArrayList<>();
        Map<String, OrgUnit> orgUnits = new HashMap<>();
        Map<String, Area> areas = new HashMap<>();
        for (var data : ReferenceSeedCsv.ORG_UNITS) {
            var existing = orgUnitRepository.findByName(data.name());
            OrgUnit org = existing.orElseGet(() -> {
                var created = orgUnitRepository.save(new OrgUnit(
                        data.name(), data.sortOrder(), data.active(), false
                ));
                createdOrgUnitIds.add(created.getId());
                return created;
            });
            org.applySeedData(data.sortOrder(), data.active());
            orgUnits.put(data.name(), org);
        }
        for (var data : ReferenceSeedCsv.AREAS) {
            var existing = areaRepository.findByCode(data.code());
            Area area = existing.orElseGet(() -> {
                var created = areaRepository.save(new Area(
                        data.code(), data.name(), data.sortOrder(), data.active(), data.allowCrossAreaView()
                ));
                createdAreaIds.add(created.getId());
                return created;
            });
            area.applySeedData(data.name(), data.sortOrder(), data.active(), data.allowCrossAreaView());
            areas.put(data.name(), area);
        }
        for (var data : ReferenceSeedCsv.USERS) {
            var existing = userRepository.findByEmail(data.email());
            OrgUnit org = data.orgUnitName() == null ? null : orgUnits.get(data.orgUnitName());
            User user = existing.orElseGet(() -> {
                var created = userRepository.save(new User(data.email(), data.name(), data.status(), org));
                createdUserIds.add(created.getId());
                return created;
            });
            user.applySeedData(data.name(), data.status(), org);
            replaceLinks(user, data, orgUnits, areas);
        }
        userRepository.flush();
        for (var row : holidayRows) {
            jdbc.update("""
                    INSERT INTO holidays(holiday_date, name, source) VALUES (?, ?, ?)
                    ON CONFLICT (holiday_date, source) DO UPDATE SET name = EXCLUDED.name
                    """, row.date(), row.name(), row.source().name());
        }
        return new Result(
                createdBusinessIds, existingBusinesses, createdOrgUnitIds,
                createdAreaIds, createdUserIds, holidayRows.size()
        );
    }

    // 원본에 포함된 계정만 영역·역할을 교체하며 과정 배정과 처리 이력은 유지
    private void replaceLinks(
            User user, // 기존 ID를 유지하는 계정
            ReferenceSeedCsv.UserData data, // 원본 계정 정보
            Map<String, OrgUnit> orgUnits, // 이름별 조직
            Map<String, Area> areas // 이름별 영역
    ) {
        userAreaRepository.deleteAll(userAreaRepository.findAllByUser_Id(user.getId()));
        userRoleRepository.deleteAll(userRoleRepository.findAllByUser_Id(user.getId()));
        userAreaRepository.flush();
        userRoleRepository.flush();
        var roles = ReferenceSeedCsv.ROLES.stream().filter(row -> row.email().equals(data.email())).toList();
        var areaNames = new LinkedHashSet<>(data.areaNames());
        roles.stream().filter(row -> row.role() == UserRoleType.LEADER && row.scopeType().equals("영역"))
                .map(ReferenceSeedCsv.RoleData::scopeValue).forEach(areaNames::add);
        for (String name : areaNames) {
            userAreaRepository.save(new UserArea(user, Objects.requireNonNull(areas.get(name))));
        }
        for (var role : roles) {
            boolean global = role.role() == UserRoleType.ADMIN || role.role() == UserRoleType.VIEWER;
            LeaderType leaderType = role.role() != UserRoleType.LEADER ? null
                    : role.scopeType().equals("영역") ? LeaderType.AREA : LeaderType.ORG_UNIT;
            OrgUnit roleOrg = global ? null : leaderType == LeaderType.ORG_UNIT
                    ? orgUnits.get(role.scopeValue()) : user.getOrgUnit();
            userRoleRepository.save(new UserRole(
                    user, role.role(), global ? RoleScopeType.ALL : RoleScopeType.ORG_UNIT,
                    roleOrg, leaderType, role.role() == UserRoleType.VIEWER ? ViewerTargetRole.ASSIGNEE : null
            ));
        }
    }

    public record Result(
            List<Long> businessIds, // 이번에 생성한 사업 ID
            int existingBusinessCount, // 원본에 맞춘 기존 사업 수
            List<Long> orgUnitIds, // 이번에 생성한 조직 ID
            List<Long> areaIds, // 이번에 생성한 영역 ID
            List<Long> userIds, // 이번에 생성한 사용자 ID
            int holidayCount // 반영한 원본 공휴일 수
    ) {
        // 결과 ID 목록을 외부에서 변경하지 못하도록 복사
        public Result {
            businessIds = List.copyOf(businessIds);
            orgUnitIds = List.copyOf(orgUnitIds);
            areaIds = List.copyOf(areaIds);
            userIds = List.copyOf(userIds);
        }
    }
}
