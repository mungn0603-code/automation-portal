package com.team1.portal.domain.task.dto;

import com.team1.portal.domain.user.entity.UserRoleType;

import java.time.Instant;
import java.util.List;

public record TaskActionResponse(
        List<ActionInfo> items, // 취소된 원본을 포함한 처리 이력
        int page, // 0부터 시작하는 현재 페이지
        int size, // 요청한 페이지 크기
        long totalElements, // 전체 이력 수
        int totalPages // 전체 페이지 수
) {
    public record ActionInfo(
            String id, // 처리 이력 ID
            String action, // COMPLETE / REVIEW / CANCEL_COMPLETION / CANCEL_REVIEW
            ActorInfo actor, // 실제 처리자와 처리 당시 역할
            String targetActionLogId, // 취소 대상 이력 ID, 직접 처리는 null
            String causedByActionLogId, // 원인 완료 취소 ID, 직접 취소·기존 미저장 기록은 null
            String memo, // 처리 메모, 없으면 null
            Instant createdAt // 실제 처리 시각
    ) {
    }

    public record ActorInfo(
            String id, // 실제 처리자 사용자 ID
            String name, // 처리자의 현재 이름
            UserRoleType role // 처리 당시 기록된 역할
    ) {
    }
}
