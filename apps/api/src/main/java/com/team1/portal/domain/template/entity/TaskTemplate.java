package com.team1.portal.domain.template.entity;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.tag.entity.TemplateTag;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.BatchSize;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

@Entity
@EntityListeners(AuditingEntityListener.class)
@Table(name = "task_templates")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TaskTemplate {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "business_id", nullable = false)
    private Business business;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "area_id", nullable = false)
    private Area area;

    @Column(name = "template_key", nullable = false, length = 100)
    private String templateKey;

    @Column(nullable = false, length = 255)
    private String title;

    @Column(length = 50)
    private String phase;

    @Enumerated(EnumType.STRING)
    @Column(name = "reference_type", nullable = false, length = 30)
    private ReferenceType referenceType;

    @Column(name = "default_offset_days")
    private Integer defaultOffsetDays;

    @Column(name = "long_offset_days")
    private Integer longOffsetDays;

    @Column(name = "short_offset_days")
    private Integer shortOffsetDays;

    @Column(columnDefinition = "text")
    private String performer;

    @Column(name = "system_name", columnDefinition = "text")
    private String systemName;

    @Column(name = "display_text", columnDefinition = "text")
    private String displayText;

    @Column(name = "requires_review", nullable = false)
    private boolean requiresReview;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    @Column(nullable = false)
    private int revision = 1;

    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    @ManyToMany
    @JoinTable(name = "task_template_tags", joinColumns = @JoinColumn(name = "template_id"),
            inverseJoinColumns = @JoinColumn(name = "tag_id"))
    @BatchSize(size = 100)
    private Set<TemplateTag> tags = new LinkedHashSet<>();

    @ElementCollection
    @CollectionTable(name = "task_template_documents", joinColumns = @JoinColumn(name = "template_id"))
    @Column(name = "document_id", nullable = false)
    @BatchSize(size = 100)
    private Set<Long> documentIds = new LinkedHashSet<>();

    @Version
    private long version;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @LastModifiedDate
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    // 검증한 등록값과 참조로 최초 템플릿 생성
    public TaskTemplate(
            Business business,
            Area area,
            CreateTemplateRequest request
    ) {
        this(business, area, request, List.of());
    }

    // 서비스에서 같은 사업으로 검증한 태그를 최초 설정과 함께 연결한다.
    public TaskTemplate(
            Business business, // 템플릿 소속 사업
            Area area, // 담당 영역
            CreateTemplateRequest request, // 검증한 등록값
            List<TemplateTag> tags // 같은 사업의 태그
    ) {
        this(business, area, request, tags, true);
    }

    // 이관 시 최초 등록부터 파일의 활성 상태를 보존한다.
    public TaskTemplate(
            Business business,
            Area area,
            CreateTemplateRequest request,
            List<TemplateTag> tags,
            boolean active
    ) {
        this.business = business;
        this.area = area;
        this.active = active;
        templateKey = request.templateKey();
        title = request.title();
        phase = request.phase();
        referenceType = request.referenceType();
        defaultOffsetDays = request.defaultOffsetDays();
        longOffsetDays = request.longOffsetDays();
        shortOffsetDays = request.shortOffsetDays();
        performer = request.performer();
        systemName = request.systemName();
        displayText = request.displayText();
        requiresReview = Boolean.TRUE.equals(request.requiresReview());
        sortOrder = request.sortOrder() == null ? 0 : request.sortOrder();
        documentIds.addAll(documentIds(request));
        this.tags.addAll(tags);
    }

    // 검증된 최종 설정이 실제로 달라질 때만 템플릿 개정을 한 번 증가
    public boolean changeSettings(
            Area area, // 변경 후 업무 영역
            CreateTemplateRequest request, // 기존 값과 수정값을 합쳐 검증한 설정
            boolean active // 변경 후 활성 상태
    ) {
        return changeSettings(area, request, active, List.copyOf(tags));
    }

    // 태그 연결과 다른 설정의 실제 변경을 한 번의 개정으로 반영한다.
    public boolean changeSettings(
            Area area, // 변경할 담당 영역
            CreateTemplateRequest request, // 현재 값과 합친 설정
            boolean active, // 최종 활성 상태
            List<TemplateTag> tags // 검증한 최종 연결 태그
    ) {
        Objects.requireNonNull(area);
        Objects.requireNonNull(request);
        if (!Objects.equals(business.getId().toString(), request.businessId())
                || !Objects.equals(templateKey, request.templateKey())
                || !Objects.equals(area.getId().toString(), request.areaId())) {
            throw new IllegalArgumentException("템플릿의 사업·키와 적용 영역을 확인해 주세요.");
        }
        Objects.requireNonNull(request.title());
        Objects.requireNonNull(request.referenceType());
        request.validateOffsets();
        boolean nextReview = Boolean.TRUE.equals(request.requiresReview());
        int nextOrder = request.sortOrder() == null ? 0 : request.sortOrder();
        var nextDocuments = documentIds(request);
        boolean sameTags = this.tags.stream().map(TemplateTag::getId).collect(Collectors.toSet())
                .equals(tags.stream().map(TemplateTag::getId).collect(Collectors.toSet()));
        if (Objects.equals(this.area.getId(), area.getId())
                && Objects.equals(title, request.title())
                && Objects.equals(phase, request.phase())
                && referenceType == request.referenceType()
                && Objects.equals(defaultOffsetDays, request.defaultOffsetDays())
                && Objects.equals(longOffsetDays, request.longOffsetDays())
                && Objects.equals(shortOffsetDays, request.shortOffsetDays())
                && Objects.equals(performer, request.performer())
                && Objects.equals(systemName, request.systemName())
                && Objects.equals(displayText, request.displayText())
                && requiresReview == nextReview && sortOrder == nextOrder && this.active == active
                && documentIds.equals(nextDocuments) && sameTags) {
            return false;
        }
        int nextRevision = Math.incrementExact(revision);
        this.area = area;
        title = request.title();
        phase = request.phase();
        referenceType = request.referenceType();
        defaultOffsetDays = request.defaultOffsetDays();
        longOffsetDays = request.longOffsetDays();
        shortOffsetDays = request.shortOffsetDays();
        performer = request.performer();
        systemName = request.systemName();
        displayText = request.displayText();
        requiresReview = nextReview;
        sortOrder = nextOrder;
        this.active = active;
        revision = nextRevision;
        if (!documentIds.equals(nextDocuments)) {
            documentIds.clear();
            documentIds.addAll(nextDocuments);
        }
        if (!sameTags) {
            this.tags.clear();
            this.tags.addAll(tags);
        }
        return true;
    }

    // 연결 태그의 이름 변경을 규칙 개정으로 기록해 완료 불일치를 판별한다.
    public void recordTagRename() {
        revision = Math.incrementExact(revision);
    }

    // 업무에 복사할 당시 태그 ID와 이름을 엔티티 참조 없이 구성한다.
    public Map<Long, String> tagSnapshot() {
        return tags.stream().collect(Collectors.toMap(TemplateTag::getId, TemplateTag::getName));
    }

    // 서비스에서 검증한 문서 ID를 순서와 중복에 영향받지 않는 집합으로 바꾼다.
    private static Set<Long> documentIds(CreateTemplateRequest request) {
        if (request.documentIds() == null) {
            return Set.of();
        }
        return request.documentIds().stream().map(Long::valueOf)
                .collect(Collectors.toCollection(TreeSet::new));
    }
}
