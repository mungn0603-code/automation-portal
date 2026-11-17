package com.team1.portal.domain.document.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.document.dto.DocumentCreateRequest;
import com.team1.portal.domain.document.dto.DocumentLinkCreateRequest;
import com.team1.portal.domain.document.dto.DocumentCreateResponse;
import com.team1.portal.domain.document.dto.DocumentPageQuery;
import com.team1.portal.domain.document.dto.DocumentResponse;
import com.team1.portal.domain.document.event.DocumentIndexRequested;
import com.team1.portal.domain.document.repository.DocumentRepository;
import com.team1.portal.domain.document.storage.DocumentFileStorage;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import com.team1.portal.domain.nlp.service.NlpManagementValidator;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.io.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static com.team1.portal.domain.nlp.service.NlpManagementValidator.invalid;
import static com.team1.portal.domain.nlp.service.NlpManagementValidator.parseId;

@Service
@RequiredArgsConstructor
public class DocumentService {
    private final DocumentRepository repository;
    private final DocumentFileStorage storage;
    private final BusinessRepository businesses;
    private final NlpManagementValidator validator;
    private final NlpKnowledgeStateRepository knowledge;
    private final AuditLogRepository audits;
    private final UserRepository users;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    // 관리자 입력을 확인하고 파일·메타데이터·공개 사업·감사를 등록하며 DB 롤백 시 파일을 정리한다.
    @Transactional
    public DocumentCreateResponse create(
            AuthResponse.UserInfo user, // 현재 인증된 관리자
            DocumentCreateRequest request, // 검증된 문서 메타데이터
            MultipartFile file // 저장할 PDF 원본
    ) {
        var ids = validateCreation(user, request);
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
        audits.save(new AuditLog(
                users.getReferenceById(Long.parseLong(user.id())), "CREATE_DOCUMENT", "DOCUMENT", id,
                null, mapper.writeValueAsString(request), now
        ));
        events.publishEvent(new DocumentIndexRequested(id));
        return new DocumentCreateResponse(Long.toString(id), "PENDING");
    }

    // 외부 주소를 수집하지 않고 링크 메타데이터·공개 사업·감사만 함께 등록한다.
    @Transactional
    public DocumentCreateResponse createLink(
            AuthResponse.UserInfo user, // 현재 인증된 관리자
            DocumentLinkCreateRequest request // 외부 주소와 공개 범위
    ) {
        var ids = validateCreation(user, request.metadata());
        String url = validateExternalUrl(request.externalUrl());
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        long id;
        try {
            id = repository.createLink(request.metadata(), url, ids, Long.parseLong(user.id()), now);
        } catch (DuplicateKeyException exception) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        audits.save(new AuditLog(
                users.getReferenceById(Long.parseLong(user.id())), "CREATE_DOCUMENT", "DOCUMENT", id,
                null, mapper.writeValueAsString(request), now
        ));
        return new DocumentCreateResponse(Long.toString(id), "READY");
    }

    // PDF·링크 등록에 같은 관리자·종류·공개 사업·제목 조건을 적용한다.
    private List<Long> validateCreation(AuthResponse.UserInfo user, DocumentCreateRequest request) {
        requireAdmin(user);
        long typeId = parseId(request.documentTypeId(), "documentTypeId");
        var ids = validator.validateBusinesses(request.businessScope(), request.businessIds(), List.of());
        if (!repository.activeTypeExists(typeId)) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        if (repository.titleExists(request.title())) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        return ids;
    }

    // 브라우저에서 열 수 있는 절대 HTTP(S) 주소만 허용하고 인증 정보가 포함된 주소는 거부한다.
    private String validateExternalUrl(String value) {
        try {
            var uri = java.net.URI.create(value);
            String scheme = uri.getScheme();
            if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || uri.getHost() == null || uri.getRawUserInfo() != null
                    || uri.getPort() > 65535) {
                throw new IllegalArgumentException();
            }
            return scheme.toLowerCase(java.util.Locale.ROOT) + value.substring(value.indexOf(':'));
        } catch (IllegalArgumentException exception) {
            throw invalid("externalUrl", "인증 정보 없는 올바른 HTTP(S) 주소를 입력해 주세요.");
        }
    }

    // 관리자 등록 화면에서 선택할 활성 문서 종류를 제공한다.
    @Transactional(readOnly = true)
    public List<DocumentResponse.Type> types(AuthResponse.UserInfo user) {
        requireAdmin(user);
        return repository.types();
    }

    // 사용자 사업 공개 범위 또는 관리자 삭제 상태 조건으로 전체 건수·페이지를 함께 읽는다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DocumentResponse.Page list(
            AuthResponse.UserInfo user,
            String businessId,
            boolean admin,
            String state,
            DocumentPageQuery query
    ) {
        requireUser(user);
        Long business = null;
        if (admin) {
            requireAdmin(user);
            if (!List.of("active", "deleted").contains(state)) {
                throw invalid("state");
            }
        } else {
            business = activeBusiness(businessId);
        }
        query.validate();
        long total = repository.count(business, admin && "deleted".equals(state));
        var items = repository.list(
                business, admin && "deleted".equals(state), query.size(), query.page() * query.size()
        );
        return new DocumentResponse.Page(items.stream().map(DocumentRepository.Row::metadata).toList(),
                query.page(), query.size(), total, (total + query.size() - 1) / query.size());
    }

    // 저장 경로를 외부에 노출하지 않고 현재 권한으로 PDF 원본의 열람 리소스를 반환한다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public FileView file(AuthResponse.UserInfo user, String documentId, String businessId, boolean admin) {
        requireUser(user);
        if (admin) {
            requireAdmin(user);
        }
        Long business = admin ? null : activeBusiness(businessId);
        var row = repository.find(parseId(documentId, "documentId"), business, false)
                .filter(value -> value.metadata().deletedAt() == null)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (!"FILE".equals(row.metadata().sourceType())) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        return new FileView(storage.resource(row.storageKey()), row.metadata().originalFilename());
    }

    // 내용 판을 확인해 문서를 비노출 처리하고 참조·감사는 보존한 채 외부 정리를 예약한다.
    @Transactional
    public void delete(AuthResponse.UserInfo user, String documentId, int contentRevision) {
        requireAdmin(user);
        knowledge.lockRevision();
        long id = parseId(documentId, "documentId");
        var row = repository.find(id, null, true).filter(value -> value.metadata().deletedAt() == null)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (row.metadata().contentRevision() != contentRevision) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        repository.markDeleted(id, now);
        knowledge.advance(now);
        audits.save(new AuditLog(users.getReferenceById(Long.parseLong(user.id())), "DELETE_DOCUMENT", "DOCUMENT", id,
                mapper.writeValueAsString(row.metadata()), null, now));
        events.publishEvent(new DocumentIndexRequested(id));
    }

    // 관리자 조치 뒤 현재 PDF 색인 또는 삭제 정리를 다시 예약한다.
    @Transactional
    public void retryIndex(AuthResponse.UserInfo user, String documentId) {
        requireAdmin(user);
        long id = parseId(documentId, "documentId");
        var row = repository.find(id, null, true)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (row.metadata().deletedAt() == null && !"FILE".equals(row.metadata().sourceType())) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        repository.retry(id, clock.instant());
        events.publishEvent(new DocumentIndexRequested(id));
    }

    // 문서 열람은 역할과 무관하게 활성 계정에 제공한다.
    private void requireUser(AuthResponse.UserInfo user) {
        if (user == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        if (user.status() == UserStatus.PENDING) {
            throw new BusinessException(ErrorCode.APPROVAL_REQUIRED);
        }
        if (user.status() != UserStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
        }
    }

    // 질문 API와 같은 기준으로 선택 사업의 존재·활성 상태를 확인한다.
    private long activeBusiness(String value) {
        long id = parseId(value, "businessId");
        businesses.findById(id).filter(business -> business.isActive())
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        return id;
    }

    public record FileView(
            Resource resource, // 인증 뒤 전달할 반복 열람 리소스

            String filename // Content-Disposition 표시 이름
    ) {
    }

    // 로그인·계정 상태와 실제 관리자 역할을 확인하며 관리자 열람 전용은 거부한다.
    private void requireAdmin(AuthResponse.UserInfo user) {
        requireUser(user);
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }
}
