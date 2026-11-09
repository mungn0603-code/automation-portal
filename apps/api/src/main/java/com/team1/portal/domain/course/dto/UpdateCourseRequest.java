package com.team1.portal.domain.course.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.AccessLevel;
import lombok.Getter;

@Getter
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public class UpdateCourseRequest {
    @NotNull
    @PositiveOrZero
    @Schema(description = "현재 과정 version", example = "0")
    private Long version;

    @Size(min = 1, max = 255)
    @Schema(description = "새 이름. 공백 제거 후 1~255자, 생략은 유지, null은 거부", example = "변경한 과정명")
    private String name;

    @PositiveOrZero
    @Schema(description = "새 정원. 생략은 유지, null은 정원 제거", example = "30")
    private Integer capacity;

    @Getter(AccessLevel.NONE)
    @Schema(hidden = true)
    private boolean capacityProvided;

    // 현재 과정 버전을 바인딩하고 충돌 여부는 잠금 안에서 확인
    public void setVersion(Long version) {
        this.version = version;
    }

    // 생략은 유지하되 명시적 null은 거부하고 이름 공백을 검증 전에 제거
    @JsonSetter(nulls = Nulls.FAIL)
    public void setName(String name) {
        this.name = name == null ? null : name.strip();
    }

    // 정원 null도 명시적 제거 요청이므로 열 생략과 구분해 보존
    @JsonSetter(nulls = Nulls.SET)
    public void setCapacity(Integer capacity) {
        this.capacity = capacity;
        capacityProvided = true;
    }

    // 값이 null이어도 정원 필드를 지정했는지 판정
    public boolean hasCapacity() {
        return capacityProvided;
    }

    // 일정·조직·배정 등 다른 필드는 이 요청에서 지원하지 않음
    @JsonAnySetter
    public void rejectUnknown(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 과정 변경 필드입니다.");
    }
}
