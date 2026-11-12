package com.team1.portal.domain.document.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.document.dto.DocumentCreateRequest;
import com.team1.portal.domain.document.dto.DocumentCreateResponse;
import com.team1.portal.domain.document.repository.DocumentRepository;
import com.team1.portal.domain.document.storage.DocumentFileStorage;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Service
@RequiredArgsConstructor
public class DocumentService {
    private final DocumentRepository repository;
    private final DocumentFileStorage storage;
    private final BusinessRepository businesses;
    private final NlpKnowledgeStateRepository knowledge;
    private final AuditLogRepository audits;
    private final UserRepository users;
    private final ObjectMapper mapper;
    private final Clock clock;

    // 관리자 입력을 확인하고 파일·메타데이터·공개 사업·감사를 등록하며 DB 롤백 시 파일을 정리한다.
    @Transactional
    public DocumentCreateResponse create(
            AuthResponse.UserInfo user, // 현재 인증된 관리자
            DocumentCreateRequest request, // 검증된 문서 메타데이터
            MultipartFile file // 저장할 PDF 원본
    ) {
        requireAdmin(user);
        knowledge.lockRevision();
        long typeId = parseId(request.documentTypeId(), "documentTypeId");
        var ids = request.businessIds().stream().map(value -> parseId(value, "businessIds")).sorted().toList();
        if (("ALL".equals(request.businessScope()) && !ids.isEmpty())
                || ("SELECTED".equals(request.businessScope()) && ids.isEmpty())
                || ids.stream().distinct().count() != ids.size()
                || (!ids.isEmpty() && businesses.countByIdInAndActiveTrue(ids) != ids.size())) {
            throw invalid("businessIds");
        }
        if (!repository.activeTypeExists(typeId)) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        if (repository.titleExists(request.title())) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("문서 등록에는 트랜잭션이 필요합니다.");
        }
        var stored = storage.store(file);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            // 롤백이 확정된 경우만 정리하고 커밋 결과를 알 수 없는 파일은 보존한다.
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    storage.delete(stored.key());
                }
            }
        });
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        long id;
        try {
            id = repository.create(request, stored, ids, Long.parseLong(user.id()), now);
        } catch (DuplicateKeyException exception) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        knowledge.advance(now);
        audits.save(new AuditLog(
                users.getReferenceById(Long.parseLong(user.id())), "CREATE_DOCUMENT", "DOCUMENT", id,
                null, mapper.writeValueAsString(request), now
        ));
        return new DocumentCreateResponse(Long.toString(id), "PENDING");
    }

    // 로그인·계정 상태와 실제 관리자 역할을 확인하며 관리자 열람 전용은 거부한다.
    private void requireAdmin(AuthResponse.UserInfo user) {
        if (user == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        if (user.status() == UserStatus.PENDING) {
            throw new BusinessException(ErrorCode.APPROVAL_REQUIRED);
        }
        if (user.status() != UserStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
        }
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // 문자열 ID의 양의 정수 형식과 Long 범위를 확인한다.
    private long parseId(String value, String field) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw invalid(field);
        }
    }

    // 입력 원문 대신 필드 이름과 고정 안내만 반환한다.
    private BusinessException invalid(String field) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, List.of(
                new ErrorResponse.FieldError(field, "입력 값과 공개 범위를 확인해 주세요.")
        ));
    }
}
