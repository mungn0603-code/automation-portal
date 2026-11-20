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
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

import static com.team1.portal.domain.nlp.service.NlpManagementValidator.invalid;
import static com.team1.portal.domain.nlp.service.NlpManagementValidator.parseId;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class NlpIntentService {
    private final NlpIntentRepository repository;
    private final NlpKnowledgeStateRepository knowledge;
    private final AuditLogRepository audits;
    private final UserRepository users;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final NlpManagementValidator validator;

    // 판 충돌과 연결 입력을 확인하고 원본·판·감사를 원자적으로 등록한다.
    @Transactional
    public NlpIntentCreateResponse create(
            AuthResponse.UserInfo user,
            NlpIntentCreateRequest request
    ) {
        QuestionLogService.requireAdmin(user);
        return create(user, request, false);
    }

    // 원본 키로 의도를 찾고 예시 질문 순서까지 파일과 맞춘다.
    @Transactional
    public void importIntent(AuthResponse.UserInfo user, NlpIntentCreateRequest request) {
        QuestionLogService.requireAdmin(user);
        var existing = repository.findIdByKey(request.intentKey());
        if (existing.isEmpty()) {
            create(user, request, true);
            return;
        }
        String id = existing.get();
        var examples = importedExamples(repository.findAllExamples(Long.parseLong(id)), request.examples());
        update(user, id, new NlpIntentUpdateRequest(
                request.revision(), request.intentKey(), request.name(), request.businessScope(),
                request.businessIds(), request.targetType(), request.qaId(), request.documentId(),
                request.path(), request.active(), examples
        ), true);
    }

    // 기존 ID 순으로 유지할 수 있는 앞부분은 보존하고 뒤에 이어 붙일 예시는 새 ID를 받는다.
    private List<NlpIntentUpdateRequest.Example> importedExamples(
            List<NlpIntentExamplesResponse.Example> before, List<String> imported
    ) {
        var ids = new HashMap<String, Long>();
        before.forEach(example -> ids.put(example.example(), Long.parseLong(example.id())));
        var result = new ArrayList<NlpIntentUpdateRequest.Example>(imported.size());
        long previous = 0;
        boolean append = false;
        for (String example : imported) {
            Long id = ids.get(example);
            if (append || id == null || id <= previous) {
                append = true;
                result.add(new NlpIntentUpdateRequest.Example(null, example));
            } else {
                previous = id;
                result.add(new NlpIntentUpdateRequest.Example(id.toString(), example));
            }
        }
        return result;
    }

    // 새 의도의 원본, 예시 질문과 지식 판을 저장한다.
    private NlpIntentCreateResponse create(
            AuthResponse.UserInfo user, NlpIntentCreateRequest request, boolean importing
    ) {
        if (knowledge.lockRevision() != request.revision()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var ids = importing ? validator.validateImportedBusinesses(request.businessScope(), request.businessIds())
                : validator.validateBusinesses(request.businessScope(), request.businessIds(), List.of());
        if (request.examples().stream().distinct().count() != request.examples().size()) {
            throw invalid("examples");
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
        return update(user, intentId, request, false);
    }

    // 기존 의도와 예시를 비교해 실제 변경만 반영한다.
    private NlpIntentUpdateResponse update(
            AuthResponse.UserInfo user, String intentId, NlpIntentUpdateRequest request, boolean importing
    ) {
        long id = parseId(intentId, "intentId");
        long currentRevision = knowledge.lockRevision();
        if (currentRevision != request.revision()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        var before = repository.findState(id)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var beforeExamples = repository.findAllExamples(id);
        var requestedExamples = validateExamples(id, beforeExamples, request.examples());
        var ids = importing ? validator.validateImportedBusinesses(request.businessScope(), request.businessIds())
                : validator.validateBusinesses(request.businessScope(), request.businessIds(), before.businessIds());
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
                throw invalid("examples");
            }
        }
        long uniqueTexts = requested.stream().map(NlpIntentUpdateRequest.Example::example).distinct().count();
        if (ids.stream().distinct().count() != ids.size() || uniqueTexts != requested.size()) {
            throw invalid("examples");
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
            throw invalid("targetType");
        }
        if ("QA".equals(type) || "DOC".equals(type)) {
            long id = parseId("QA".equals(type) ? qaId : documentId, "QA".equals(type) ? "qaId" : "documentId");
            if (checkExists && !repository.targetExists(type, id)) {
                throw new BusinessException(ErrorCode.NOT_FOUND);
            }
        }
    }

    // 실제 관리자에게 비활성을 포함한 전체 의도 관리 목록을 제공한다.
    public NlpIntentListResponse list(AuthResponse.UserInfo user, NlpPageQuery query) {
        QuestionLogService.requireAdmin(user);
        query.validate();
        return repository.findAll(query);
    }

    // 판·의도·전체 예시를 하나의 DB 스냅샷에서 읽어 편집 초기값을 제공한다.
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
