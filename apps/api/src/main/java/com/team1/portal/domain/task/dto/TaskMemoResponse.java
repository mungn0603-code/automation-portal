package com.team1.portal.domain.task.dto;

import com.team1.portal.domain.user.entity.UserRoleType;

import java.time.Instant;
import java.util.List;

public record TaskMemoResponse(
        MemoInfo memo // 추가하거나 재전송으로 찾은 메모
) {
    public record MemoInfo(
            String id, // 메모 ID
            String taskId, // 상시 업무 ID
            String content, // 저장된 정규화 내용
            ActorInfo actor, // 실제 작성자와 작성 당시 역할
            Instant createdAt // 서버 Clock의 작성 시각
    ) {
    }

    public record ActorInfo(
            String id, // 작성자 ID
            String name, // 작성자의 현재 이름
            UserRoleType role // 작성 당시 처리 역할
    ) {
    }

    public record MemoPage(
            List<MemoInfo> items, // 작성 시각·ID 내림차순의 메모
            int page, // 0부터 시작하는 페이지
            int size, // 페이지당 항목 수
            long totalElements, // 현재 업무의 전체 메모 수
            int totalPages // 전체 페이지 수
    ) {
        // 조회 목록을 불변 복사
        public MemoPage {
            items = List.copyOf(items);
        }
    }
}
