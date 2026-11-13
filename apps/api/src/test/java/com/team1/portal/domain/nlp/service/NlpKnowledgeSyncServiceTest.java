package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.nlp.client.NlpKnowledgeClient;
import com.team1.portal.domain.nlp.dto.NlpKnowledgeRequest;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeSyncRepository;
import com.team1.portal.domain.nlp.repository.NlpKnowledgeSyncRepository.Claim;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class NlpKnowledgeSyncServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-13T00:00:00Z");
    private static final Duration LEASE = Duration.ofSeconds(96);
    private final NlpKnowledgeSyncRepository repository = mock(NlpKnowledgeSyncRepository.class);
    private final NlpKnowledgeSnapshotService snapshots = mock(NlpKnowledgeSnapshotService.class);
    private final NlpKnowledgeClient client = mock(NlpKnowledgeClient.class);
    private final NlpKnowledgeSyncService service = new NlpKnowledgeSyncService(
            repository, snapshots, client, Clock.fixed(NOW, ZoneOffset.UTC),
            Duration.ofSeconds(3), Duration.ofSeconds(30)
    );
    private final Claim claim = claim(12, 0, null);

    // 실행권과 현재 원본 판을 고정해 경계·복구 흐름만 검증한다.
    @BeforeEach
    void setUp() {
        when(repository.claim(NOW, LEASE)).thenReturn(claim);
        when(snapshots.snapshot()).thenReturn(request(12));
    }

    // 다른 작업이 임대한 상태이면 원본 조회·외부 요청을 시작하지 않는다.
    @Test
    void skipsBusyWorker() {
        when(repository.claim(NOW, LEASE)).thenReturn(null);
        service.synchronize();
        verifyNoInteractions(snapshots, client);
        verify(repository, never()).finish(any(), anyLong(), any(), anyBoolean(), any(), anyInt(), any(), any(), any());
    }

    // 시드 시작·낮은 판은 전체 전송하고 같은 판은 교체 없이 정상 확인만 기록한다.
    @ParameterizedTest
    @ValueSource(strings = {"null", "11", "12"})
    void reconcilesSeedOlderAndEqualRevision(String remote) {
        Long revision = "null".equals(remote) ? null : Long.valueOf(remote);
        when(client.health()).thenReturn(new NlpKnowledgeClient.Health("ok", revision, "abc"));
        service.synchronize();
        if (revision == null || revision < 12) {
            var order = inOrder(snapshots, client);
            order.verify(snapshots).snapshot();
            order.verify(client).health();
            order.verify(client).replace(request(12));
        } else {
            verify(client, never()).replace(any());
        }
        verify(repository).finish(claim, 12, 12L, true, "SYNCED", 0, null, NOW, Duration.ofMinutes(1));
    }

    // NLP 판이 더 높으면 자동 덮어쓰기 없이 사람의 확인이 필요한 상태로 남긴다.
    @Test
    void blocksHigherRemoteRevision() {
        when(client.health()).thenReturn(new NlpKnowledgeClient.Health("ok", 13L, "abc"));
        service.synchronize();
        verify(client, never()).replace(any());
        verify(repository).finish(claim, 12, 13L, true, "FAILED", 1, "STALE_REVISION", NOW, Duration.ofMinutes(1));
    }

    // 일시 장애는 빠른 재시도 세 번 이후에도 분 단위 복구를 계속한다.
    @ParameterizedTest
    @CsvSource({"0,1", "1,5", "2,30", "3,60", "10,60"})
    void retriesTransportFailureWithBackoff(int previous, int seconds) {
        var retry = claim(12, previous, "RETRYABLE");
        when(repository.claim(NOW, LEASE)).thenReturn(retry);
        when(client.health()).thenThrow(new NlpKnowledgeClient.Failure(NlpKnowledgeClient.FailureKind.RETRYABLE));
        service.synchronize();
        verify(repository).finish(retry, 12, null, false, "RETRYING", previous + 1, "RETRYABLE", NOW,
                Duration.ofSeconds(seconds));
    }

    // 영구 오류는 원문을 저장하지 않고 자동 교체를 중단한다.
    @ParameterizedTest
    @ValueSource(strings = {"INVALID_KNOWLEDGE", "STALE_REVISION"})
    void recordsNonRetryableReplacementFailure(String kind) {
        when(client.health()).thenReturn(new NlpKnowledgeClient.Health("ok", 11L, "abc"));
        when(client.replace(any())).thenThrow(new NlpKnowledgeClient.Failure(
                NlpKnowledgeClient.FailureKind.valueOf(kind)
        ));
        service.synchronize();
        verify(repository).finish(claim, 12, 11L, true, "FAILED", 1, kind, NOW, Duration.ofMinutes(1));
    }

    // health의 404·인증·파싱 오류가 해소되면 같은 판을 수동 예약 없이 실제 호출기로 다시 전송한다.
    @ParameterizedTest
    @CsvSource({"404,BAD_RESPONSE", "401,UNAUTHORIZED", "403,UNAUTHORIZED", "200,BAD_RESPONSE"})
    void recoversTemporaryHealthFailureWithoutManualRetry(int status, String kind) {
        var builder = RestClient.builder().baseUrl("http://nlp.test");
        var server = MockRestServiceServer.bindTo(builder).build();
        var actualClient = new NlpKnowledgeClient(builder.build());
        var worker = new NlpKnowledgeSyncService(repository, snapshots, actualClient,
                Clock.fixed(NOW, ZoneOffset.UTC), Duration.ofSeconds(3), Duration.ofSeconds(30));
        server.expect(requestTo("http://nlp.test/health"))
                .andRespond(withStatus(HttpStatusCode.valueOf(status))
                        .contentType(MediaType.APPLICATION_JSON).body("invalid-json"));
        worker.synchronize();
        verify(repository).finish(claim, 12, null, false, "RETRYING", 1, kind, NOW, Duration.ofSeconds(1));
        server.verify();
        server.reset();

        var retry = claim(12, 1, kind);
        when(repository.claim(NOW, LEASE)).thenReturn(retry);
        server.expect(requestTo("http://nlp.test/health")).andRespond(withSuccess(
                "{\"status\":\"ok\",\"kb_revision\":11,\"config_fingerprint\":\"abc\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://nlp.test/v1/kb")).andRespond(withSuccess(
                "{\"revision\":12,\"intents\":0,\"qa\":0,\"config_fingerprint\":\"abc\"}", MediaType.APPLICATION_JSON));
        worker.synchronize();
        verify(repository).finish(retry, 12, 12L, true, "SYNCED", 0, null, NOW, Duration.ofMinutes(1));
        server.verify();
    }

    // 교체 응답·인증 오류도 같은 원본을 재시도할 수 있도록 분류한다.
    @ParameterizedTest
    @ValueSource(strings = {"UNAUTHORIZED", "BAD_RESPONSE"})
    void retriesTemporaryReplacementFailure(String kind) {
        when(client.health()).thenReturn(new NlpKnowledgeClient.Health("ok", 11L, "abc"));
        when(client.replace(any())).thenThrow(new NlpKnowledgeClient.Failure(
                NlpKnowledgeClient.FailureKind.valueOf(kind)
        ));
        service.synchronize();
        verify(repository).finish(claim, 12, 11L, true, "RETRYING", 1, kind, NOW, Duration.ofSeconds(1));
    }

    // 이전 영구 오류는 health 장애로 재전송 가능 오류로 바뀌지 않으며 확인만 반복한다.
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void keepsBlockedKnowledgeBlocked(boolean offline) {
        var failed = claim(12, 1, "INVALID_KNOWLEDGE");
        when(repository.claim(NOW, LEASE)).thenReturn(failed);
        if (offline) {
            when(client.health()).thenThrow(new NlpKnowledgeClient.Failure(NlpKnowledgeClient.FailureKind.RETRYABLE));
        } else {
            when(client.health()).thenReturn(new NlpKnowledgeClient.Health("ok", 11L, "abc"));
        }
        service.synchronize();
        verify(client, never()).replace(any());
        verify(repository).finish(failed, 12, offline ? null : 11L, !offline,
                "FAILED", 1, "INVALID_KNOWLEDGE", NOW, Duration.ofMinutes(1));
    }

    // 원본이 새 판으로 바뀌면 이전 판 오류·재시도 횟수로 최신 전송을 막지 않는다.
    @Test
    void sendsNewerSnapshotAfterClaim() {
        var failed = claim(12, 5, "INVALID_KNOWLEDGE");
        when(repository.claim(NOW, LEASE)).thenReturn(failed);
        when(snapshots.snapshot()).thenReturn(request(13));
        when(client.health()).thenReturn(new NlpKnowledgeClient.Health("ok", 11L, "abc"));
        service.synchronize();
        verify(client).replace(request(13));
        verify(repository).finish(failed, 13, 13L, true, "SYNCED", 0, null, NOW, Duration.ofMinutes(1));
    }

    // 조립 불가능한 지식은 HTTP 호출 전에 중단하고 수정할 수 있는 실패 상태를 남긴다.
    @Test
    void rejectsInvalidSnapshotBeforeHttpCall() {
        when(snapshots.snapshot()).thenThrow(new NlpKnowledgeSnapshotService.InvalidKnowledgeException());
        service.synchronize();
        verifyNoInteractions(client);
        verify(repository).finish(claim, 12, null, false, "FAILED", 1, "INVALID_KNOWLEDGE", NOW, Duration.ofMinutes(1));
    }

    // 내부 조립 장애의 민감한 예외 메시지는 보존하지 않고 복구를 예약한다.
    @Test
    void retriesUnexpectedSnapshotFailureWithoutStoringExceptionText() {
        when(snapshots.snapshot()).thenThrow(new IllegalStateException("sensitive-source-text"));
        service.synchronize();
        verifyNoInteractions(client);
        verify(repository).finish(claim, 12, null, false, "RETRYING", 1, "INTERNAL_ERROR", NOW, Duration.ofSeconds(1));
    }

    // 실행권·판·오류 상태가 다른 이전 실행을 만든다.
    private Claim claim(long revision, int attempts, String error) {
        return new Claim(UUID.randomUUID(), revision, attempts, error);
    }

    // 송신 호출 자체는 가짜 처리하고 판 전달을 검증할 원본을 만든다.
    private NlpKnowledgeRequest request(long revision) {
        return new NlpKnowledgeRequest(revision, List.of(), List.of(), List.of());
    }
}
