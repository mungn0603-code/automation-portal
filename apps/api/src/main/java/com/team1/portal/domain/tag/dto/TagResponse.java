package com.team1.portal.domain.tag.dto;

import com.team1.portal.domain.template.dto.TemplateResponse;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record TagResponse(
        TagInfo tag // 등록한 태그
) {
    public record TagInfo(
            String id, // 태그 ID

            String businessId, // 태그 소속 사업 ID

            String name, // 공백 정리된 표시 이름

            @Schema(description = "새 템플릿 연결 허용 여부. 비활성화해도 기존 연결은 유지")
            boolean isActive, // 새 템플릿 연결 허용 여부

            @Schema(description = "수정 요청에 전달할 현재 버전")
            long version // 수정 요청에 전달할 현재 버전
    ) {
    }

    public record Updated(
            TagInfo tag, // 변경 후 태그와 버전

            TemplateResponse.Recalculation recalculation // 이름 변경의 실제 업무 반영 건수
    ) {
    }

    public record Page(
            List<TagInfo> items, // 이름·ID 오름차순의 현재 페이지

            int page, // 0부터 시작하는 페이지

            int size, // 페이지당 항목 수

            long totalElements, // 사업의 전체 태그 수

            long totalPages // 전체 페이지 수
    ) {
    }
}
