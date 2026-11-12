package com.team1.portal.global.config;

import com.team1.portal.domain.nlp.scheduling.QuestionRetentionCleanup;
import com.team1.portal.domain.nlp.service.QuestionRetentionService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@Profile("!development-seed")
@ConditionalOnProperty(
        prefix = "portal.nlp.retention-cleanup",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class QuestionRetentionCleanupConfig {
    // 정기 실행을 켠 서버에서만 배치 작업을 등록하고 시드 실행에서는 제외한다.
    @Bean
    public QuestionRetentionCleanup questionRetentionCleanup(
            QuestionRetentionService service, // 별도 트랜잭션으로 실행할 정리 서비스
            @Value("${portal.nlp.retention-cleanup.batch-size:1000}") int batchSize // 한 번의 최대 삭제 수
    ) {
        return new QuestionRetentionCleanup(service, batchSize);
    }
}
