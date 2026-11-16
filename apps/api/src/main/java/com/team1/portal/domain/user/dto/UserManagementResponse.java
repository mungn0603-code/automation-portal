package com.team1.portal.domain.user.dto;

import com.team1.portal.domain.auth.dto.AuthResponse;
import com.team1.portal.domain.user.entity.UserStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;

public record UserManagementResponse(
        Item user // 관리자가 조회한 사용자 상세
) {
    @Schema(name = "ManagedUserInfo")
    public record Item(
            String id, // 사용자 ID

            String email, // 로그인 이메일

            String name, // 현재 이름

            UserStatus status, // PENDING·ACTIVE·INACTIVE

            long version, // 승인·설정 변경에 사용할 현재 사용자 버전

            AuthResponse.OrgUnitInfo orgUnit, // 현재 소속 조직, 미지정이면 null

            List<AuthResponse.AreaInfo> areas, // 비활성 영역을 포함한 현재 지정 영역

            List<AuthResponse.RoleInfo> roles, // 현재 부여된 전체 역할과 조직·영역 범위

            Instant createdAt, // 계정 최초 생성 시각

            Instant updatedAt // 계정 기본 정보의 마지막 변경 시각, 역할 변경 시각과 별개
    ) {
        // 현재 지정 영역·역할 목록을 불변 복사한다.
        public Item {
            areas = List.copyOf(areas);
            roles = List.copyOf(roles);
        }
    }

    public record UserPage(
            List<Item> items, // 현재 페이지의 사용자

            int page, // 0부터 시작하는 페이지

            int size, // 페이지 크기

            long totalElements, // 전체 조건에 맞는 사용자 수

            int totalPages // 전체 페이지 수
    ) {
        // 조회 목록을 불변 복사한다.
        public UserPage {
            items = List.copyOf(items);
        }
    }
    public record ApprovalContext(
            String userId, // 승인 대상 사용자

            String email, // 가입 이메일

            String name, // 현재 이름

            long version, // 승인 요청에 보낼 현재 버전

            String orgUnitId // 승인할 조직, 관리자 미지정이면 null
    ) {
    }


}
