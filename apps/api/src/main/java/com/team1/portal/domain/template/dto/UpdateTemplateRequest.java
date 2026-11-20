package com.team1.portal.domain.template.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.team1.portal.domain.template.entity.ReferenceType;
import com.team1.portal.domain.template.entity.TaskTemplate;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.AccessLevel;
import lombok.Getter;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Getter
@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
public class UpdateTemplateRequest {
    @NotNull
    @PositiveOrZero
    @Schema(description = "현재 템플릿 version", example = "0")
    private Long version;

    @Pattern(regexp = "[1-9][0-9]*")
    @Schema(description = "업무 영역 ID. 생략은 유지, null은 거부")
    private String areaId;

    @Size(min = 1, max = 255)
    @Schema(description = "업무 제목. 생략은 유지, null은 거부")
    private String title;

    @Size(max = 50)
    @Schema(description = "업무 단계. null·빈 문자열은 제거")
    private String phase;

    @Schema(description = "시작일·종료일·월 주기·상시 간 전환 지원. 생략은 유지, null은 거부")
    private ReferenceType referenceType;

    @Schema(description = "기본 달력 일수. null은 제거")
    private Integer defaultOffsetDays;

    @Schema(description = "장기 과정 달력 일수. null은 제거")
    private Integer longOffsetDays;

    @Schema(description = "단기 과정 달력 일수. null은 제거")
    private Integer shortOffsetDays;

    @Schema(description = "업무 수행자 설명. null·빈 문자열은 제거")
    private String performer;

    @Schema(description = "시스템 이름. null·빈 문자열은 제거")
    private String systemName;

    @Schema(description = "보조 문구. null·빈 문자열은 제거")
    private String displayText;

    @Schema(description = "확인 필요 여부. 생략은 유지, null은 거부")
    private Boolean requiresReview;

    @Schema(description = "표시 순서. 생략은 유지, null은 거부")
    private Integer sortOrder;

    @Schema(description = "활성 여부. 생략은 유지, null은 거부")
    private Boolean isActive;

    @Size(max = 100)
    @Schema(description = "같은 사업의 태그 ID, 최대 100개. 생략은 유지, []는 해제, null은 거부")
    private List<@NotNull @Pattern(regexp = "[1-9][0-9]*") String> tagIds;

    @Size(max = 100)
    @Schema(description = "문서 ID, 최대 100개. 생략은 유지, []는 해제, null은 거부")
    private List<@NotNull @Pattern(regexp = "[1-9][0-9]*") String> documentIds;

    @Getter(AccessLevel.NONE)
    @Schema(hidden = true)
    private final Set<String> provided = new HashSet<>();

    // 수정 기준 버전을 받으며 실제 충돌은 저장 시 검사
    public void setVersion(Long version) {
        this.version = version;
    }

    // 업무 영역 ID. 생략은 유지, null은 거부
    @JsonSetter(nulls = Nulls.FAIL)
    public void setAreaId(String areaId) {
        this.areaId = areaId == null ? null : areaId.strip();
        provided.add("areaId");
    }

    // 업무 제목. 생략은 유지, null은 거부
    @JsonSetter(nulls = Nulls.FAIL)
    public void setTitle(String title) {
        this.title = title == null ? null : title.strip();
        provided.add("title");
    }

    // 업무 단계. null·빈 문자열은 제거
    @JsonSetter(nulls = Nulls.SET)
    public void setPhase(String phase) {
        this.phase = phase == null ? null : phase.strip();
        provided.add("phase");
    }

    // 기준 종류. 생략은 유지, null은 거부
    @JsonSetter(nulls = Nulls.FAIL)
    public void setReferenceType(ReferenceType referenceType) {
        this.referenceType = referenceType;
        provided.add("referenceType");
    }

    // 기본 달력 일수. null은 제거
    @JsonSetter(nulls = Nulls.SET)
    public void setDefaultOffsetDays(Integer defaultOffsetDays) {
        this.defaultOffsetDays = defaultOffsetDays;
        provided.add("defaultOffsetDays");
    }

    // 장기 과정 달력 일수. null은 제거
    @JsonSetter(nulls = Nulls.SET)
    public void setLongOffsetDays(Integer longOffsetDays) {
        this.longOffsetDays = longOffsetDays;
        provided.add("longOffsetDays");
    }

    // 단기 과정 달력 일수. null은 제거
    @JsonSetter(nulls = Nulls.SET)
    public void setShortOffsetDays(Integer shortOffsetDays) {
        this.shortOffsetDays = shortOffsetDays;
        provided.add("shortOffsetDays");
    }

    // 업무 수행자 설명. null·빈 문자열은 제거
    @JsonSetter(nulls = Nulls.SET)
    public void setPerformer(String performer) {
        this.performer = performer == null ? null : performer.strip();
        provided.add("performer");
    }

    // 시스템 이름. null·빈 문자열은 제거
    @JsonSetter(nulls = Nulls.SET)
    public void setSystemName(String systemName) {
        this.systemName = systemName == null ? null : systemName.strip();
        provided.add("systemName");
    }

    // 보조 문구. null·빈 문자열은 제거
    @JsonSetter(nulls = Nulls.SET)
    public void setDisplayText(String displayText) {
        this.displayText = displayText == null ? null : displayText.strip();
        provided.add("displayText");
    }

    // 확인 필요 여부. 생략은 유지, null은 거부
    @JsonSetter(nulls = Nulls.FAIL)
    public void setRequiresReview(Boolean requiresReview) {
        this.requiresReview = requiresReview;
        provided.add("requiresReview");
    }

    // 표시 순서. 생략은 유지, null은 거부
    @JsonSetter(nulls = Nulls.FAIL)
    public void setSortOrder(Integer sortOrder) {
        this.sortOrder = sortOrder;
        provided.add("sortOrder");
    }

    // 활성 여부. 생략은 유지, null은 거부
    @JsonSetter(nulls = Nulls.FAIL)
    public void setIsActive(Boolean isActive) {
        this.isActive = isActive;
        provided.add("isActive");
    }

    // 태그 ID. 생략은 유지, 빈 배열은 해제, null은 거부
    @JsonSetter(nulls = Nulls.FAIL)
    public void setTagIds(List<String> tagIds) {
        this.tagIds = tagIds;
        provided.add("tagIds");
    }

    // 문서 ID. 생략은 유지, 빈 배열은 해제, null은 거부
    @JsonSetter(nulls = Nulls.FAIL)
    public void setDocumentIds(List<String> documentIds) {
        this.documentIds = documentIds;
        provided.add("documentIds");
    }

    // 파일의 모든 필드를 지정된 변경값으로 옮겨 null인 선택 필드도 반영한다.
    public static UpdateTemplateRequest replacement(long version, CreateTemplateRequest source, boolean active) {
        var request = new UpdateTemplateRequest();
        request.setVersion(version);
        request.setAreaId(source.areaId());
        request.setTitle(source.title());
        request.setPhase(source.phase());
        request.setReferenceType(source.referenceType());
        request.setDefaultOffsetDays(source.defaultOffsetDays());
        request.setLongOffsetDays(source.longOffsetDays());
        request.setShortOffsetDays(source.shortOffsetDays());
        request.setPerformer(source.performer());
        request.setSystemName(source.systemName());
        request.setDisplayText(source.displayText());
        request.setRequiresReview(source.requiresReview());
        request.setSortOrder(source.sortOrder());
        request.setIsActive(active);
        request.setTagIds(source.tagIds());
        request.setDocumentIds(source.documentIds());
        return request;
    }

    // 현재 값과 지정한 변경값을 합쳐 등록과 동일한 최종 필드 검증에 사용
    public CreateTemplateRequest merge(TaskTemplate template) {
        return new CreateTemplateRequest(
                template.getBusiness().getId().toString(),
                provided.contains("areaId") ? areaId : template.getArea().getId().toString(),
                template.getTemplateKey(),
                provided.contains("title") ? title : template.getTitle(),
                provided.contains("phase") ? phase : template.getPhase(),
                provided.contains("referenceType") ? referenceType : template.getReferenceType(),
                provided.contains("defaultOffsetDays") ? defaultOffsetDays : template.getDefaultOffsetDays(),
                provided.contains("longOffsetDays") ? longOffsetDays : template.getLongOffsetDays(),
                provided.contains("shortOffsetDays") ? shortOffsetDays : template.getShortOffsetDays(),
                provided.contains("performer") ? performer : template.getPerformer(),
                provided.contains("systemName") ? systemName : template.getSystemName(),
                provided.contains("displayText") ? displayText : template.getDisplayText(),
                provided.contains("requiresReview") ? requiresReview : template.isRequiresReview(),
                provided.contains("sortOrder") ? sortOrder : template.getSortOrder(),
                provided.contains("tagIds") ? tagIds
                        : template.getTags().stream().map(tag -> tag.getId().toString()).sorted().toList(),
                provided.contains("documentIds") ? documentIds
                        : template.getDocumentIds().stream().sorted().map(Object::toString).toList()
        );
    }

    // 활성 상태도 생략한 경우 현재 값을 유지
    public boolean activeOrCurrent(TaskTemplate template) {
        return provided.contains("isActive") ? isActive : template.isActive();
    }

    // 버전만 보내거나 변경 필드를 모두 생략한 요청 구분
    public boolean hasChanges() {
        return !provided.isEmpty();
    }

    // 사업·템플릿 키와 지원하지 않는 필드의 변경 차단
    @JsonAnySetter
    public void rejectUnknown(String field, Object value) {
        throw new IllegalArgumentException("지원하지 않는 템플릿 변경 필드입니다.");
    }
}
