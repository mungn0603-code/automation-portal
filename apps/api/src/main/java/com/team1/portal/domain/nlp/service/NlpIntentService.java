package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentCreateRequest;
import com.team1.portal.domain.nlp.dto.NlpIntentCreateResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentExamplesResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentListResponse;
import com.team1.portal.domain.nlp.dto.NlpPageQuery;
import com.team1.portal.domain.nlp.repository.NlpIntentRepository;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class NlpIntentService {
    private final NlpIntentRepository repository;
    private final NlpKnowledgeStateRepository knowledge;
    private final AuditLogRepository audits;
    private final UserRepository users;
    private final ObjectMapper mapper;
    private final Clock clock;

    // 판 충돌과 연결 입력을 확인하고 원본·판·감사를 원자적으로 등록한다.
    @Transactional
    public NlpIntentCreateResponse create(
            AuthResponse.UserInfo user,
            NlpIntentCreateRequest request
    ) {
        QuestionLogService.requireAdmin(user);
        if (knowledge.lockRevision() != request.revision()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var ids = request.businessIds().stream().map(value -> parseId(value, "businessIds")).toList();
        if (ids.stream().distinct().count() != ids.size()
                || ("ALL".equals(request.businessScope()) && !ids.isEmpty())
                || ("SELECTED".equals(request.businessScope()) && ids.isEmpty())
                || !repository.businessesExist(ids)) {
            invalid("businessIds");
        }
        if (request.examples().stream().distinct().count() != request.examples().size()) {
            invalid("examples");
        }
        boolean qa = "QA".equals(request.targetType());
        boolean doc = "DOC".equals(request.targetType());
        boolean validTarget = switch (request.targetType()) {
            case "QA" -> request.qaId() != null && request.documentId() == null && request.path() == null;
            case "DOC" -> request.documentId() != null && request.qaId() == null && request.path() == null;
            case "SCREEN" -> {
                String path = request.path();
                yield request.qaId() == null && request.documentId() == null
                        && path != null && path.startsWith("/") && !path.startsWith("//")
                        && !path.contains("://") && !path.contains("\\")
                        && path.chars().noneMatch(Character::isISOControl);
            }
            default -> false;
        };
        if (!validTarget) {
            invalid("targetType");
        }
        if ((qa || doc) && !repository.targetExists(request.targetType(),
                parseId(qa ? request.qaId() : request.documentId(), qa ? "qaId" : "documentId"))) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        if (repository.keyExists(request.intentKey())) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        long id = repository.create(request, ids, now);
        long revision = knowledge.advance(now);
        audits.save(new AuditLog(
                users.getReferenceById(Long.parseLong(user.id())), "CREATE_NLP_INTENT", "NLP_INTENT", id,
                null, mapper.writeValueAsString(request), now
        ));
        return new NlpIntentCreateResponse(Long.toString(id), revision);
    }

    // 문자열 ID의 정수 범위를 확인한다.
    private long parseId(String value, String field) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            invalid(field);
            return 0;
        }
    }

    // 입력 간 관계 오류를 필드 단위로 알린다.
    private void invalid(String field) {
        throw new BusinessException(ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, "입력 값과 연결 조건을 확인해 주세요.")));
    }

    // 실제 관리자에게 비활성을 포함한 전체 의도 관리 목록을 제공한다.
    public NlpIntentListResponse list(AuthResponse.UserInfo user, NlpPageQuery query) {
        QuestionLogService.requireAdmin(user);
        query.validate();
        return repository.findAll(query);
    }

    // 관리자 권한·ID·페이지를 검사한 뒤 선택한 의도의 예시를 조회한다.
    public NlpIntentExamplesResponse examples(
            AuthResponse.UserInfo user,
            String intentId,
            NlpPageQuery query
    ) {
        QuestionLogService.requireAdmin(user);
        query.validate();
        long id = parseId(intentId, "intentId");
        return repository.findExamples(id, query)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
    }
}
