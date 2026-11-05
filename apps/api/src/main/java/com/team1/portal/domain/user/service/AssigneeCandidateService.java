package com.team1.portal.domain.user.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.user.dto.AssigneeCandidateQuery;
import com.team1.portal.domain.user.dto.AssigneeCandidateResponse;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserArea;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserAreaRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AssigneeCandidateService {
    private final BusinessRepository businesses;
    private final OrgUnitRepository orgUnits;
    private final AreaRepository areas;
    private final UserRepository users;
    private final UserAreaRepository userAreas;

    // 관리자 등록 조건을 검사하고 같은 조직·영역의 활성 담당자 페이지 반환
    public AssigneeCandidateResponse list(
            AuthResponse.UserInfo currentUser, // 세션에서 조회한 현재 사용자
            AssigneeCandidateQuery query // 사업·조직·영역·검색·페이지 조건
    ) {
        requireAdmin(currentUser);
        if (query.courseId() != null) {
            throw invalid("courseId", "기존 과정 재배정용 조회는 아직 지원하지 않습니다.");
        }
        if ((long) query.page() * query.size() > Integer.MAX_VALUE) {
            throw invalid("page", "조회 가능한 페이지 범위를 초과했습니다.");
        }
        long businessId = id(query.businessId(), "businessId");
        long orgUnitId = id(query.orgUnitId(), "orgUnitId");
        long areaId = id(query.areaId(), "areaId");

        businesses.findById(businessId)
                .filter(value -> value.isActive())
                .orElseThrow(() -> invalid("businessId", "활성 사업을 선택해 주세요."));
        orgUnits.findById(orgUnitId)
                .filter(value -> value.isActive())
                .orElseThrow(() -> invalid("orgUnitId", "활성 조직을 선택해 주세요."));
        areas.findById(areaId)
                .filter(value -> value.isActive())
                .orElseThrow(() -> invalid("areaId", "활성 영역을 선택해 주세요."));

        var page = users.findAssigneeCandidates(
                orgUnitId,
                areaId,
                UserStatus.ACTIVE,
                UserRoleType.ASSIGNEE,
                query.q(),
                PageRequest.of(query.page(), query.size(), Sort.by("name", "id"))
        );
        var userIds = page.getContent().stream().map(value -> value.getId()).toList();
        // 빈 페이지에는 영역 조회를 실행하지 않음
        var links = userIds.isEmpty() ? List.<UserArea>of()
                : userAreas.findAllByUser_IdIn(userIds);
        var areaIdsByUser = links.stream()
                .filter(link -> link.getArea().isActive())
                .collect(Collectors.groupingBy(
                        link -> link.getUser().getId(),
                        Collectors.mapping(link -> link.getArea().getId(), Collectors.toList())
                ));
        var items = page.getContent().stream()
                .map(user -> new AssigneeCandidateResponse.Item(
                        user.getId().toString(),
                        user.getName(),
                        user.getEmail(),
                        user.getOrgUnit().getId().toString(),
                        areaIdsByUser.getOrDefault(user.getId(), List.of()).stream()
                                .distinct().sorted().map(String::valueOf).toList()
                ))
                .toList();
        return new AssigneeCandidateResponse(
                items, query.page(), query.size(), page.getTotalElements(), page.getTotalPages()
        );
    }

    // 과정·재배정 범위 구현 전에는 관리자 등록 화면에서만 후보 조회 허용
    private static void requireAdmin(AuthResponse.UserInfo user) {
        if (user == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        if (user.status() == UserStatus.INACTIVE) {
            throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
        }
        if (user.status() == UserStatus.PENDING) {
            throw new BusinessException(ErrorCode.APPROVAL_REQUIRED);
        }
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // 문자열 ID를 Long 범위의 양수로 변환
    private static long id(String value, String field) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw invalid(field, "양의 정수 ID를 입력해 주세요.");
        }
    }

    // 잘못 입력한 필드를 공통 검증 오류에 연결
    private static BusinessException invalid(String field, String message) {
        return new BusinessException(
                ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message))
        );
    }
}
