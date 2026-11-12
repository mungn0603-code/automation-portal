package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.NlpKnowledgeRevisionResponse;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class NlpKnowledgeService {
    private final NlpKnowledgeStateRepository repository;

    // 실제 관리자에게 Spring 원본 지식의 현재 판을 제공한다.
    @Transactional(readOnly = true)
    public NlpKnowledgeRevisionResponse revision(AuthResponse.UserInfo user) {
        QuestionLogService.requireAdmin(user);
        return repository.find();
    }
}
