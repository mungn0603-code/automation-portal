package com.team1.portal.domain.document.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.document.dto.CreateDocumentTypeRequest;
import com.team1.portal.domain.document.dto.UpdateDocumentTypeRequest;
import com.team1.portal.domain.document.dto.DocumentTypeResponse;
import com.team1.portal.domain.document.dto.DocumentTypeResponse.DocumentTypeInfo;
import com.team1.portal.domain.document.dto.DocumentTypeResponse.DocumentTypeList;
import com.team1.portal.domain.document.repository.DocumentTypeRepository;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.DataIntegrityViolationException;

import java.sql.SQLException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class DocumentTypeManagementService {
    private final DocumentTypeRepository types;
    private final UserRepository users;
    private final AuditLogRepository audits;
    private final ObjectMapper mapper;
    private final Clock clock;

    // 관리자에게 숨긴 종류와 현재 문서 연결 수를 제공한다.
    public DocumentTypeList list(AuthResponse.UserInfo user, String state) {
        requireAdmin(user);
        if (!"all".equals(state) && !"active".equals(state) && !"inactive".equals(state)) {
            throw invalid("state", "all, active 또는 inactive를 선택해 주세요.");
        }
        return new DocumentTypeList(types.list(state));
    }

    // 새 문서 종류와 실제 관리자의 감사를 함께 저장한다.
    @Transactional
    public DocumentTypeResponse create(AuthResponse.UserInfo user, CreateDocumentTypeRequest request) {
        requireAdmin(user);
        requireUniqueName(request.name(), null);
        DocumentTypeInfo created;
        try {
            created = types.create(request.name(), request.sortOrder(), request.isActive());
        } catch (DuplicateKeyException exception) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        audit(user, "DOCUMENT_TYPE_CREATE", null, created);
        return new DocumentTypeResponse(created);
    }

    // 현재 버전의 표시 설정만 수정하고 동일 값은 저장·감사를 생략한다.
    @Transactional
    public DocumentTypeResponse update(
            AuthResponse.UserInfo user, // 실제 요청 관리자
            String documentTypeId, // 변경할 문서 종류
            UpdateDocumentTypeRequest request // 현재 버전과 전체 표시 설정
    ) {
        requireAdmin(user);
        long parsedId = id(documentTypeId);
        var before = types.findLocked(parsedId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (before.version() != request.version()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        requireUniqueName(request.name(), parsedId);
        if (before.name().equals(request.name()) && before.sortOrder() == request.sortOrder()
                && before.isActive() == request.isActive()) {
            return new DocumentTypeResponse(before);
        }
        try {
            if (!types.update(parsedId, request.version(), request.name(), request.sortOrder(), request.isActive())) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
        } catch (DuplicateKeyException exception) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var after = new DocumentTypeInfo(documentTypeId, request.name(), request.sortOrder(), request.isActive(),
                before.version() + 1, before.documentCount(), before.isInUse());
        audit(user, "DOCUMENT_TYPE_UPDATE", before, after);
        return new DocumentTypeResponse(after);
    }

    // 문서 참조가 없는 현재 버전의 종류만 삭제하고 감사는 보존한다.
    @Transactional
    public DocumentTypeResponse.Deleted delete(AuthResponse.UserInfo user, String documentTypeId, Long version) {
        requireAdmin(user);
        long parsedId = id(documentTypeId);
        if (version == null || version < 0) {
            throw invalid("version", "조회한 0 이상의 버전을 입력해 주세요.");
        }
        var before = types.findLocked(parsedId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (before.version() != version || before.isInUse()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        try {
            if (!types.delete(parsedId, version)) {
                throw new BusinessException(ErrorCode.CONFLICT);
            }
        } catch (DataIntegrityViolationException exception) {
            // 검사 후 새 문서가 연결돼도 외래 키로 보호하며 다른 저장 오류는 유지한다.
            for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
                if (cause instanceof SQLException sql && "23503".equals(sql.getSQLState())) {
                    throw new BusinessException(ErrorCode.CONFLICT);
                }
            }
            throw exception;
        }
        audit(user, "DOCUMENT_TYPE_DELETE", before, null);
        return new DocumentTypeResponse.Deleted(documentTypeId);
    }

    // 비활성 종류도 이름을 예약하며 자기 이름은 그대로 사용할 수 있다.
    private void requireUniqueName(String name, Long currentId) {
        if (types.nameExists(name, currentId)) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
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

    // 경로의 문서 종류 ID를 양의 Long으로 검증한다.
    private long id(String value) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw invalid("documentTypeId", "양의 정수 문서 종류 ID를 입력해 주세요.");
        }
    }

    // 문서 내용과 별개로 종류 설정의 변경 전후 및 당시 관리자 역할을 남긴다.
    private void audit(
            AuthResponse.UserInfo user, // 실제 관리자
            String action, // 생성 또는 설정 변경
            DocumentTypeInfo before, // 생성이면 null
            DocumentTypeInfo after // 저장 후 설정과 참조 현황, 삭제면 null
    ) {
        var target = after == null ? before : after;
        audits.saveAndFlush(new AuditLog(
                users.getReferenceById(Long.parseLong(user.id())), action, "DOCUMENT_TYPE", Long.parseLong(target.id()),
                before == null ? null : mapper.writeValueAsString(before),
                mapper.writeValueAsString(new Change(after, UserRoleType.ADMIN)),
                clock.instant().truncatedTo(ChronoUnit.MICROS)));
    }

    // 오류를 입력 필드와 함께 반환한다.
    private BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, List.of(new ErrorResponse.FieldError(field, message)));
    }

    private record Change(
            DocumentTypeInfo documentType, // 저장 후 종류 설정

            UserRoleType actorRole // 변경 당시 관리자 역할
    ) {
    }
}
