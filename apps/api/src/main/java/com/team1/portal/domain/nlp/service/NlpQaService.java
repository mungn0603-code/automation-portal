package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.NlpPageQuery;
import com.team1.portal.domain.nlp.dto.NlpQaCreateRequest;
import com.team1.portal.domain.nlp.dto.NlpQaCreateResponse;
import com.team1.portal.domain.nlp.dto.NlpQaDetailResponse;
import com.team1.portal.domain.nlp.dto.NlpQaListResponse;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import com.team1.portal.domain.nlp.repository.NlpQaRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;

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

    // 판을 잠가 연결 입력을 확인하고 Q&A·판 증가·감사를 한 트랜잭션으로 등록한다.
    @Transactional
    public NlpQaCreateResponse create(AuthResponse.UserInfo user, NlpQaCreateRequest request) {
        QuestionLogService.requireAdmin(user);
        if (knowledge.lockRevision() != request.revision()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var ids = request.businessIds().stream().map(value -> parseId(value, "businessIds")).sorted().toList();
        if (ids.stream().distinct().count() != ids.size()
                || ("ALL".equals(request.businessScope()) && !ids.isEmpty())
                || ("SELECTED".equals(request.businessScope()) && ids.isEmpty())
                || !repository.businessesExist(ids)) {
            invalid("businessIds", "공개 범위에 맞는 중복 없는 활성 사업을 지정해 주세요.");
        }
        Long source = request.sourceDocumentId() == null
                ? null
                : parseId(request.sourceDocumentId(), "sourceDocumentId");
        if (request.sourcePage() != null && (source == null || request.sourcePage() < 1)) {
            invalid("sourcePage", "출처 문서를 지정하고 1 이상의 쪽수를 입력해 주세요.");
        }
        if (source != null && !repository.sourceExists(source)) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        if (repository.keyExists(request.qaKey())) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        long id = repository.create(request, ids, source, now);
        long revision = knowledge.advance(now);
        audits.save(new AuditLog(
                users.getReferenceById(Long.parseLong(user.id())), "CREATE_NLP_QA", "NLP_QA", id,
                null, mapper.writeValueAsString(request), now
        ));
        return new NlpQaCreateResponse(Long.toString(id), revision);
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

    // 관리 입력에 사용하는 문자열 ID의 형식·정수 범위를 확인한다.
    private long parseId(String value, String field) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            invalid(field, "올바른 ID를 입력해 주세요.");
            return 0;
        }
    }

    // 입력 관계 오류를 필드 단위로 알린다.
    private void invalid(String field, String message) {
        throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message)));
    }
}
