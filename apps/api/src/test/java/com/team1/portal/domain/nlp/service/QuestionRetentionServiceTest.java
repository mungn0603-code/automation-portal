package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.nlp.dto.QuestionRetentionResponse;
import com.team1.portal.domain.nlp.repository.QuestionRetentionRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class QuestionRetentionServiceTest {
    private final QuestionRetentionRepository repository = mock(QuestionRetentionRepository.class);
    private final AuditLogRepository audits = mock(AuditLogRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final Instant now = Instant.parse("2026-11-11T00:00:00Z");
    private final QuestionRetentionService service = new QuestionRetentionService(
            repository, audits, users, JsonMapper.builder().build(), Clock.fixed(now, ZoneOffset.UTC)
    );

    // 삭제 안 함과 DB 시각 범위를 넘는 긴 보관 설정에서는 삭제를 호출하지 않는다.
    @ParameterizedTest
    @NullSource
    @ValueSource(ints = {Integer.MAX_VALUE})
    void skipsDeletionWhenNothingCanExpire(Integer days) {
        when(repository.find(true)).thenReturn(new QuestionRetentionResponse(0, days, null, now));

        assertEquals(0, service.purgeBatch(100));

        verify(repository, never()).deleteExpired(any(), anyInt(), anyInt(), any());
        verifyNoInteractions(audits, users);
    }

    // 24시간 단위의 보관 기간과 배치 한도를 전달하고 다음 실행 때 바뀐 설정을 다시 읽는다.
    @Test
    void appliesCurrentSettingsForEachBatch() {
        when(repository.find(true)).thenReturn(
                new QuestionRetentionResponse(1, 30, null, now),
                new QuestionRetentionResponse(2, null, "1", now)
        );
        var cutoff = Instant.parse("2026-10-12T00:00:00Z");
        when(repository.deleteExpired(cutoff, 100, 30, now)).thenReturn(7);

        assertEquals(7, service.purgeBatch(100));
        assertEquals(0, service.purgeBatch(100));

        verify(repository, times(2)).find(true);
        verify(repository).deleteExpired(cutoff, 100, 30, now);
    }
}
