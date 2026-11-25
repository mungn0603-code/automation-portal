package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.nlp.dto.NlpKnowledgeRequest;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeRepository;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeStateRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.io.Serial;

@Service
@RequiredArgsConstructor
public class NlpKnowledgeSnapshotService {
    private final NlpKnowledgeStateRepository state;
    private final NlpKnowledgeRepository repository;

    // 판과 전체 목록을 같은 확정 스냅샷으로 읽고 외부 전송 전에 읽기 트랜잭션을 종료한다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW)
    public NlpKnowledgeRequest snapshot() {
        var request = repository.findSnapshot(state.find().revision());
        boolean hasQaIntent = request.intents().stream().anyMatch(intent -> "QA".equals(intent.targetType()));
        if (request.intents().isEmpty() || request.examples().isEmpty()
                || (!request.qa().isEmpty() && !hasQaIntent)
                || request.intents().stream().anyMatch(intent -> intent.business() == null)
                || request.qa().stream().anyMatch(qa -> qa.business() == null)) {
            throw new InvalidKnowledgeException();
        }
        return request;
    }

    public static class InvalidKnowledgeException extends RuntimeException {
        @Serial
        private static final long serialVersionUID = 1L;

        // 잘못된 원본을 부분 지식으로 바꾸거나 원문을 예외에 담지 않고 전송을 중단한다.
        public InvalidKnowledgeException() {
            super("NLP에 전송할 의도·예시·Q&A 연결과 공개 범위를 확인해 주세요.");
        }
    }
}
