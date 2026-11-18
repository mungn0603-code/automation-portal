package com.team1.portal.domain.organization.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.organization.dto.OptionResponse;
import com.team1.portal.domain.organization.dto.OptionQuery;
import com.team1.portal.domain.organization.repository.ReadableOptionRepository;
import com.team1.portal.domain.task.service.TaskReadPolicy;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.user.entity.LeaderType;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class OptionService {
    private final BusinessRepository businesses;
    private final OrgUnitRepository orgUnits;
    private final AreaRepository areas;
    private final ReadableOptionRepository readable;
    private final TaskReadPolicy policy;

    // 승인된 활성 사용자의 홈·업무 화면에서 선택할 활성 사업을 조회한다.
    public OptionResponse businesses(AuthResponse.UserInfo user) {
        requireActive(user);
        return new OptionResponse(
                businesses.findAllByActiveTrueOrderBySortOrderAscIdAsc().stream()
                        .map(value -> new OptionResponse.Item(value.getId().toString(), value.getName()))
                        .toList()
        );
    }

    // 등록용은 활성·미폐쇄 조직, 조회용은 실제 조회 가능한 과정의 조직만 반환한다.
    public OptionResponse orgUnits(AuthResponse.UserInfo user, OptionQuery input) {
        if ("read".equals(input.purpose())) {
            return readOptions(user, input).organizations();
        }
        requireAdmin(user);
        requireActiveBusiness(input.businessId());
        return new OptionResponse(orgUnits.findAllByActiveTrueOrderBySortOrderAscIdAsc().stream()
                .filter(value -> !value.isClosed())
                .map(value -> new OptionResponse.Item(value.getId().toString(), value.getName())).toList());
    }

    // 등록용은 활성 영역, 조회용은 현재 역할·배정으로 볼 수 있는 영역만 반환한다.
    public OptionResponse areas(AuthResponse.UserInfo user, OptionQuery input) {
        if ("read".equals(input.purpose())) {
            return readOptions(user, input).areas();
        }
        requireAdmin(user);
        requireActiveBusiness(input.businessId());
        return activeAreaOptions();
    }

    // 사용자 승인·설정에 쓸 활성 영역을 과정·사업과 무관하게 조회한다.
    public OptionResponse userAreas(AuthResponse.UserInfo user) {
        requireActive(user);
        boolean manager = user.roles().stream().anyMatch(role ->
                role.role() == UserRoleType.ADMIN
                        || (role.role() == UserRoleType.LEADER
                        && role.leaderType() == LeaderType.ORG_UNIT
                        && user.orgUnit() != null));
        if (!manager) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
        return activeAreaOptions();
    }

    // 등록용과 사용자 관리용에 같은 활성 영역·정렬 기준을 적용한다.
    private OptionResponse activeAreaOptions() {
        return new OptionResponse(areas.findAllByActiveTrueOrderBySortOrderAscIdAsc().stream()
                .map(value -> new OptionResponse.Item(value.getId().toString(), value.getName())).toList());
    }

    // 등록 권한과 분리된 기존 업무 조회 정책으로 조직·영역 선택 범위를 계산한다.
    private ReadOptions readOptions(AuthResponse.UserInfo user, OptionQuery input) {
        policy.requireActive(user);
        policy.matchesScope(input.scope(), true);
        long businessId = requireActiveBusiness(input.businessId());
        var courses = readable.courses(businessId);
        if (courses.isEmpty()) {
            return new ReadOptions(new OptionResponse(List.of()), new OptionResponse(List.of()));
        }
        var availableAreas = readable.areas();
        var assignments = readable.assignments(Long.parseLong(user.id()), businessId);
        Map<Long, Set<Long>> assignedAreas = new HashMap<>();
        for (var link : assignments) {
            assignedAreas.computeIfAbsent(link.getCourse().getId(), ignored -> new HashSet<>())
                    .add(link.getArea().getId());
        }
        Set<Long> visibleOrgs = new HashSet<>();
        Set<Long> visibleAreas = new HashSet<>();
        for (var course : courses) {
            Set<Long> own = assignedAreas.getOrDefault(course.getId(), Set.of());
            for (var area : availableAreas) {
                boolean mine = own.contains(area.getId());
                if (policy.matchesScope(input.scope(), mine)
                        && policy.canRead(user, course, area, !own.isEmpty(), mine)) {
                    visibleOrgs.add(course.getOrgUnit().getId());
                    visibleAreas.add(area.getId());
                }
            }
        }
        var organizations = new LinkedHashMap<Long, OptionResponse.Item>();
        for (var course : courses) {
            var org = course.getOrgUnit();
            if (visibleOrgs.contains(org.getId())) {
                organizations.putIfAbsent(org.getId(), new OptionResponse.Item(org.getId().toString(), org.getName()));
            }
        }
        var areaOptions = availableAreas.stream().filter(area -> visibleAreas.contains(area.getId()))
                .map(area -> new OptionResponse.Item(area.getId().toString(), area.getName())).toList();
        return new ReadOptions(new OptionResponse(new ArrayList<>(organizations.values())), new OptionResponse(areaOptions));
    }

    private record ReadOptions(
            OptionResponse organizations, // 선택 사업에서 조회 가능한 조직

            OptionResponse areas // 현재 역할·배정으로 조회 가능한 영역
    ) {
    }

    // 선택 대상 사업의 ID 형식·존재·활성 상태 검사
    private long requireActiveBusiness(String businessId) {
        long id;
        try {
            if (businessId == null || !businessId.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            id = Long.parseLong(businessId);
        } catch (NumberFormatException exception) {
            throw invalidBusiness();
        }
        businesses.findById(id)
                .filter(value -> value.isActive())
                .orElseThrow(OptionService::invalidBusiness);
        return id;
    }

    // 목록 조회 전에 로그인·승인·활성 상태를 검사한다.
    private static void requireActive(AuthResponse.UserInfo user) {
        if (user == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        if (user.status() == UserStatus.INACTIVE) {
            throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
        }
        if (user.status() == UserStatus.PENDING) {
            throw new BusinessException(ErrorCode.APPROVAL_REQUIRED);
        }
    }

    // 신규 과정 등록용 조직·영역 목록은 관리자만 조회한다.
    private static void requireAdmin(AuthResponse.UserInfo user) {
        requireActive(user);
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // 잘못된 사업 조건을 필드 오류로 변환
    private static BusinessException invalidBusiness() {
        return new BusinessException(
                ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError("businessId", "활성 사업의 ID를 입력해 주세요."))
        );
    }
}
