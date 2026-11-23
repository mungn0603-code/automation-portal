package com.team1.portal.domain.nlp.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.audit.entity.AuditLog;
import com.team1.portal.domain.audit.repository.AuditLogRepository;
import com.team1.portal.domain.user.repository.UserRepository;
import com.team1.portal.domain.nlp.dto.QuestionHandlingResponse;
import com.team1.portal.domain.nlp.dto.NlpAskResponse;
import com.team1.portal.domain.nlp.dto.QuestionLogQuery;
import com.team1.portal.domain.nlp.dto.QuestionLogResponse;
import com.team1.portal.domain.nlp.dto.QuestionStatsQuery;
import com.team1.portal.domain.nlp.dto.QuestionStatsResponse;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.nlp.dto.QuestionResponse;
import com.team1.portal.domain.nlp.repository.QuestionLogRepository;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static com.team1.portal.domain.nlp.service.NlpManagementValidator.parseId;

@Service
@RequiredArgsConstructor
public class QuestionLogService {
    private final QuestionLogRepository repository;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final AuditLogRepository audits;
    private final UserRepository users;

    // 실제 관리자만 질문 기록을 조회하며 비활성 사업·사용자 기록도 보존 상태대로 읽는다.
    @Transactional(readOnly = true)
    public QuestionLogResponse list(AuthResponse.UserInfo user, QuestionLogQuery query) {
        requireAdmin(user);
        query.validateFilters();
        return repository.findAll(query);
    }

    // 최근 days일(1일=24시간)의 질문 통계를 한 스냅샷에서 집계한다. 세 쿼리의 건수가 서로 어긋나지 않게 REPEATABLE_READ를 쓴다.
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public QuestionStatsResponse stats(AuthResponse.UserInfo user, QuestionStatsQuery query) {
        requireAdmin(user);
        var to = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var businessId = query.businessId() == null ? null : Long.parseLong(query.businessId());
        return repository.stats(businessId, to.minus(query.days(), ChronoUnit.DAYS), to);
    }

    // 답 없음 한 건을 최초 한 번만 처리하고 변경·감사 이력을 같은 트랜잭션에 기록한다.
    @Transactional
    public QuestionHandlingResponse handle(AuthResponse.UserInfo user, String id) {
        requireAdmin(user);
        long questionId = parseId(id, "questionId");
        var target = repository.findForUpdate(questionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        if (!"no_answer".equals(target.status())) {
            throw new BusinessException(ErrorCode.CONFLICT);
        }
        if (target.handledAt() != null) {
            return target.toResponse();
        }
        long actorId = Long.parseLong(user.id());
        var now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        repository.markHandled(questionId, actorId, now);
        var response = new QuestionHandlingResponse(id, user.id(), now);
        audits.save(new AuditLog(
                users.getReferenceById(actorId), "HANDLE_QUESTION", "QUESTION_LOG", questionId,
                null, mapper.writeValueAsString(response), now
        ));
        return response;
    }

    // 기록 삭제와 내용 없는 감사 이력을 같은 트랜잭션으로 저장한다.
    @Transactional
    public void delete(AuthResponse.UserInfo user, String id) {
        requireAdmin(user);
        long questionId = parseId(id, "questionId");
        repository.findForUpdate(questionId)
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND));
        repository.delete(questionId);
        audits.save(new AuditLog(
                users.getReferenceById(Long.parseLong(user.id())), "DELETE_QUESTION", "QUESTION_LOG", questionId,
                null, null, clock.instant()
        ));
    }

    // 기록 조회·처리·삭제에 동일한 실제 관리자 권한을 적용한다.
    public static void requireAdmin(AuthResponse.UserInfo user) {
        if (user == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        if (user.status() == UserStatus.PENDING) {
            throw new BusinessException(ErrorCode.APPROVAL_REQUIRED);
        }
        if (user.status() != UserStatus.ACTIVE) {
            throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
        }
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // 외부 호출·권한 검증이 끝난 결과만 짧은 트랜잭션으로 보관하고 원문 입력은 받지 않는다.
    @Transactional
    public void record(
            long userId, // 인증된 사용자
            long businessId, // 선택한 활성 사업
            UUID conversationId, // 현재 채팅창 ID
            QuestionLogRepository.RequestType requestType, // 질문 또는 선택 알림
            NlpAskResponse result, // NLP가 반환한 마스킹 질문·평가 정보
            QuestionResponse response // 권한 검증 후 화면에 반환할 결과
    ) {
        if (result.maskedQuery() == null || result.maskedQuery().isBlank()
                || (result.confidence() != null && (!Double.isFinite(result.confidence())
                || result.confidence() < -1 || result.confidence() > 1))) {
            throw new BusinessException(ErrorCode.NLP_BAD_RESPONSE);
        }
        repository.save(new QuestionLogRepository.Entry(
                userId, businessId, conversationId, requestType,
                result.maskedQuery(), result.status(), result.intent(), result.confidence(), result.contextUsed(),
                mapper.writeValueAsString(response), mapper.writeValueAsString(result.intents()), clock.instant()
        ));
    }
}
