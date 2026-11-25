package com.team1.portal.domain.document.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.document.dto.DocumentCreateRequest;
import com.team1.portal.domain.document.dto.DocumentLinkCreateRequest;
import com.team1.portal.domain.document.dto.DocumentCreateResponse;
import com.team1.portal.domain.document.dto.DocumentPageQuery;
import com.team1.portal.domain.document.dto.DocumentReplaceRequest;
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
        var stored = storeForTransaction(file);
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

    // 현재 판을 잠그고 새 파일·이전 판·감사·재색인 예약을 함께 커밋한다.
    @Transactional
    public DocumentResponse.Replaced replace(
            AuthResponse.UserInfo user, // 현재 인증 관리자
            String documentId, // 동일 ID를 유지할 FILE 문서
            DocumentReplaceRequest request, // 교체 전 확인한 내용 판
            MultipartFile file // 새 PDF 원본
    ) {
        var row = lockedFile(user, documentId, request.contentRevision());
        long id = row.id();
        var before = row.metadata();
        repository.snapshotVersion(id, Long.parseLong(before.createdBy().id()), before.updatedAt());
        var stored = storeForTransaction(file);
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        repository.replaceFile(id, stored, now);
        repository.snapshotVersion(id, Long.parseLong(user.id()), now);
        knowledge.advance(now);
        var result = new DocumentResponse.Replaced(documentId, before.contentRevision() + 1, "PENDING");
        audits.save(new AuditLog(users.getReferenceById(Long.parseLong(user.id())),
                "REPLACE_DOCUMENT_FILE", "DOCUMENT", id, mapper.writeValueAsString(before),
                mapper.writeValueAsString(result), now));
        events.publishEvent(new DocumentIndexRequested(id));
        return result;
    }

    // 과거 PDF를 새 내용 판으로 복원하며 기존 판·원본을 모두 보존하고 다시 색인한다.
    @Transactional
    public DocumentResponse.Replaced restoreVersion(
            AuthResponse.UserInfo user, // 현재 인증 관리자
            String documentId, // 동일 ID를 유지할 미삭제 FILE 문서
            int targetRevision, // 복원할 과거 내용 판
            DocumentReplaceRequest request // 현재 내용 판 충돌 확인값
    ) {
        var row = lockedFile(user, documentId, request.contentRevision());
        if (targetRevision < 1) {
            throw invalid("targetRevision");
        }
        if (targetRevision == row.metadata().contentRevision()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var target = repository.version(row.id(), targetRevision)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (!"FILE".equals(target.metadata().sourceType())) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        storage.resource(target.storageKey());
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        repository.snapshotVersion(
                row.id(), Long.parseLong(row.metadata().createdBy().id()), row.metadata().updatedAt()
        );
        repository.restoreVersion(row.id(), targetRevision, now);
        repository.snapshotVersion(row.id(), Long.parseLong(user.id()), now);
        knowledge.advance(now);
        var result = new DocumentResponse.Replaced(documentId, row.metadata().contentRevision() + 1, "PENDING");
        var after = java.util.Map.of("restoredFromRevision", targetRevision, "document", result);
        audits.save(new AuditLog(
                users.getReferenceById(Long.parseLong(user.id())), "RESTORE_DOCUMENT_VERSION", "DOCUMENT", row.id(),
                mapper.writeValueAsString(row.metadata()), mapper.writeValueAsString(after), now
        ));
        events.publishEvent(new DocumentIndexRequested(row.id()));
        return result;
    }

    // 교체·복원은 같은 지식→문서 잠금 순서와 현재 내용 판·파일 종류 조건을 적용한다.
    private DocumentRepository.Row lockedFile(
            AuthResponse.UserInfo user, // 현재 관리자 권한을 확인할 사용자
            String documentId, // 잠글 미삭제 문서 ID
            int expectedRevision // 요청에서 확인한 현재 판
    ) {
        requireAdmin(user);
        knowledge.lockRevision();
        long id = parseId(documentId, "documentId");
        var row = repository.find(id, null, true).filter(value -> value.metadata().deletedAt() == null)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var before = row.metadata();
        if (!"FILE".equals(before.sourceType()) || before.contentRevision() != expectedRevision
                || before.contentRevision() == Integer.MAX_VALUE) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        return row;
    }

    // 새 파일만 확정된 롤백에서 삭제하며 이전 판의 원본은 유지한다.
    private DocumentFileStorage.StoredFile storeForTransaction(MultipartFile file) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()
                || !TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalStateException("문서 파일 저장에는 트랜잭션이 필요합니다.");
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
        return stored;
    }

    // 현재 공개 범위로 접근 가능한 문서의 보존된 내용 판을 페이지로 제공한다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DocumentResponse.VersionPage versions(
            AuthResponse.UserInfo user, // 현재 인증 사용자
            String documentId, // 버전을 조회할 문서
            String businessId, // 일반 사용자가 선택한 활성 사업, 관리자 조회는 null
            boolean admin, // 관리자 전용 조회 여부
            DocumentPageQuery query // 버전 목록 페이지 조건
    ) {
        var row = visibleDocument(user, documentId, businessId, admin);
        query.validate();
        long total = repository.versionCount(row.id());
        var items = repository.versions(row.id(), query.size(), query.page() * query.size());
        return new DocumentResponse.VersionPage(items.stream().map(DocumentRepository.VersionRow::metadata).toList(),
                query.page(), query.size(), total, (total + query.size() - 1) / query.size());
    }

    // 과거 판도 현재 문서의 공개 범위를 재검사한 뒤 PDF 원본을 반환한다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public FileView versionFile(
            AuthResponse.UserInfo user, // 현재 인증 사용자
            String documentId, // 현재 접근 권한을 검사할 문서
            int revision, // 열람할 내용 판, 1 이상
            String businessId, // 일반 사용자가 선택한 활성 사업
            boolean admin // 관리자 전용 열람 여부
    ) {
        var row = visibleDocument(user, documentId, businessId, admin);
        if (revision < 1) {
            throw invalid("contentRevision");
        }
        var version = repository.version(row.id(), revision)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (!"FILE".equals(version.metadata().sourceType())) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        return new FileView(storage.resource(version.storageKey()), version.metadata().originalFilename());
    }

    // 일반·버전 조회에 같은 계정 상태·관리자 여부·현재 공개 범위를 적용한다.
    private DocumentRepository.Row visibleDocument(
            AuthResponse.UserInfo user, // 현재 계정 상태를 확인할 사용자
            String documentId, // 미삭제 문서 ID
            String businessId, // 일반 조회의 활성 사업 ID
            boolean admin // 관리자 전용 조회 여부
    ) {
        requireUser(user);
        if (admin) {
            requireAdmin(user);
        }
        Long business = admin ? null : activeBusiness(businessId);
        return repository.find(parseId(documentId, "documentId"), business, false)
                .filter(value -> value.metadata().deletedAt() == null)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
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
        Long business = null;
        if (admin) {
            requireAdmin(user);
            if (!List.of("active", "deleted").contains(state)) {
                throw invalid("state");
            }
        } else {
            business = requireReadableBusiness(user, businessId);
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
        var row = visibleDocument(user, documentId, businessId, admin);
        if (!"FILE".equals(row.metadata().sourceType())) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        return new FileView(storage.resource(row.storageKey()), row.metadata().originalFilename());
    }

    // 관리자의 삭제 확인 창에 현재 내용 판과 보존되는 Q&A 참조 수를 제공한다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DocumentResponse.DeletionContext deletionContext(AuthResponse.UserInfo user, String documentId) {
        var row = visibleDocument(user, documentId, null, true);
        return new DocumentResponse.DeletionContext(
                row.metadata().id(), row.metadata().title(), row.metadata().contentRevision(),
                repository.referencingQaCount(row.id())
        );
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
        repository.snapshotVersion(id, Long.parseLong(row.metadata().createdBy().id()), row.metadata().updatedAt());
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

    // 일반 문서 목록과 동일하게 활성 사용자와 선택 사업을 확인한다.
    long requireReadableBusiness(AuthResponse.UserInfo user, String businessId) {
        requireUser(user);
        return activeBusiness(businessId);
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
