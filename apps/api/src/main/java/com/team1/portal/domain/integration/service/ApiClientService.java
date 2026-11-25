package com.team1.portal.domain.integration.service;

import com.team1.portal.domain.auth.dto.AuthResponse.UserInfo;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.integration.dto.ApiClientListResponse;
import com.team1.portal.domain.integration.dto.IssueApiClientRequest;
import com.team1.portal.domain.integration.dto.IssuedApiClientResponse;
import com.team1.portal.domain.integration.repository.ApiClientRepository;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.function.LongConsumer;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
public class ApiClientService {
    private static final Pattern BEARER = Pattern.compile("(?i:Bearer) ([A-Za-z0-9_-]{43})");

    private final ApiClientRepository clients;
    private final BusinessRepository businesses;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();

    // 실제 관리자가 새로고침 후에도 발급·폐기 정보를 확인할 수 있게 한다.
    @Transactional(readOnly = true)
    public ApiClientListResponse list(UserInfo user) {
        requireAdmin(user);
        return new ApiClientListResponse(clients.list());
    }

    // 관리자 요청에 한해 새 토큰을 발급하고 원문은 응답에만 담는다.
    @Transactional
    public IssuedApiClientResponse issue(UserInfo user, IssueApiClientRequest request) {
        requireAdmin(user);
        List<Long> businessIds = request.businesses().stream().map(this::positiveId).sorted().toList();
        if (businessIds.stream().distinct().count() != businessIds.size()) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR);
        }
        for (Long id : businessIds) {
            businesses.findLockedById(id)
                    .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_ERROR));
        }

        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        OffsetDateTime issuedAt = now();
        long id = clients.insert(
                request.name(), request.scope(), hashToken(token), Long.parseLong(user.id()), issuedAt, businessIds
        );
        return new IssuedApiClientResponse(
                Long.toString(id), request.name(), request.scope(),
                businessIds.stream().map(String::valueOf).toList(), issuedAt.toInstant(), token
        );
    }

    // 관리자 요청으로 토큰을 폐기하고 이미 폐기된 경우 최초 기록을 보존한다.
    @Transactional
    public void revoke(UserInfo user, String clientId) {
        requireAdmin(user);
        if (!clients.revoke(positiveId(clientId), Long.parseLong(user.id()), now())) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
    }

    // 현재 유효한 외부 요약 권한의 토큰만 통과시킨다.
    public void authenticate(String authorization, LongConsumer onIdentified) {
        var matcher = BEARER.matcher(authorization == null ? "" : authorization);
        if (!matcher.matches()) {
            throw new BusinessException(ErrorCode.INVALID_SERVICE_TOKEN);
        }
        var client = clients.findByHash(hashToken(matcher.group(1)))
                .orElseThrow(() -> new BusinessException(ErrorCode.INVALID_SERVICE_TOKEN));
        onIdentified.accept(client.id());
        if (client.revoked()) {
            throw new BusinessException(ErrorCode.INVALID_SERVICE_TOKEN);
        }
        if (!"COURSE_SUMMARY_READ".equals(client.scope())) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // 토큰 원문을 저장하거나 반환하지 않고 비교할 해시를 만든다.
    static String hashToken(String token) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256을 사용할 수 없습니다.", exception);
        }
    }

    // 계정 상태를 검사한 뒤 실제 관리자에게만 토큰 관리 요청을 허용한다.
    private void requireAdmin(UserInfo user) {
        if (user == null) {
            throw new BusinessException(ErrorCode.UNAUTHENTICATED);
        }
        if (user.status() == UserStatus.PENDING) {
            throw new BusinessException(ErrorCode.APPROVAL_REQUIRED);
        }
        if (user.status() == UserStatus.INACTIVE) {
            throw new BusinessException(ErrorCode.ACCOUNT_INACTIVE);
        }
        if (user.roles().stream().noneMatch(role -> role.role() == UserRoleType.ADMIN)) {
            throw new BusinessException(ErrorCode.ACCESS_DENIED);
        }
    }

    // ID 형식과 양의 Long 범위를 확인한다.
    private long positiveId(String value) {
        try {
            if (!value.matches("[1-9][0-9]*")) {
                throw new NumberFormatException();
            }
            return Long.parseLong(value);
        } catch (NumberFormatException exception) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR);
        }
    }

    // 저장과 발급 응답에서 같은 시각을 사용하도록 DB 정밀도에 맞춘다.
    private OffsetDateTime now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
    }
}
