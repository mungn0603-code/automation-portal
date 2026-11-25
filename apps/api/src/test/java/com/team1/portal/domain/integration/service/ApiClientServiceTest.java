package com.team1.portal.domain.integration.service;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.business.repository.BusinessRepository;
import com.team1.portal.domain.integration.dto.IssueApiClientRequest;
import com.team1.portal.domain.integration.repository.ApiClientRepository;
import com.team1.portal.domain.user.entity.UserRoleType;
import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.global.exception.BusinessException;
import com.team1.portal.global.exception.ErrorCode;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ApiClientServiceTest {
    private static final Instant ISSUED_AT = Instant.parse("2026-11-20T00:00:00Z");
    private static final String SCOPE = "COURSE_SUMMARY_READ";

    private final ApiClientRepository clients = mock(ApiClientRepository.class);
    private final BusinessRepository businesses = mock(BusinessRepository.class);
    private final ApiClientService service = new ApiClientService(
            clients, businesses, Clock.fixed(ISSUED_AT, ZoneOffset.UTC)
    );

    // 32바이트 토큰 원문은 응답에 담고 저장소에는 해당 토큰의 해시만 전달하는지 확인한다.
    @Test
    void issuesTokenAndStoresOnlyItsHash() throws Exception {
        when(businesses.findLockedById(10L)).thenReturn(Optional.of(mock(Business.class)));
        when(clients.insert(eq("연동"), eq(SCOPE), anyString(), eq(1L), any(), eq(List.of(10L))))
                .thenReturn(21L);

        var response = service.issue(user(UserRoleType.ADMIN), new IssueApiClientRequest(" 연동 ", SCOPE, List.of("10")));

        assertThat(Base64.getUrlDecoder().decode(response.token())).hasSize(32);
        assertThat(response.id()).isEqualTo("21");
        assertThat(response.issuedAt()).isEqualTo(ISSUED_AT);
        assertThat(response.toString()).doesNotContain(response.token());

        String expectedHash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(response.token().getBytes(StandardCharsets.UTF_8))
        );
        verify(clients).insert("연동", SCOPE, expectedHash, 1L, ISSUED_AT.atOffset(ZoneOffset.UTC), List.of(10L));
    }

    // 리더는 서비스 토큰 목록을 조회하거나 발급·폐기할 수 없다.
    @Test
    void rejectsTokenManagementFromNonAdmin() {
        var leader = user(UserRoleType.LEADER);

        assertThatThrownBy(() -> service.list(leader))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.ACCESS_DENIED));
        assertThatThrownBy(() -> service.issue(leader, new IssueApiClientRequest("연동", SCOPE, List.of("10"))))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.ACCESS_DENIED));
        assertThatThrownBy(() -> service.revoke(leader, "21"))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.ACCESS_DENIED));
        verifyNoInteractions(clients, businesses);
    }

    // 발급 해시가 일치한 활성 토큰만 인증하고 폐기 후에는 같은 토큰도 거부한다.
    @Test
    void rejectsRevokedTokenAfterSuccessfulAuthentication() {
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[32]);
        when(clients.findByHash(ApiClientService.hashToken(token)))
                .thenReturn(Optional.of(new ApiClientRepository.Credential(21, SCOPE, false)))
                .thenReturn(Optional.of(new ApiClientRepository.Credential(21, SCOPE, true)));

        var identified = new ArrayList<Long>();
        service.authenticate("Bearer " + token, identified::add);
        assertThatThrownBy(() -> service.authenticate("Bearer " + token, identified::add))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INVALID_SERVICE_TOKEN));
        assertThat(identified).containsExactly(21L, 21L);
    }

    // 활성 상태이며 지정 역할 하나를 가진 요청자를 만든다.
    private AuthResponse.UserInfo user(UserRoleType type) {
        return new AuthResponse.UserInfo(
                "1", "user@example.test", "요청자", UserStatus.ACTIVE, null, List.of(),
                List.of(new AuthResponse.RoleInfo(type, null, null, null, null))
        );
    }
}
