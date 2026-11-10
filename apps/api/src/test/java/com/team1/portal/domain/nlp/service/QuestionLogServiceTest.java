package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.nlp.dto.NlpAskResponse;
import com.team1.portal.domain.nlp.dto.QuestionResponse;
import com.team1.portal.domain.nlp.repository.QuestionLogRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class QuestionLogServiceTest {
    private final QuestionLogRepository repository = mock(QuestionLogRepository.class);
    private final JsonMapper mapper = JsonMapper.builder().build();
    private final Instant now = Instant.parse("2026-11-11T00:00:00Z");
    private final QuestionLogService service = new QuestionLogService(
            repository, mapper, Clock.fixed(now, ZoneOffset.UTC)
    );
    private final UUID conversationId = UUID.fromString("66e8a852-59e5-4681-b681-36c43d267ee8");

    // 모든 결과 상태에서 현재 마스킹 질문·실제 응답·당시 의도 순위를 함께 보관한다.
    @ParameterizedTest
    @ValueSource(strings = {"answered", "clarify", "no_answer", "pii_warning"})
    void recordsMaskedCurrentQuestionAndResponse(String status) {
        var response = response(status);
        boolean privacyWarning = "pii_warning".equals(status);
        var intents = privacyWarning ? List.<NlpAskResponse.IntentRank>of()
                : List.of(new NlpAskResponse.IntentRank("intent-1", "의도", 0.7));
        String intent = "answered".equals(status) ? "intent-1" : null;
        Double confidence = privacyWarning ? null : 0.7;
        var result = new NlpAskResponse(
                status, null, List.of(), intent, confidence, intents,
                null, "현재 [개인정보] 질문", "clarify".equals(status)
        );

        service.record(1L, 2L, conversationId, QuestionLogRepository.RequestType.QUESTION, result, response);
        var entry = ArgumentCaptor.forClass(QuestionLogRepository.Entry.class);
        verify(repository).save(entry.capture());
        var saved = entry.getValue();

        assertEquals("현재 [개인정보] 질문", saved.maskedQuery());
        assertEquals(status, saved.status());
        assertEquals(1L, saved.userId());
        assertEquals(2L, saved.businessId());
        assertEquals(conversationId, saved.conversationId());
        assertEquals(QuestionLogRepository.RequestType.QUESTION, saved.requestType());
        assertEquals(intent, saved.intentKey());
        assertEquals(confidence, saved.confidence());
        assertEquals(now, saved.createdAt());
        assertEquals(mapper.readTree(mapper.writeValueAsString(response)), mapper.readTree(saved.responseSnapshot()));
        assertEquals(mapper.readTree(mapper.writeValueAsString(intents)), mapper.readTree(saved.intentsSnapshot()));
        assertFalse(mapper.readTree(saved.responseSnapshot()).has("query"));
        assertFalse(mapper.readTree(saved.responseSnapshot()).has("masked_query"));
    }

    // 선택 알림은 일반 질문과 구분하고 빈 답변을 임의로 만들어 저장하지 않는다.
    @Test
    void recordsCandidateNotificationWithoutInventingSelectedEvidence() {
        var result = new NlpAskResponse("answered", null, List.of(), null, null, List.of(),
                new NlpAskResponse.Guide("more", "더 물어보세요"), "가린 질문", false);
        var response = new QuestionResponse(conversationId, "answered", null, List.of(),
                new QuestionResponse.Guide("more", "더 물어보세요"), false);

        service.record(1L, 2L, conversationId, QuestionLogRepository.RequestType.CANDIDATE_SELECTED, result, response);
        var entry = ArgumentCaptor.forClass(QuestionLogRepository.Entry.class);
        verify(repository).save(entry.capture());

        assertEquals(QuestionLogRepository.RequestType.CANDIDATE_SELECTED, entry.getValue().requestType());
        assertNull(entry.getValue().confidence());
        assertNull(entry.getValue().intentKey());
        assertTrue(mapper.readTree(entry.getValue().responseSnapshot()).get("answer").isNull());
    }

    // 저장용 마스킹 질문이 없으면 다른 값으로 대체하지 않고 저장 전에 거부한다.
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\n"})
    void rejectsMissingMaskedQuery(String maskedQuery) {
        var result = new NlpAskResponse("no_answer", null, List.of(), null, null, List.of(), null, maskedQuery, false);

        var exception = assertThrows(BusinessException.class, () -> service.record(
                1L, 2L, conversationId, QuestionLogRepository.RequestType.QUESTION, result, response("no_answer")
        ));

        assertEquals(ErrorCode.NLP_BAD_RESPONSE, exception.getErrorCode());
        verifyNoInteractions(repository);
    }

    // 비정상 점수는 DB 오류로 바뀌기 전에 외부 응답 오류로 처리한다.
    @ParameterizedTest
    @ValueSource(doubles = {Double.NaN, Double.POSITIVE_INFINITY, -1.1, 1.1})
    void rejectsInvalidConfidence(double confidence) {
        var result = new NlpAskResponse(
                "no_answer", null, List.of(), null, confidence, List.of(), null, "가린 질문", false
        );

        var exception = assertThrows(BusinessException.class, () -> service.record(
                1L, 2L, conversationId, QuestionLogRepository.RequestType.QUESTION, result, response("no_answer")
        ));

        assertEquals(ErrorCode.NLP_BAD_RESPONSE, exception.getErrorCode());
        verifyNoInteractions(repository);
    }

    // 저장 대상은 화면에 반환한 구조이며 질문 원문을 받을 필드가 없다.
    private QuestionResponse response(String status) {
        var evidence = new QuestionResponse.Evidence(
                "SCREEN", "화면", null, null, null, null, null, "/my-tasks", null
        );
        return new QuestionResponse(
                conversationId, status, "answered".equals(status) ? evidence : null,
                "clarify".equals(status) ? List.of(evidence) : List.of(), null, "clarify".equals(status)
        );
    }
}
