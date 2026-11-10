package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.nlp.dto.NlpAskResponse;
import com.team1.portal.domain.nlp.dto.QuestionResponse;
import com.team1.portal.domain.nlp.repository.QuestionLogRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class QuestionLogService {
    private final QuestionLogRepository repository;
    private final ObjectMapper mapper;
    private final Clock clock;

    // 외부 호출·권한 검증이 끝난 결과만 짧은 트랜잭션으로 보관하고 원문 입력은 받지 않는다.
    @Transactional
    public void record(
            long userId, // 인증된 사용자
            long businessId, // 선택한 활성 사업
            UUID conversationId, // 현재 채팅창 ID
            QuestionLogRepository.RequestType requestType, // 질문 또는 선택 알림
            NlpAskResponse result, // NLP가 반환한 마스킹 질문·평가 정보
            QuestionResponse response // 권한 검증 후 화면에 반환할 결과
    ) {
        if (result.maskedQuery() == null || result.maskedQuery().isBlank()
                || (result.confidence() != null && (!Double.isFinite(result.confidence())
                || result.confidence() < -1 || result.confidence() > 1))) {
            throw new BusinessException(ErrorCode.NLP_BAD_RESPONSE);
        }
        repository.save(new QuestionLogRepository.Entry(
                userId, businessId, conversationId, requestType,
                result.maskedQuery(), result.status(), result.intent(), result.confidence(), result.contextUsed(),
                mapper.writeValueAsString(response), mapper.writeValueAsString(result.intents()), clock.instant()
        ));
    }
}
