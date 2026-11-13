package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.NlpKnowledgeRevisionResponse;
import com.team1.portal.domain.nlp.dto.NlpKnowledgeSyncResponse;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

@Service
@RequiredArgsConstructor
public class NlpKnowledgeService {
    private final NlpKnowledgeStateRepository repository;
    private final Clock clock;

    // 실제 관리자에게 Spring 원본 지식의 현재 판을 제공한다.
    @Transactional(readOnly = true)
    public NlpKnowledgeRevisionResponse revision(AuthResponse.UserInfo user) {
        QuestionLogService.requireAdmin(user);
        return repository.find();
    }

    // 관리자에게 원본 저장과 구분되는 마지막 NLP 반영 상태를 제공한다.
    @Transactional(readOnly = true)
    public NlpKnowledgeSyncResponse syncStatus(AuthResponse.UserInfo user) {
        QuestionLogService.requireAdmin(user);
        return repository.findSyncStatus();
    }

    // 활성 관리자가 재전송을 예약하고 높은 NLP 판 충돌은 현재 원본의 새 판으로 복구한다.
    @Transactional
    public void retry(AuthResponse.UserInfo user) {
        QuestionLogService.requireAdmin(user);
        repository.retry(clock.instant());
    }
}
