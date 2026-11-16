package com.team1.portal.domain.user.dto;

import com.team1.portal.domain.user.dto.ApproveUserRequest.Role;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.util.List;

public record GrantUserRolesRequest(
        @NotNull
        @PositiveOrZero
        @Schema(description = "사용자 조회에서 받은 현재 버전")
        Long version, // 마지막으로 조회한 사용자 버전

        @NotEmpty
        @Size(max = 20)
        @Schema(description = "추가할 역할. 조직 범위 역할은 대상의 현재 소속에 부여")
        List<@NotNull @Valid Role> roles // 기존 역할은 보존하며 요청한 역할만 추가
) {
}
