package com.team1.portal.domain.tag.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Getter;

@Getter
public class UpdateTagRequest {
    @NotNull
    @Min(0)
    private Long version;

    @Size(min = 1, max = 50)
    @Pattern(regexp = "(?s).*[^\\p{javaWhitespace}].*", message = "공백이 아닌 태그 이름을 입력해 주세요.")
    @Schema(description = "앞뒤 공백 제거 후 1~50자. 생략은 유지, null은 거부")
    private String name;

    @Schema(description = "생략은 유지, false는 비활성화, true는 재활성화, null은 거부")
    private Boolean isActive;

    // 조회한 버전을 동시 수정 검사에 사용한다.
    public void setVersion(Long version) {
        this.version = version;
    }

    // 공백을 정리한 이름을 길이 검사와 중복 검사에 사용한다.
    @JsonSetter(nulls = Nulls.FAIL)
    public void setName(String name) {
        this.name = name.trim();
    }

    // 명시적 null을 생략과 구분하고 false도 실제 변경값으로 유지한다.
    @JsonSetter(nulls = Nulls.FAIL)
    public void setIsActive(Boolean active) {
        isActive = active;
    }

    // 오타·소속 사업 변경을 조용히 무시하지 않는다.
    @JsonAnySetter
    public void rejectUnknown(String name, Object value) {
        throw new IllegalArgumentException("지원하지 않는 필드입니다.");
    }
}
