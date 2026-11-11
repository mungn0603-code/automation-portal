package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.nlp.client.NlpAskClient;
import com.team1.portal.domain.nlp.dto.NlpAskRequest;
import com.team1.portal.domain.nlp.dto.NlpAskResponse;
import com.team1.portal.domain.nlp.dto.QuestionRequest;
import com.team1.portal.domain.nlp.dto.QuestionResponse;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeRepository;
import com.team1.portal.domain.nlp.repository.QuestionLogRepository;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import com.team1.portal.global.exception.ErrorResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class QuestionService {
    private final BusinessRepository businesses;
    private final NlpKnowledgeRepository knowledge;
    private final NlpAskClient client;
    private final QuestionLogService logs;

    // DB 조회 뒤 외부 호출은 별도 수행해 NLP 응답을 기다리는 동안 업무 트랜잭션을 유지하지 않는다.
    public QuestionResponse ask(AuthResponse.UserInfo user, QuestionRequest request) {
        requireUser(user);
        validateRequest(request);
        long businessId = parseBusinessId(request.businessId());
        var business = businesses.findById(businessId)
                .filter(value -> value.isActive())
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        var sources = knowledge.findAllowedSources(business.getId());
        UUID conversationId = request.conversationId() == null ? UUID.randomUUID() : request.conversationId();
        String internalId = "u" + user.id() + ":b" + businessId + ":" + conversationId;
        var result = client.ask(new NlpAskRequest(
                request.query(), sources.docIds(), sources.qaKeys(), internalId,
                request.noneSelected(), request.candidateSelected()
        ));
        var answer = evidence(result.answer(), sources);
        var candidates = result.candidates().stream().map(value -> evidence(value, sources)).toList();
        var guide = result.guide() == null ? null : new QuestionResponse.Guide(
                result.guide().kind(), result.guide().text()
        );
        var response = new QuestionResponse(
                conversationId, result.status(), answer, candidates, guide, result.contextUsed()
        );
        var requestType = QuestionLogRepository.RequestType.QUESTION;
        if (request.candidateSelected()) {
            requestType = QuestionLogRepository.RequestType.CANDIDATE_SELECTED;
        } else if (request.noneSelected()) {
            requestType = QuestionLogRepository.RequestType.NONE_SELECTED;
        }
        logs.record(Long.parseLong(user.id()), businessId, conversationId, requestType, result, response);
        return response;
    }

    // 공통 조회 기능이므로 열람 전용을 포함한 활성 역할 보유 사용자에게 허용한다.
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
        if (user.roles().isEmpty()) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // NLP와 같은 글자 수 기준을 적용하고 선택 알림에는 기존 대화 ID를 요구한다.
    private void validateRequest(QuestionRequest request) {
        if (request.query() == null || request.query().isBlank()
                || request.query().codePointCount(0, request.query().length()) > 500) {
            throw invalid("query", "질문은 공백이 아닌 1자 이상 500자 이하여야 합니다.");
        }
        if (request.noneSelected() && request.candidateSelected()) {
            throw invalid("candidateSelected", "후보 선택과 해당 없음을 동시에 알릴 수 없습니다.");
        }
        if ((request.noneSelected() || request.candidateSelected()) && request.conversationId() == null) {
            throw invalid("conversationId", "선택 알림에는 기존 채팅창 ID가 필요합니다.");
        }
    }

    // 문자열 ID의 형식·범위를 검증하고 내부 숫자 변환 오류는 숨긴다.
    private long parseBusinessId(String value) {
        try {
            if (value == null || !value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw invalid("businessId", "올바른 사업 ID를 입력해 주세요.");
        }
    }

    // NLP가 권한 밖 근거를 잘못 반환해도 화면 응답으로 넘기지 않는다.
    private QuestionResponse.Evidence evidence(
            NlpAskResponse.Evidence value, // NLP에서 받은 즉답 또는 후보
            NlpKnowledgeRepository.AllowedSources sources // 이번 요청의 서버 계산 허용 목록
    ) {
        if (value == null) {
            return null;
        }
        if (value.type() == null || !Set.of("QA", "DOC", "SCREEN").contains(value.type())
                || ("QA".equals(value.type()) && (value.qaKey() == null || !sources.qaKeys().contains(value.qaKey())))
                || ("DOC".equals(value.type()) && (value.docId() == null || !sources.docIds().contains(value.docId())))
                || (value.docId() != null && !sources.docIds().contains(value.docId()))) {
            throw new BusinessException(ErrorCode.NLP_BAD_RESPONSE);
        }
        if ("SCREEN".equals(value.type()) && !isInternalPath(value.path())) {
            throw new BusinessException(ErrorCode.NLP_BAD_RESPONSE);
        }
        return new QuestionResponse.Evidence(
                value.type(), value.label(), value.text(), value.docTitle(), value.page(),
                value.quote(), value.docId(), value.path(), value.qaKey()
        );
    }

    // 외부 주소·프로토콜 상대 주소·역슬래시·제어문자가 있는 화면 경로는 거부한다.
    private boolean isInternalPath(String path) {
        return path != null && path.startsWith("/") && !path.startsWith("//")
                && !path.contains("://") && !path.contains("\\")
                && path.chars().noneMatch(Character::isISOControl);
    }

    // 입력값 대신 필드명과 고정 안내만 담은 공통 입력 오류를 만든다.
    private BusinessException invalid(String field, String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR,
                List.of(new ErrorResponse.FieldError(field, message)));
    }
}
