package com.team1.portal.domain.course.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.util.List;

public record CourseAssignees(
        @NotBlank
        @Pattern(regexp = "[1-9][0-9]*")
        @Schema(description = "배정할 업무 영역 ID", example = "1")
        String areaId, // 담당자를 지정할 업무 영역

        @NotNull
        @Schema(description = "공동 담당자 ID 목록. 빈 배열은 미배정", example = "[\"3\", \"4\"]")
        List<@NotBlank @Pattern(regexp = "[1-9][0-9]*") String> userIds // 같은 영역을 함께 담당할 사용자, [] 허용
) {
    // 전달된 배정 목록이 외부에서 변경되지 않도록 복사. null·중복 검증은 별도 수행
    public CourseAssignees {
        userIds = userIds == null ? null : java.util.Collections.unmodifiableList(
                new java.util.ArrayList<>(userIds)
        );
    }
}
