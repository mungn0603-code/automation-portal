-- 발송일과 수신자별 실행권 및 결과만 저장한다. 웹훅 URL과 메시지 내용은 저장하지 않는다.
CREATE TABLE messenger_deliveries (
    delivery_date date NOT NULL,
    recipient_id bigint NOT NULL REFERENCES users(id),
    status varchar(20) NOT NULL,
    attempt_count int NOT NULL,
    updated_at timestamptz NOT NULL,
    next_attempt_at timestamptz,
    PRIMARY KEY (delivery_date, recipient_id),
    CONSTRAINT chk_messenger_attempt_count CHECK (attempt_count BETWEEN 1 AND 3),
    CONSTRAINT chk_messenger_delivery_status CHECK (
        status IN ('IN_FLIGHT', 'SENT', 'RETRY', 'REJECTED', 'UNCONFIRMED')
    ),
    CONSTRAINT chk_messenger_retry_schedule CHECK (
        (status = 'RETRY' AND next_attempt_at IS NOT NULL AND attempt_count < 3)
        OR (status <> 'RETRY' AND next_attempt_at IS NULL)
    )
);
