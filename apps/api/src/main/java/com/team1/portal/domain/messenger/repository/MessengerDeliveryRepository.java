package com.team1.portal.domain.messenger.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
@Transactional(propagation = Propagation.REQUIRES_NEW)
public class MessengerDeliveryRepository {
    private static final int MAX_ATTEMPTS = 3;

    private final NamedParameterJdbcTemplate jdbc;

    // 수신자별 최초 실행권 또는 재시도 가능 시각이 지난 실행권을 한 요청에만 부여한다.
    public Optional<Claim> claim(
            LocalDate date, // 한국 시간 기준 수신 대상의 발송일
            long recipientId, // 역할 또는 채널이 바뀌어도 같은 수신자 ID
            Instant now // 재시도 가능 여부를 판단할 시각
    ) {
        return jdbc.query("""
                INSERT INTO messenger_deliveries AS delivery
                    (delivery_date, recipient_id, status, attempt_count, updated_at)
                VALUES (:date, :recipientId, 'IN_FLIGHT', 1, :now)
                ON CONFLICT (delivery_date, recipient_id) DO UPDATE
                SET status = 'IN_FLIGHT', attempt_count = delivery.attempt_count + 1,
                    updated_at = :now, next_attempt_at = NULL
                WHERE delivery.status = 'RETRY' AND delivery.next_attempt_at <= :now
                  AND delivery.attempt_count < :maxAttempts
                RETURNING attempt_count
                """, parameters(date, recipientId, now).addValue("maxAttempts", MAX_ATTEMPTS),
                (row, index) -> new Claim(date, recipientId, row.getInt("attempt_count")))
                .stream().findFirst();
    }

    // 현재 실행권의 결과만 반영하며 발송 여부가 불확실한 경우 자동으로 다시 발송하지 않는다.
    public boolean finish(
            Claim claim, // 발송 전에 받은 실행권
            Outcome outcome, // 비밀값이나 원문을 포함하지 않는 결과
            Instant now, // 결과 기록 시각
            Instant retryAt // RETRY인 경우의 다음 시도 시각
    ) {
        if (outcome == Outcome.RETRY && (retryAt == null || retryAt.isBefore(now))) {
            throw new IllegalArgumentException("재시도 시각을 결과 기록 시각 이후로 지정해야 합니다.");
        }
        Outcome saved = outcome == Outcome.RETRY && claim.attempt() >= MAX_ATTEMPTS
                ? Outcome.REJECTED : outcome;
        var parameters = parameters(claim.date(), claim.recipientId(), now)
                .addValue("attempt", claim.attempt())
                .addValue("status", saved.name())
                .addValue("retryAt", saved == Outcome.RETRY ? Timestamp.from(retryAt) : null, Types.TIMESTAMP);
        return jdbc.update("""
                UPDATE messenger_deliveries
                SET status = :status, updated_at = :now, next_attempt_at = :retryAt
                WHERE delivery_date = :date AND recipient_id = :recipientId
                  AND status = 'IN_FLIGHT' AND attempt_count = :attempt
                """, parameters) == 1;
    }

    // 모든 변경에서 동일한 날짜·수신자 키와 기준 시각을 바인딩한다.
    private MapSqlParameterSource parameters(LocalDate date, long recipientId, Instant now) {
        return new MapSqlParameterSource("date", date)
                .addValue("recipientId", recipientId)
                .addValue("now", Timestamp.from(now));
    }

    public record Claim(
            LocalDate date, // 발송일
            long recipientId, // 수신자 ID
            int attempt // 같은 발송일에서 재시도할 때 증가하는 실행권 번호
    ) {
    }

    public enum Outcome {
        SENT,
        RETRY,
        REJECTED,
        UNCONFIRMED
    }
}
