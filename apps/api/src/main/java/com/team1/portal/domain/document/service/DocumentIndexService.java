package com.team1.portal.domain.document.service;

import com.team1.portal.domain.document.client.DocumentIndexClient;
import com.team1.portal.domain.document.repository.DocumentIndexRepository;
import com.team1.portal.domain.document.storage.DocumentFileStorage;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

@Service
public class DocumentIndexService {
    private final DocumentIndexRepository repository;
    private final DocumentFileStorage storage;
    private final DocumentIndexClient client;
    private final Clock clock;
    private final Duration lease;

    // 외부 호출 시간과 여유 시간을 포함해 작업 임대 시간을 정한다.
    public DocumentIndexService(
            DocumentIndexRepository repository,
            DocumentFileStorage storage,
            DocumentIndexClient client,
            Clock clock,
            @Value("${portal.nlp.connect-timeout}") Duration connectTimeout,
            @Value("${portal.nlp.document-read-timeout:60s}") Duration readTimeout
    ) {
        this.repository = repository;
        this.storage = storage;
        this.client = client;
        this.clock = clock;
        this.lease = connectTimeout.plus(readTimeout).plusSeconds(30);
    }

    // 색인·삭제 요청은 원본 트랜잭션 밖에서 수행하고 재시도 가능한 결과만 다시 예약한다.
    public void process() {
        var claim = repository.claim(clock.instant(), lease);
        if (claim == null) {
            return;
        }
        String status = "READY";
        String error = null;
        int attempts = 0;
        Instant next = null;
        Integer pageCount = null;
        try {
            if (claim.deleted()) {
                client.delete(claim.id());
                var keys = new java.util.LinkedHashSet<>(repository.fileKeys(claim.id()));
                if (claim.storageKey() != null) {
                    keys.add(claim.storageKey());
                }
                for (String key : keys) {
                    storage.delete(key);
                }
                // 시간 초과된 이전 POST가 늦게 끝나도 삭제된 색인은 다시 정리한다.
                next = clock.instant().plusSeconds(60);
            } else {
                pageCount = client.index(
                        claim.id(), claim.title(), claim.filename(), storage.resource(claim.storageKey())
                );
            }
        } catch (DocumentIndexClient.Failure exception) {
            error = exception.kind().name();
            status = exception.kind() == DocumentIndexClient.Kind.NO_TEXT ? "UNSUPPORTED" : "FAILED";
            if (exception.kind() == DocumentIndexClient.Kind.RETRYABLE) {
                next = clock.instant().plusSeconds(backoff(claim.attempts()));
            }
        } catch (BusinessException exception) {
            error = exception.getErrorCode() == ErrorCode.NOT_FOUND ? "FILE_NOT_FOUND" : "FILE_ERROR";
            status = "FAILED";
            if (exception.getErrorCode() != ErrorCode.NOT_FOUND) {
                next = clock.instant().plusSeconds(60);
            }
        } catch (RuntimeException exception) {
            error = "INTERNAL_ERROR";
            status = "FAILED";
            next = clock.instant().plusSeconds(60);
        }
        if (error != null) {
            attempts = claim.attempts() == Integer.MAX_VALUE ? Integer.MAX_VALUE : claim.attempts() + 1;
        }
        repository.finish(claim, status, error, attempts, next, clock.instant(), pageCount);
    }

    // 일시 장애는 짧게 재시도하고 이후 분 단위 복구로 전환한다.
    private long backoff(int previous) {
        return switch (previous) {
            case 0 -> 1;
            case 1 -> 5;
            case 2 -> 30;
            default -> 60;
        };
    }
}
