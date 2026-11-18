package com.team1.portal.domain.business.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.dto.BusinessResponse;
import com.team1.portal.domain.business.dto.BusinessResponse.BusinessInfo;
import com.team1.portal.domain.business.dto.BusinessResponse.BusinessList;
import com.team1.portal.domain.business.dto.CreateBusinessRequest;
import com.team1.portal.domain.business.dto.UpdateBusinessRequest;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.dao.DataIntegrityViolationException;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class BusinessManagementService {
    private final BusinessRepository businesses;
    private final UserRepository users;
    private final AuditLogRepository audits;
    private final ObjectMapper mapper;
    private final Clock clock;

    // 숨김 여부와 연결 과정 수를 같은 DB 스냅샷에서 읽는다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public BusinessList list(AuthResponse.UserInfo user, String state) {
        requireAdmin(user);
        if (!"all".equals(state) && !"active".equals(state) && !"inactive".equals(state)) {
            throw invalid("state", "all, active 또는 inactive를 선택해 주세요.");
        }
        var items = businesses.findAllByOrderBySortOrderAscIdAsc().stream()
                .filter(business -> "all".equals(state) || business.isActive() == "active".equals(state)).toList();
        var counts = items.isEmpty() ? java.util.Map.<Long, Long>of()
                : businesses.countCourses(items.stream().map(Business::getId).toList()).stream()
                        .collect(Collectors.toMap(BusinessRepository.CourseCount::getBusinessId,
                                BusinessRepository.CourseCount::getCourseCount));
        return new BusinessList(items.stream()
                .map(business -> BusinessInfo.from(business, counts.getOrDefault(business.getId(), 0L))).toList());
    }

    // 새 사업과 실제 관리자의 생성 감사를 한 트랜잭션에 저장한다.
    @Transactional
    public BusinessResponse create(AuthResponse.UserInfo user, CreateBusinessRequest request) {
        requireAdmin(user);
        requireUniqueName(request.name(), null);
        var business = saveSettings(new Business(request.name(), request.sortOrder(), request.isActive()));
        var result = BusinessInfo.from(business, 0);
        audit(user, business.getId(), "BUSINESS_CREATE", null, result);
        return new BusinessResponse(result);
    }

    // 현재 버전으로 이름·순서·숨김을 교체하고 동일 값은 버전·감사를 늘리지 않는다.
    @Transactional
    public BusinessResponse update(AuthResponse.UserInfo user, String businessId, UpdateBusinessRequest request) {
        requireAdmin(user);
        var business = businesses.findLockedById(id(businessId))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (business.getVersion() != request.version()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        requireUniqueName(request.name(), business.getId());
        var before = BusinessInfo.from(business, courseCount(business.getId()));
        if (business.changeSettings(request.name(), request.sortOrder(), request.isActive())) {
            saveSettings(business);
            var after = BusinessInfo.from(business, before.courseCount());
            audit(user, business.getId(), "BUSINESS_UPDATE", before, after);
            return new BusinessResponse(after);
        }
        return new BusinessResponse(before);
    }

    // 동시 등록·이름 변경의 DB 중복도 같은 409로 처리하고 다른 무결성 오류는 보존한다.
    private Business saveSettings(Business business) {
        try {
            return businesses.saveAndFlush(business);
        } catch (DataIntegrityViolationException exception) {
            for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
                if (cause instanceof ConstraintViolationException violation
                        && "businesses_name_key".equals(violation.getConstraintName())) {
                    throw new BusinessException(ErrorCode.CONFLICT);
                }
            }
            throw exception;
        }
    }

    // 비활성 사업도 이름을 예약하며 자기 이름은 그대로 유지할 수 있다.
    private void requireUniqueName(String name, Long currentId) {
        if (businesses.findByName(name).filter(value -> !value.getId().equals(currentId)).isPresent()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
    }

    // 단일 변경 응답에 보관을 포함한 현재 과정 수를 제공한다.
    private long courseCount(Long id) {
        return businesses.countCourses(List.of(id)).stream().findFirst()
                .map(BusinessRepository.CourseCount::getCourseCount).orElse(0L);
    }

    // 조회용 관리자 화면 열람 역할과 실제 변경 권한을 구분한다.
    private void requireAdmin(AuthResponse.UserInfo user) {
        if (user == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        if (user.status() == UserStatus.PENDING) {
            throw new BusinessException(ErrorCode.APPROVAL_REQUIRED);
        }
        if (user.status() == UserStatus.INACTIVE) {
            throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
        }
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // 경로의 사업 ID를 양의 Long으로 검증한다.
    private long id(String value) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw invalid("businessId", "양의 정수 사업 ID를 입력해 주세요.");
        }
    }

    // 변경된 공개 설정과 당시 관리자 역할을 감사에 보존한다.
    private void audit(
            AuthResponse.UserInfo user, // 실제 변경 관리자
            long id, // 감사 대상 사업
            String action, // 생성 또는 설정 변경
            Object before, // 생성이면 null, 수정이면 변경 전 설정
            BusinessInfo after // 저장 후 설정
    ) {
        audits.saveAndFlush(new AuditLog(
                users.getReferenceById(Long.parseLong(user.id())), action, "BUSINESS", id,
                before == null ? null : mapper.writeValueAsString(before),
                mapper.writeValueAsString(new Change(after, UserRoleType.ADMIN)),
                clock.instant().truncatedTo(ChronoUnit.MICROS)));
    }

    // 입력 필드명을 유지한 공통 검증 오류를 만든다.
    private BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, List.of(new ErrorResponse.FieldError(field, message)));
    }

    private record Change(
            BusinessInfo business, // 저장 후 사업 설정

            UserRoleType actorRole // 변경 당시 관리자 역할
    ) {
    }
}
