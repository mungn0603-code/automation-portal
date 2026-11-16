package com.team1.portal.domain.user.dto;

import com.team1.portal.domain.user.entity.*;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.util.List;

public record ApproveUserRequest(
        @NotNull
        @PositiveOrZero
        @Schema(description = "사용자 목록 또는 승인 정보에서 조회한 현재 버전")
        Long version, // 마지막으로 조회한 사용자 버전

        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "승인할 소속 조직. 조직 범위 역할이 있거나 리더가 승인하면 필수")
        String orgUnitId, // 승인할 현재 소속 조직, 조직 범위 역할이 있으면 필수

        @NotNull
        @Size(max = 1)
        @Schema(description = "담당·열람용 활성 영역 최대 1개. 담당자·담당자 열람 역할은 1개 필수")
        List<@NotBlank @Pattern(regexp = "[1-9][0-9]*") String> areaIds, // 담당·열람용 활성 영역, 없으면 빈 배열

        @NotEmpty
        @Size(max = 20)
        @Schema(description = "승인과 함께 저장할 전체 역할. 기존 승인 대기 설정을 교체")
        List<@NotNull @Valid Role> roles // 승인과 함께 저장할 전체 역할, 최소 한 개
) {
    @Schema(name = "ApprovalRole")
    public record Role(
            @NotNull
            UserRoleType role, // 부여할 역할

            @NotNull
            RoleScopeType scopeType, // ADMIN은 ALL, ASSIGNEE·LEADER는 ORG_UNIT

            LeaderType leaderType, // LEADER만 필수

            ViewerTargetRole viewerTargetRole, // VIEWER만 필수

            @Pattern(regexp = "[1-9][0-9]*")
            @Schema(description = "영역 리더의 지정 영역. 다른 역할은 생략")
            String areaId // 영역 리더만 필수, 사용자 공통 areaIds와 별개
    ) {
    }
}
