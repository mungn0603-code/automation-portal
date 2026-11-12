package com.team1.portal.domain.nlp.scheduling;

import com.team1.portal.domain.nlp.service.QuestionRetentionService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;

@Slf4j
public class QuestionRetentionCleanup {
    private final QuestionRetentionService service;
    private final int batchSize;

    // 스케줄러는 별도 서비스의 배치 트랜잭션을 호출하며 실행 건수는 양수로 제한한다.
    public QuestionRetentionCleanup(
            QuestionRetentionService service, // 현재 설정 확인·정리·감사를 담당하는 서비스
            int batchSize // 한 트랜잭션의 최대 삭제 건수
    ) {
        if (batchSize <= 0) {
            throw new IllegalArgumentException("질문 기록 정리 건수는 1 이상이어야 합니다.");
        }
        this.service = service;
        this.batchSize = batchSize;
    }

    // 가득 찬 배치는 별도 트랜잭션으로 이어서 정리하고 주기 완료 후 설정 간격을 기다린다.
    @Scheduled(
            fixedDelayString = "${portal.nlp.retention-cleanup.delay:PT10M}",
            initialDelayString = "${portal.nlp.retention-cleanup.initial-delay:PT1M}"
    )
    public void cleanUp() {
        int deleted;
        do {
            deleted = service.purgeBatch(batchSize);
            if (deleted > 0) {
                log.info("Question retention cleanup deletedCount={}", deleted);
            }
        } while (deleted == batchSize);
    }
}
