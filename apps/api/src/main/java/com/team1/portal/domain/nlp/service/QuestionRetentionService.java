package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.nlp.dto.QuestionRetentionRequest;
import com.team1.portal.domain.nlp.dto.QuestionRetentionResponse;
import com.team1.portal.domain.nlp.repository.QuestionRetentionRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class QuestionRetentionService {
    private static final Instant MIN_POSTGRES_TIMESTAMP = Instant.parse("-4712-01-01T00:00:00Z");

    private final QuestionRetentionRepository repository;
    private final AuditLogRepository audits;
    private final UserRepository users;
    private final ObjectMapper mapper;
    private final Clock clock;

    // 질문 기록 관리자와 같은 권한으로 보관 설정을 조회한다.
    @Transactional(readOnly = true)
    public QuestionRetentionResponse get(AuthResponse.UserInfo user) {
        QuestionLogService.requireAdmin(user);
        return repository.find(false);
    }

    // 설정과 전후 값의 감사 기록을 함께 저장하고 무변경 요청은 최초 정보를 유지한다.
    @Transactional
    public QuestionRetentionResponse update(AuthResponse.UserInfo user, QuestionRetentionRequest request) {
        QuestionLogService.requireAdmin(user);
        var before = repository.find(true);
        if (request.version() != before.version()) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        if (Objects.equals(before.retentionDays(), request.retentionDays())) {
            return before;
        }
        long actorId = Long.parseLong(user.id());
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var after = repository.update(request.retentionDays(), actorId, now);
        audits.save(new AuditLog(
                users.getReferenceById(actorId), "UPDATE_QUESTION_RETENTION", "QUESTION_RETENTION", 1L,
                mapper.writeValueAsString(before), mapper.writeValueAsString(after), now
        ));
        return after;
    }

    // 매 배치마다 현재 설정을 잠가 확인하고 미처리 답 없음을 제외한 만료 기록을 정리한다.
    @Transactional
    public int purgeBatch(int batchSize) {
        validateBatchSize(batchSize);
        var settings = repository.find(true);
        if (settings.retentionDays() == null) {
            return 0;
        }
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var cutoff = now.minus(settings.retentionDays().longValue(), ChronoUnit.DAYS);
        // PostgreSQL의 최소 시각보다 오래 보관하는 설정이면 삭제 가능한 기록이 없다.
        if (cutoff.isBefore(MIN_POSTGRES_TIMESTAMP)) {
            return 0;
        }
        return repository.deleteExpired(cutoff, batchSize, settings.retentionDays(), now);
    }

    // 서버 설정과 직접 배치 호출에 같은 양수 건수 검증을 적용한다.
    public static void validateBatchSize(int batchSize) {
        if (batchSize <= 0) {
            throw new IllegalArgumentException("질문 기록 정리 건수는 1 이상이어야 합니다.");
        }
    }
}
