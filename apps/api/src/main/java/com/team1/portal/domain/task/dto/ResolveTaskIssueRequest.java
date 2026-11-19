package com.team1.portal.domain.task.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public record ResolveTaskIssueRequest(
        @Size(max = 1000)
        @Schema(description = "앞뒤 공백 제거 후 최대 1000자. 생략·공백이면 메모 없음")
        String resolutionNote // 원본 업무를 수정하지 않고 남길 해결 메모, 선택
) {
    // 재전송 비교와 저장에 같은 메모 정규화를 사용한다.
    public ResolveTaskIssueRequest {
        resolutionNote = resolutionNote == null || resolutionNote.isBlank() ? null : resolutionNote.strip();
    }

    // 해결자·시각 등 서버 관리 필드의 입력을 거부한다.
    @JsonAnySetter
    public void rejectUnknown(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 불일치 해결 필드입니다.");
    }
}
