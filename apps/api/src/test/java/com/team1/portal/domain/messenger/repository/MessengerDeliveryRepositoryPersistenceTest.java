package com.team1.portal.domain.messenger.repository;

import com.team1.portal.domain.messenger.repository.MessengerDeliveryRepository.Outcome;
import com.team1.portal.domain.user.entity.User;
import com.team1.portal.domain.user.entity.UserStatus;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
class MessengerDeliveryRepositoryPersistenceTest {
    private static final LocalDate DATE = LocalDate.of(2026, 11, 20);
    private static final Instant NOW = Instant.parse("2026-11-20T00:00:00Z");

    @Autowired
    private NamedParameterJdbcTemplate jdbc;

    @Autowired
    private EntityManager em;

    private MessengerDeliveryRepository deliveries;
    private long recipientId;

    // 각 SQL 동작을 테스트 트랜잭션에 넣어 수신자와 발송 이력을 함께 롤백한다.
    @BeforeEach
    void setUp() {
        var recipient = new User(UUID.randomUUID() + "@example.com", "메신저 검증", UserStatus.ACTIVE, null);
        em.persist(recipient);
        em.flush();
        recipientId = recipient.getId();
        deliveries = new MessengerDeliveryRepository(jdbc);
    }

    // 같은 발송일에는 진행 중이거나 완료된 실행권을 다시 얻을 수 없다.
    @Test
    void blocksDuplicateClaimsOnSameDate() {
        var claim = deliveries.claim(DATE, recipientId, NOW).orElseThrow();

        assertThat(deliveries.claim(DATE, recipientId, NOW)).isEmpty();
        assertThat(deliveries.finish(claim, Outcome.SENT, NOW, null)).isTrue();
        assertThat(deliveries.claim(DATE, recipientId, NOW.plusSeconds(60))).isEmpty();
        assertThat(deliveries.claim(DATE.plusDays(1), recipientId, NOW.plusSeconds(86400))).isPresent();
    }

    // 재시도 시간과 최대 횟수를 지키며 이전 시도의 늦은 응답은 무시한다.
    @Test
    void retriesOnlyWhenDueAndRejectsStaleResults() {
        Instant retryAt = NOW.plusSeconds(60);
        var first = deliveries.claim(DATE, recipientId, NOW).orElseThrow();
        assertThat(deliveries.finish(first, Outcome.RETRY, NOW, retryAt)).isTrue();
        assertThat(deliveries.claim(DATE, recipientId, retryAt.minusSeconds(1))).isEmpty();

        var second = deliveries.claim(DATE, recipientId, retryAt).orElseThrow();
        assertThat(second.attempt()).isEqualTo(2);
        assertThat(deliveries.finish(first, Outcome.SENT, retryAt, null)).isFalse();
        var thirdAt = retryAt.plusSeconds(60);
        assertThat(deliveries.finish(second, Outcome.RETRY, retryAt, thirdAt)).isTrue();
        var third = deliveries.claim(DATE, recipientId, thirdAt).orElseThrow();
        assertThat(third.attempt()).isEqualTo(3);
        assertThat(deliveries.finish(third, Outcome.RETRY, thirdAt, thirdAt.plusSeconds(60))).isTrue();
        assertThat(deliveries.claim(DATE, recipientId, thirdAt.plusSeconds(60))).isEmpty();
    }
}
