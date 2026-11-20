package com.team1.portal.domain.organization.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.organization.dto.OrgUnitResponse;
import com.team1.portal.domain.organization.dto.OrgUnitResponse.OrgUnitInfo;
import com.team1.portal.domain.organization.dto.OrgUnitResponse.OrgUnitList;
import com.team1.portal.domain.organization.dto.CreateOrgUnitRequest;
import com.team1.portal.domain.organization.dto.UpdateOrgUnitRequest;
import com.team1.portal.domain.organization.entity.OrgUnit;
import com.team1.portal.domain.organization.repository.OrgUnitRepository;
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
public class OrgUnitManagementService {
    private final OrgUnitRepository orgUnits;
    private final UserRepository users;
    private final AuditLogRepository audits;
    private final ObjectMapper mapper;
    private final Clock clock;

    // 숨김 여부와 연결 과정 수를 같은 DB 스냅샷에서 읽는다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public OrgUnitList list(AuthResponse.UserInfo user, String state) {
        requireAdmin(user);
        if (!"all".equals(state) && !"active".equals(state) && !"inactive".equals(state)) {
            throw invalid("state", "all, active 또는 inactive를 선택해 주세요.");
        }
        var items = orgUnits.findAllByOrderBySortOrderAscIdAsc().stream()
                .filter(orgUnit -> "all".equals(state) || orgUnit.isActive() == "active".equals(state)).toList();
        var counts = items.isEmpty() ? java.util.Map.<Long, OrgUnitRepository.Usage>of()
                : orgUnits.findUsage(items.stream().map(OrgUnit::getId).toList()).stream()
                        .collect(Collectors.toMap(OrgUnitRepository.Usage::getOrgUnitId,
                                value -> value));
        return new OrgUnitList(items.stream()
                .map(orgUnit -> info(orgUnit, counts.get(orgUnit.getId()))).toList());
    }

    // 새 조직과 실제 관리자의 생성 감사를 한 트랜잭션에 저장한다.
    @Transactional
    public OrgUnitResponse create(AuthResponse.UserInfo user, CreateOrgUnitRequest request) {
        return createWithClosure(user, request, false);
    }

    // 파일에 저장된 폐쇄 여부로 조직을 등록하고 생성 감사를 보존한다.
    @Transactional
    public OrgUnitResponse createWithClosure(AuthResponse.UserInfo user, CreateOrgUnitRequest request, boolean closed) {
        requireAdmin(user);
        requireUniqueName(request.name(), null);
        var orgUnit = saveSettings(new OrgUnit(request.name(), request.sortOrder(), request.isActive(), closed));
        var result = OrgUnitInfo.from(orgUnit, 0, 0, false);
        audit(user, orgUnit.getId(), "ORG_UNIT_CREATE", null, result);
        return new OrgUnitResponse(result);
    }

    // 현재 버전으로 이름·순서·숨김을 교체하고 동일 값은 버전·감사를 늘리지 않는다.
    @Transactional
    public OrgUnitResponse update(AuthResponse.UserInfo user, String orgUnitId, UpdateOrgUnitRequest request) {
        return updateWithClosure(user, orgUnitId, request, null);
    }

    // 폐쇄 여부를 받은 이관만 해당 상태를 변경하며 소속·역할·과정 연결을 유지한다.
    @Transactional
    public OrgUnitResponse updateWithClosure(
            AuthResponse.UserInfo user, String orgUnitId, UpdateOrgUnitRequest request, Boolean closed
    ) {
        requireAdmin(user);
        var orgUnit = orgUnits.findLockedById(id(orgUnitId))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (orgUnit.getVersion() != request.version()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        requireUniqueName(request.name(), orgUnit.getId());
        var before = info(orgUnit, usage(orgUnit.getId()));
        boolean targetClosed = closed == null ? orgUnit.isClosed() : closed;
        if (orgUnit.changeSettings(request.name(), request.sortOrder(), request.isActive(), targetClosed)) {
            saveSettings(orgUnit);
            var after = OrgUnitInfo.from(orgUnit, before.courseCount(), before.userCount(), before.isInUse());
            audit(user, orgUnit.getId(), "ORG_UNIT_UPDATE", before, after);
            return new OrgUnitResponse(after);
        }
        return new OrgUnitResponse(before);
    }

    // 현재 버전이며 어떤 직접 참조도 없는 조직만 삭제하고 감사는 별도로 보존한다.
    @Transactional
    public OrgUnitResponse.Deleted delete(AuthResponse.UserInfo user, String orgUnitId, Long version) {
        requireAdmin(user);
        long parsedId = id(orgUnitId);
        if (version == null || version < 0) {
            throw invalid("version", "조회한 0 이상의 버전을 입력해 주세요.");
        }
        var orgUnit = orgUnits.findLockedById(parsedId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (orgUnit.getVersion() != version) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        // 같은 트랜잭션에서 아직 flush하지 않은 참조도 native 조회에서 빠지지 않게 한다.
        orgUnits.flush();
        var before = info(orgUnit, usage(parsedId));
        if (before.isInUse()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        try {
            orgUnits.delete(orgUnit);
            orgUnits.flush();
        } catch (DataIntegrityViolationException exception) {
            // 참조 생성과 경합했거나 후속 FK가 추가돼도 연결을 끊지 않고 삭제를 거부한다.
            for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
                if (cause instanceof ConstraintViolationException violation
                        && "23503".equals(violation.getSQLState())) {
                    throw new BusinessException(ErrorCode.CONFLICT);
                }
            }
            throw exception;
        }
        audit(user, parsedId, "ORG_UNIT_DELETE", before, null);
        return new OrgUnitResponse.Deleted(orgUnitId);
    }

    // 동시 등록·이름 변경의 DB 중복도 같은 409로 처리하고 다른 무결성 오류는 보존한다.
    private OrgUnit saveSettings(OrgUnit orgUnit) {
        try {
            return orgUnits.saveAndFlush(orgUnit);
        } catch (DataIntegrityViolationException exception) {
            for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
                if (cause instanceof ConstraintViolationException violation
                        && "org_units_name_key".equals(violation.getConstraintName())) {
                    throw new BusinessException(ErrorCode.CONFLICT);
                }
            }
            throw exception;
        }
    }

    // 비활성 조직 단위도 이름을 예약하며 자기 이름은 그대로 유지할 수 있다.
    private void requireUniqueName(String name, Long currentId) {
        if (orgUnits.findByName(name).filter(value -> !value.getId().equals(currentId)).isPresent()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
    }

    // 현재 사용 여부와 과정 수를 단일 설정 응답으로 변환한다.
    private OrgUnitInfo info(OrgUnit orgUnit, OrgUnitRepository.Usage usage) {
        return OrgUnitInfo.from(
                orgUnit, usage == null ? 0L : usage.getCourseCount(), usage == null ? 0L : usage.getUserCount(),
                usage != null && usage.getInUse()
        );
    }

    // 단일 변경 대상의 모든 직접 참조를 조회한다.
    private OrgUnitRepository.Usage usage(Long id) {
        return orgUnits.findUsage(List.of(id)).stream().findFirst().orElse(null);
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

    // 경로의 조직 단위 ID를 양의 Long으로 검증한다.
    private long id(String value) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw invalid("orgUnitId", "양의 정수 조직 단위 ID를 입력해 주세요.");
        }
    }

    // 변경된 공개 설정과 당시 관리자 역할을 감사에 보존한다.
    private void audit(
            AuthResponse.UserInfo user, // 실제 변경 관리자
            long id, // 감사 대상 조직 단위
            String action, // 생성 또는 설정 변경
            Object before, // 생성이면 null, 수정이면 변경 전 설정
            OrgUnitInfo after // 저장 후 표시 설정, 삭제면 null
    ) {
        audits.saveAndFlush(new AuditLog(
                users.getReferenceById(Long.parseLong(user.id())), action, "ORG_UNIT", id,
                before == null ? null : mapper.writeValueAsString(before),
                mapper.writeValueAsString(new Change(after, UserRoleType.ADMIN)),
                clock.instant().truncatedTo(ChronoUnit.MICROS)));
    }

    // 입력 필드명을 유지한 공통 검증 오류를 만든다.
    private BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, List.of(new ErrorResponse.FieldError(field, message)));
    }

    private record Change(
            OrgUnitInfo orgUnit, // 저장 후 조직 표시 설정, 삭제면 null

            UserRoleType actorRole // 변경 당시 관리자 역할
    ) {
    }
}
