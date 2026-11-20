package com.team1.portal.domain.organization.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.organization.dto.AreaResponse;
import com.team1.portal.domain.organization.dto.AreaResponse.AreaInfo;
import com.team1.portal.domain.organization.dto.AreaResponse.AreaList;
import com.team1.portal.domain.organization.dto.CreateAreaRequest;
import com.team1.portal.domain.organization.dto.UpdateAreaRequest;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.organization.repository.AreaRepository;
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
public class AreaManagementService {
    private final AreaRepository areas;
    private final UserRepository users;
    private final AuditLogRepository audits;
    private final ObjectMapper mapper;
    private final Clock clock;

    // 숨김 여부와 연결 과정 수를 같은 DB 스냅샷에서 읽는다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AreaList list(AuthResponse.UserInfo user, String state) {
        requireAdmin(user);
        if (!"all".equals(state) && !"active".equals(state) && !"inactive".equals(state)) {
            throw invalid("state", "all, active 또는 inactive를 선택해 주세요.");
        }
        var items = areas.findAllByOrderBySortOrderAscIdAsc().stream()
                .filter(area -> "all".equals(state) || area.isActive() == "active".equals(state)).toList();
        var counts = items.isEmpty() ? java.util.Map.<Long, AreaRepository.Usage>of()
                : areas.findUsage(items.stream().map(Area::getId).toList()).stream()
                        .collect(Collectors.toMap(AreaRepository.Usage::getAreaId,
                                value -> value));
        return new AreaList(items.stream()
                .map(area -> info(area, counts.get(area.getId()))).toList());
    }

    // 새 영역과 실제 관리자의 생성 감사를 한 트랜잭션에 저장한다.
    @Transactional
    public AreaResponse create(AuthResponse.UserInfo user, CreateAreaRequest request) {
        return createWithCode(user, "AREA-" + java.util.UUID.randomUUID(), request);
    }

    // 이관한 영역 코드를 유지하고 일반 등록과 같은 저장·감사를 수행한다.
    @Transactional
    public AreaResponse createWithCode(AuthResponse.UserInfo user, String code, CreateAreaRequest request) {
        requireAdmin(user);
        requireUniqueName(request.name(), null);
        var area = saveSettings(new Area(
                code, request.name(), request.sortOrder(),
                request.isActive(), request.allowCrossAreaView()
        ));
        var result = AreaInfo.from(area, 0, 0, false);
        audit(user, area.getId(), "AREA_CREATE", null, result);
        return new AreaResponse(result);
    }

    // 현재 버전으로 이름·순서·숨김을 교체하고 동일 값은 버전·감사를 늘리지 않는다.
    @Transactional
    public AreaResponse update(AuthResponse.UserInfo user, String areaId, UpdateAreaRequest request) {
        requireAdmin(user);
        var area = areas.findLockedById(id(areaId))
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (area.getVersion() != request.version()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        requireUniqueName(request.name(), area.getId());
        var before = info(area, usage(area.getId()));
        if (area.changeSettings(request.name(), request.sortOrder(), request.isActive(), request.allowCrossAreaView())) {
            saveSettings(area);
            var after = AreaInfo.from(area, before.courseCount(), before.userCount(), before.isInUse());
            audit(user, area.getId(), "AREA_UPDATE", before, after);
            return new AreaResponse(after);
        }
        return new AreaResponse(before);
    }

    // 현재 버전이며 어떤 직접 참조도 없는 영역만 삭제하고 감사는 별도로 보존한다.
    @Transactional
    public AreaResponse.Deleted delete(AuthResponse.UserInfo user, String areaId, Long version) {
        requireAdmin(user);
        long parsedId = id(areaId);
        if (version == null || version < 0) {
            throw invalid("version", "조회한 0 이상의 버전을 입력해 주세요.");
        }
        var area = areas.findLockedById(parsedId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (area.getVersion() != version) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        // 같은 트랜잭션에서 아직 flush하지 않은 참조도 native 조회에서 빠지지 않게 한다.
        areas.flush();
        var before = info(area, usage(parsedId));
        if (before.isInUse()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        try {
            areas.delete(area);
            areas.flush();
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
        audit(user, parsedId, "AREA_DELETE", before, null);
        return new AreaResponse.Deleted(areaId);
    }

    // 동시 등록·이름 변경의 DB 중복도 같은 409로 처리하고 다른 무결성 오류는 보존한다.
    private Area saveSettings(Area area) {
        try {
            return areas.saveAndFlush(area);
        } catch (DataIntegrityViolationException exception) {
            for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
                if (cause instanceof ConstraintViolationException violation
                        && ("areas_name_key".equals(violation.getConstraintName())
                        || "areas_code_key".equals(violation.getConstraintName()))) {
                    throw new BusinessException(ErrorCode.CONFLICT);
                }
            }
            throw exception;
        }
    }

    // 비활성 영역도 이름을 예약하며 자기 이름은 그대로 유지할 수 있다.
    private void requireUniqueName(String name, Long currentId) {
        if (areas.findByName(name).filter(value -> !value.getId().equals(currentId)).isPresent()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
    }

    // 현재 사용 여부와 과정 수를 단일 설정 응답으로 변환한다.
    private AreaInfo info(Area area, AreaRepository.Usage usage) {
        return AreaInfo.from(
                area, usage == null ? 0L : usage.getCourseCount(), usage == null ? 0L : usage.getUserCount(),
                usage != null && usage.getInUse()
        );
    }

    // 단일 변경 대상의 모든 직접 참조를 조회한다.
    private AreaRepository.Usage usage(Long id) {
        return areas.findUsage(List.of(id)).stream().findFirst().orElse(null);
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

    // 경로의 영역 ID를 양의 Long으로 검증한다.
    private long id(String value) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw invalid("areaId", "양의 정수 영역 ID를 입력해 주세요.");
        }
    }

    // 변경된 공개 설정과 당시 관리자 역할을 감사에 보존한다.
    private void audit(
            AuthResponse.UserInfo user, // 실제 변경 관리자
            long id, // 감사 대상 영역
            String action, // 생성 또는 설정 변경
            Object before, // 생성이면 null, 수정이면 변경 전 설정
            AreaInfo after // 저장 후 표시·타 영역 열람 설정, 삭제면 null
    ) {
        audits.saveAndFlush(new AuditLog(
                users.getReferenceById(Long.parseLong(user.id())), action, "AREA", id,
                before == null ? null : mapper.writeValueAsString(before),
                mapper.writeValueAsString(new Change(after, UserRoleType.ADMIN)),
                clock.instant().truncatedTo(ChronoUnit.MICROS)));
    }

    // 입력 필드명을 유지한 공통 검증 오류를 만든다.
    private BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, List.of(new ErrorResponse.FieldError(field, message)));
    }

    private record Change(
            AreaInfo area, // 저장 후 영역 표시 설정

            UserRoleType actorRole // 변경 당시 관리자 역할
    ) {
    }
}
