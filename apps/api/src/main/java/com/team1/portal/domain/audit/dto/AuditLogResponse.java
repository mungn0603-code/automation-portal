package com.team1.portal.domain.audit.dto;

import java.time.Instant;
import java.util.List;

public record AuditLogResponse(
        List<Entry> items, // 현재 페이지의 감사 기록

        int page, // 0부터 시작하는 페이지

        int size, // 페이지 크기

        long totalElements, // 필터에 맞는 전체 건수

        long totalPages // 필터에 맞는 전체 페이지 수
) {
    public enum Source {
        AUDIT_LOG, TASK_ACTION
    }

    public record Entry(
            String id, // 원본 저장소 내부의 기록 ID

            Source source, // ID와 함께 기록을 식별하는 원본 유형

            String actorId, // 변경 수행 사용자 ID, 시스템 기록은 null

            String action, // 기록된 행위 코드

            String targetType, // 대상 종류

            String targetId, // 대상 ID

            Instant createdAt // 변경이 기록된 시각
    ) {
    }
}
