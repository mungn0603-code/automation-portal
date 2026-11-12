package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentCreateRequest;
import com.team1.portal.domain.nlp.dto.NlpIntentCreateResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentDetailResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentExamplesResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentListResponse;
import com.team1.portal.domain.nlp.dto.NlpIntentUpdateRequest;
import com.team1.portal.domain.nlp.dto.NlpIntentUpdateResponse;
import com.team1.portal.domain.nlp.dto.NlpPageQuery;
import com.team1.portal.domain.nlp.repository.NlpIntentRepository.IntentState;
import com.team1.portal.domain.nlp.repository.NlpIntentRepository;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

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
        var ids = validateBusinesses(request.businessScope(), request.businessIds());
        if (request.examples().stream().distinct().count() != request.examples().size()) {
            invalid("examples");
        }
        validateTarget(request.targetType(), request.qaId(), request.documentId(), request.path());
        if (repository.keyExists(request.intentKey())) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        long id;
        try {
            id = repository.create(request, ids, now);
        } catch (DuplicateKeyException exception) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        long revision = knowledge.advance(now);
        audits.save(new AuditLog(
                users.getReferenceById(Long.parseLong(user.id())), "CREATE_NLP_INTENT", "NLP_INTENT", id,
                null, mapper.writeValueAsString(request), now
        ));
        return new NlpIntentCreateResponse(Long.toString(id), revision);
    }

    // 의도·전체 예시와 판·감사를 함께 저장하고 무변경 요청은 현재 판을 유지한다.
    @Transactional
    public NlpIntentUpdateResponse update(
            AuthResponse.UserInfo user,
            String intentId,
            NlpIntentUpdateRequest request
    ) {
        QuestionLogService.requireAdmin(user);
        long id = parseId(intentId, "intentId");
        long currentRevision = knowledge.lockRevision();
        if (currentRevision != request.revision()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var before = repository.findState(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var beforeExamples = repository.findAllExamples(id);
        var requestedExamples = validateExamples(id, beforeExamples, request.examples());
        var ids = validateBusinesses(request.businessScope(), request.businessIds(), before.businessIds());
        boolean targetChanged = !Objects.equals(before.targetType(), request.targetType())
                || !Objects.equals(before.qaId(), request.qaId())
                || !Objects.equals(before.documentId(), request.documentId())
                || !Objects.equals(before.path(), request.path());
        validateTarget(request.targetType(), request.qaId(), request.documentId(), request.path(), targetChanged);
        var after = new IntentState(
                request.intentKey(), request.name(), request.businessScope(), ids, request.targetType(),
                request.qaId(), request.documentId(), request.path(), request.active()
        );
        boolean examplesChanged = !beforeExamples.equals(requestedExamples);
        if (before.equals(after) && !examplesChanged) {
            return new NlpIntentUpdateResponse(Long.toString(id), currentRevision, beforeExamples);
        }
        if (repository.keyExistsExcept(request.intentKey(), id)) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        try {
            repository.update(id, after, now);
        } catch (DuplicateKeyException exception) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var afterExamples = examplesChanged
                ? repository.replaceExamples(id, beforeExamples, request.examples(), now)
                : beforeExamples;
        long revision = knowledge.advance(now);
        audits.save(new AuditLog(
                users.getReferenceById(Long.parseLong(user.id())), "UPDATE_NLP_INTENT", "NLP_INTENT", id,
                mapper.writeValueAsString(Map.of("intent", before, "examples", beforeExamples)),
                mapper.writeValueAsString(Map.of("intent", after, "examples", afterExamples)), now
        ));
        return new NlpIntentUpdateResponse(Long.toString(id), revision, afterExamples);
    }

    // 예시 소유권·ID/원문 중복과 마지막 예시 제거를 확인하고 순서 차이를 정규화한다.
    private List<NlpIntentExamplesResponse.Example> validateExamples(
            long intentId, // 수정할 의도 ID
            List<NlpIntentExamplesResponse.Example> before, // 현재 의도 전체 예시
            List<NlpIntentUpdateRequest.Example> requested // 저장할 전체 예시
    ) {
        var existingIds = before.stream().map(NlpIntentExamplesResponse.Example::id).collect(Collectors.toSet());
        var ids = requested.stream().map(NlpIntentUpdateRequest.Example::id)
                .filter(Objects::nonNull).toList();
        for (String id : ids) {
            parseId(id, "examples");
            if (!existingIds.contains(id)) {
                invalid("examples");
            }
        }
        long uniqueTexts = requested.stream().map(NlpIntentUpdateRequest.Example::example).distinct().count();
        if (ids.stream().distinct().count() != ids.size() || uniqueTexts != requested.size()) {
            invalid("examples");
        }
        if (!before.isEmpty() && requested.isEmpty() && !repository.hasExamplesOutside(intentId)) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        return requested.stream()
                .map(example -> new NlpIntentExamplesResponse.Example(example.id(), example.example()))
                .sorted(Comparator.comparing(
                        NlpIntentExamplesResponse.Example::id,
                        Comparator.nullsLast(Comparator.comparingLong(Long::parseLong))
                )).toList();
    }

    // 공개 범위에 맞는 중복 없는 활성 사업을 ID 순으로 정렬한다.
    private List<Long> validateBusinesses(String scope, List<String> businessIds) {
        return validateBusinesses(scope, businessIds, List.of());
    }

    // 기존 사업 연결은 유지하고 새로 추가한 사업만 현재 활성 상태를 검사한다.
    private List<Long> validateBusinesses(String scope, List<String> businessIds, List<Long> existingIds) {
        var ids = businessIds.stream().map(value -> parseId(value, "businessIds")).sorted().toList();
        var addedIds = ids.stream().filter(id -> !existingIds.contains(id)).toList();
        if (ids.stream().distinct().count() != ids.size()
                || ("ALL".equals(scope) && !ids.isEmpty())
                || ("SELECTED".equals(scope) && ids.isEmpty())
                || !repository.businessesExist(addedIds)) {
            invalid("businessIds");
        }
        return ids;
    }

    // 대상 종류별 배타 조건과 현재 참조 대상의 유효성을 확인한다.
    private void validateTarget(String type, String qaId, String documentId, String path) {
        validateTarget(type, qaId, documentId, path, true);
    }

    // 필드 조합과 ID 형식은 항상 검사하고 변경된 대상만 현재 존재 여부를 확인한다.
    private void validateTarget(String type, String qaId, String documentId, String path, boolean checkExists) {
        boolean validTarget = switch (type) {
            case "QA" -> qaId != null && documentId == null && path == null;
            case "DOC" -> documentId != null && qaId == null && path == null;
            case "SCREEN" -> qaId == null && documentId == null
                    && path != null && path.startsWith("/") && !path.startsWith("//")
                    && !path.contains("://") && !path.contains("\\")
                    && path.chars().noneMatch(Character::isISOControl);
            default -> false;
        };
        if (!validTarget) {
            invalid("targetType");
        }
        if ("QA".equals(type) || "DOC".equals(type)) {
            long id = parseId("QA".equals(type) ? qaId : documentId, "QA".equals(type) ? "qaId" : "documentId");
            if (checkExists && !repository.targetExists(type, id)) {
                throw new BusinessException(ErrorCode.NOT_FOUND);
            }
        }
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

    // 판·의도·전체 예시를 하나의 DB 스냅샷에서 읽어 편집 초기값을 제공한다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public NlpIntentDetailResponse detail(AuthResponse.UserInfo user, String intentId) {
        QuestionLogService.requireAdmin(user);
        long id = parseId(intentId, "intentId");
        long revision = knowledge.find().revision();
        var intent = repository.findState(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var examples = repository.findAllExamples(id);
        return new NlpIntentDetailResponse(
                Long.toString(id), revision, intent.intentKey(), intent.name(), intent.businessScope(),
                intent.businessIds().stream().map(String::valueOf).toList(), intent.targetType(),
                intent.qaId(), intent.documentId(), intent.path(), intent.active(), examples
        );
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
