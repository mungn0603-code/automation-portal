package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.NlpPageQuery;
import com.team1.portal.domain.nlp.dto.NlpQaSaveRequest;
import com.team1.portal.domain.nlp.dto.NlpQaSaveResponse;
import com.team1.portal.domain.nlp.dto.NlpQaDetailResponse;
import com.team1.portal.domain.nlp.dto.NlpQaListResponse;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import com.team1.portal.domain.nlp.repository.NlpQaRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;

import static com.team1.portal.domain.nlp.service.NlpManagementValidator.invalid;
import static com.team1.portal.domain.nlp.service.NlpManagementValidator.parseId;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class NlpQaService {
    private final NlpQaRepository repository;
    private final NlpKnowledgeStateRepository knowledge;
    private final AuditLogRepository audits;
    private final UserRepository users;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final NlpManagementValidator validator;

    // 판을 잠가 연결 입력을 확인하고 Q&A·판 증가·감사를 한 트랜잭션으로 등록한다.
    @Transactional
    public NlpQaSaveResponse create(AuthResponse.UserInfo user, NlpQaSaveRequest request) {
        QuestionLogService.requireAdmin(user);
        return create(user, request, false);
    }

    // 원본 키로 이관할 Q&A를 찾고 등록 또는 수정 규칙을 적용한다.
    @Transactional
    public void importEntry(AuthResponse.UserInfo user, NlpQaSaveRequest request) {
        QuestionLogService.requireAdmin(user);
        repository.findIdByKey(request.qaKey()).ifPresentOrElse(
                id -> update(user, id, request, true),
                () -> create(user, request, true)
        );
    }

    // 새 Q&A와 판·감사를 함께 저장한다.
    private NlpQaSaveResponse create(
            AuthResponse.UserInfo user, NlpQaSaveRequest request, boolean importing
    ) {
        if (knowledge.lockRevision() != request.revision()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var ids = importing ? validator.validateImportedBusinesses(request.businessScope(), request.businessIds())
                : validator.validateBusinesses(request.businessScope(), request.businessIds(), List.of());
        Long source = validateSource(request.sourceDocumentId(), request.sourcePage());
        if (repository.keyExists(request.qaKey())) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        long id;
        try {
            id = repository.create(request, ids, source, now);
        } catch (DuplicateKeyException exception) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        long revision = knowledge.advance(now);
        audits.save(new AuditLog(
                users.getReferenceById(Long.parseLong(user.id())), "CREATE_NLP_QA", "NLP_QA", id,
                null, mapper.writeValueAsString(request), now
        ));
        return new NlpQaSaveResponse(Long.toString(id), revision);
    }

    // 원본·공개 사업을 교체하고 실제 변경이 있을 때만 판·전후 감사를 함께 저장한다.
    @Transactional
    public NlpQaSaveResponse update(
            AuthResponse.UserInfo user,
            String qaId,
            NlpQaSaveRequest request
    ) {
        QuestionLogService.requireAdmin(user);
        return update(user, qaId, request, false);
    }

    // 기존 원본을 비교하고 실제 변경만 판과 감사에 반영한다.
    private NlpQaSaveResponse update(
            AuthResponse.UserInfo user, String qaId, NlpQaSaveRequest request, boolean importing
    ) {
        long id = parseId(qaId, "qaId");
        long currentRevision = knowledge.lockRevision();
        if (currentRevision != request.revision()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var before = repository.findDetail(id, currentRevision)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var ids = importing ? validator.validateImportedBusinesses(request.businessScope(), request.businessIds())
                : validator.validateBusinesses(
                        request.businessScope(), request.businessIds(),
                        before.businessIds().stream().map(Long::valueOf).toList()
                );
        Long source = validateSource(request.sourceDocumentId(), request.sourcePage(),
                !Objects.equals(before.sourceDocumentId(), request.sourceDocumentId()));
        var after = detailOf(id, currentRevision, request, ids);
        if (before.equals(after)) {
            return new NlpQaSaveResponse(Long.toString(id), currentRevision);
        }
        if (repository.keyExistsExcept(request.qaKey(), id)) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        try {
            repository.update(id, request, ids, source, now);
        } catch (DuplicateKeyException exception) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        long revision = knowledge.advance(now);
        audits.save(new AuditLog(
                users.getReferenceById(Long.parseLong(user.id())), "UPDATE_NLP_QA", "NLP_QA", id,
                mapper.writeValueAsString(before), mapper.writeValueAsString(detailOf(id, revision, request, ids)), now
        ));
        return new NlpQaSaveResponse(Long.toString(id), revision);
    }

    // 선택 출처와 쪽수의 조합 및 미삭제 문서 여부를 확인한다.
    private Long validateSource(String sourceDocumentId, Integer sourcePage) {
        return validateSource(sourceDocumentId, sourcePage, true);
    }

    // 출처 형식과 쪽수 조합은 항상 검사하고 변경된 문서만 현재 존재 여부를 확인한다.
    private Long validateSource(String sourceDocumentId, Integer sourcePage, boolean checkExists) {
        Long source = sourceDocumentId == null ? null : parseId(sourceDocumentId, "sourceDocumentId");
        if (sourcePage != null && (source == null || sourcePage < 1)) {
            throw invalid("sourcePage", "출처 문서를 지정하고 1 이상의 쪽수를 입력해 주세요.");
        }
        if (source != null && checkExists && !repository.sourceExists(source)) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        return source;
    }

    // 비교·감사에 사용할 저장 후 원본을 같은 상세 구조로 구성한다.
    private NlpQaDetailResponse detailOf(
            long id, // 변경할 Q&A ID
            long revision, // 비교 또는 감사에 사용할 전체 지식 판
            NlpQaSaveRequest request, // 저장할 원문·출처·상태
            List<Long> businessIds // 정렬한 공개 사업 ID
    ) {
        return new NlpQaDetailResponse(
                Long.toString(id), revision, request.qaKey(), request.question(), request.answer(),
                request.businessScope(), businessIds.stream().map(String::valueOf).toList(),
                request.sourceDocumentId(), request.sourcePage(), request.active()
        );
    }

    // 실제 관리자에게 비활성을 포함한 Q&A 관리 목록을 제공한다.
    public NlpQaListResponse list(AuthResponse.UserInfo user, NlpPageQuery query) {
        QuestionLogService.requireAdmin(user);
        query.validate();
        return repository.findAll(query);
    }

    // 전체 지식 판·Q&A·공개 사업을 하나의 DB 스냅샷에서 조회한다.
    public NlpQaDetailResponse detail(AuthResponse.UserInfo user, String qaId) {
        QuestionLogService.requireAdmin(user);
        long id = parseId(qaId, "qaId");
        return repository.findDetail(id, knowledge.find().revision())
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    }
}
