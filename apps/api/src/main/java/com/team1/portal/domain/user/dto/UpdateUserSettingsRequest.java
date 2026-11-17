package com.team1.portal.domain.user.dto;

import com.team1.portal.domain.user.entity.UserStatus;
import com.team1.portal.domain.user.dto.ApproveUserRequest.Role;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.util.List;

public record UpdateUserSettingsRequest(
        @NotNull
        @PositiveOrZero
        @Schema(description = "사용자 조회에서 받은 현재 버전")
        Long version, // 마지막으로 조회한 사용자 버전

        @NotNull
        @Schema(allowableValues = {"ACTIVE", "INACTIVE"})
        UserStatus status, // 변경할 활성 상태

        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "변경 후 소속 조직. 조직 범위 역할이 있으면 필수")
        String orgUnitId, // 변경 후 소속, 조직 범위 역할이 있으면 필수

        @NotNull
        @Size(max = 1)
        @Schema(description = "변경 후 담당·열람 영역 최대 1개. 담당자·담당자 열람 역할은 1개 필수")
        List<@NotBlank @Pattern(regexp = "[1-9][0-9]*") String> areaIds, // 변경 후 전체 담당·열람 영역

        @NotEmpty
        @Size(max = 20)
        @Schema(description = "변경 후 전체 역할. 가입 승인과 같은 역할 조합")
        List<@NotNull @Valid Role> roles // 승인과 같은 구조의 변경 후 전체 역할
) {
}
