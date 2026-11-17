package com.team1.portal.domain.document.service;

import com.team1.portal.domain.document.client.DocumentIndexClient;
import com.team1.portal.domain.document.repository.DocumentIndexRepository;
import com.team1.portal.domain.document.storage.DocumentFileStorage;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.core.io.ByteArrayResource;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.mockito.Mockito.*;

class DocumentIndexServiceTest {
    private final DocumentIndexRepository repository = mock(DocumentIndexRepository.class);
    private final DocumentFileStorage storage = mock(DocumentFileStorage.class);
    private final DocumentIndexClient client = mock(DocumentIndexClient.class);
    private final DocumentIndexService service = new DocumentIndexService(repository, storage, client,
            Clock.fixed(Instant.EPOCH, ZoneOffset.UTC), Duration.ofSeconds(3), Duration.ofSeconds(60));
    private final ByteArrayResource resource = new ByteArrayResource("%PDF-".getBytes());
    private final DocumentIndexRepository.Claim claim = claim(false, 0);

    // 파일 원본과 실행권을 고정하고 외부 I/O만 대체한다.
    @BeforeEach
    void setUp() {
        when(repository.claim(Instant.EPOCH, Duration.ofSeconds(93))).thenReturn(claim);
        when(storage.resource("key")).thenReturn(resource);
    }

    // 실제 ID·제목·원본을 보낸 뒤 정상 확인된 판만 READY로 완료한다.
    @Test
    void completesIndex() {
        when(client.index(7, "title", "manual.pdf", resource)).thenReturn(3);
        service.process();
        verify(client).index(7, "title", "manual.pdf", resource);
        verify(repository).finish(claim, "READY", null, 0, null, Instant.EPOCH, 3);
    }

    // 다른 실행권이 있으면 파일·외부 서버에 접근하지 않는다.
    @Test
    void skipsBusyJob() {
        when(repository.claim(any(), any())).thenReturn(null);
        service.process();
        verifyNoInteractions(storage, client);
    }

    // PDF 입력·텍스트 없음·인증 오류는 자동 재전송하지 않고 일시 장애만 재예약한다.
    @ParameterizedTest
    @CsvSource({"NO_TEXT,UNSUPPORTED,0", "INVALID_FILE,FAILED,0", "UNAUTHORIZED,FAILED,0", "RETRYABLE,FAILED,1"})
    void recordsFailurePolicy(String kind, String status, int delay) {
        doThrow(new DocumentIndexClient.Failure(DocumentIndexClient.Kind.valueOf(kind)))
                .when(client).index(anyLong(), any(), any(), any());
        service.process();
        verify(repository).finish(claim, status, kind, 1,
                delay == 0 ? null : Instant.EPOCH.plusSeconds(delay), Instant.EPOCH, null);
    }

    // 외부 색인부터 삭제한 뒤 원본을 정리하고 늦은 이전 전송의 재생성도 주기적으로 정리한다.
    @Test
    void deletesIndexBeforeFileAndRetainsTombstoneCheck() {
        var deleted = claim(true, 0);
        when(repository.claim(any(), any())).thenReturn(deleted);
        when(repository.fileKeys(7)).thenReturn(java.util.List.of("old-key", "key"));
        service.process();
        var order = inOrder(client, storage, repository);
        order.verify(client).delete(7);
        order.verify(storage).delete("old-key");
        order.verify(storage).delete("key");
        verify(storage, times(1)).delete("key");
        order.verify(repository).finish(deleted, "READY", null, 0, Instant.EPOCH.plusSeconds(60), Instant.EPOCH, null);
    }

    // 파일이 없으면 경로나 내부 예외 대신 복구 조치가 필요한 코드만 남긴다.
    @Test
    void reportsMissingFileWithoutSendingInvalidIndex() {
        when(storage.resource("key")).thenThrow(new BusinessException(ErrorCode.NOT_FOUND));
        service.process();
        verifyNoInteractions(client);
        verify(repository).finish(claim, "FAILED", "FILE_NOT_FOUND", 1, null, Instant.EPOCH, null);
    }

    // 내용·재시도 세대가 고정된 실행권을 만든다.
    private DocumentIndexRepository.Claim claim(boolean deleted, int attempts) {
        return new DocumentIndexRepository.Claim(7, "title", "key", "manual.pdf", 1, 1, attempts, deleted,
                UUID.randomUUID());
    }
}
