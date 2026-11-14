package com.team1.portal.domain.organization.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.organization.dto.OptionResponse;
import com.team1.portal.domain.organization.repository.AreaRepository;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class OptionService {
    private final BusinessRepository businesses;
    private final OrgUnitRepository orgUnits;
    private final AreaRepository areas;

    // 승인된 활성 사용자의 홈·업무 화면에서 선택할 활성 사업을 조회한다.
    public OptionResponse businesses(AuthResponse.UserInfo user) {
        requireActive(user);
        return new OptionResponse(
                businesses.findAllByActiveTrueOrderBySortOrderAscIdAsc().stream()
                        .map(value -> new OptionResponse.Item(value.getId().toString(), value.getName()))
                        .toList()
        );
    }

    // 신규 과정 등록용으로 활성·미폐쇄 전역 조직 조회
    public OptionResponse orgUnits(
            AuthResponse.UserInfo user,
            String businessId
    ) {
        requireAdmin(user);
        requireActiveBusiness(businessId);
        return new OptionResponse(
                orgUnits.findAllByActiveTrueOrderBySortOrderAscIdAsc().stream()
                        .filter(value -> !value.isClosed())
                        .map(value -> new OptionResponse.Item(value.getId().toString(), value.getName()))
                        .toList()
        );
    }

    // 활성 사업을 확인한 뒤 전역 영역 설정 조회
    public OptionResponse areas(
            AuthResponse.UserInfo user,
            String businessId
    ) {
        requireAdmin(user);
        requireActiveBusiness(businessId);
        return new OptionResponse(
                areas.findAllByActiveTrueOrderBySortOrderAscIdAsc().stream()
                        .map(value -> new OptionResponse.Item(value.getId().toString(), value.getName()))
                        .toList()
        );
    }

    // 선택 대상 사업의 ID 형식·존재·활성 상태 검사
    private void requireActiveBusiness(String businessId) {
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
