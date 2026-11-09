package com.team1.portal.domain.template.entity;

import com.team1.portal.domain.business.entity.Business;
import com.team1.portal.domain.organization.entity.Area;
import com.team1.portal.domain.template.dto.CreateTemplateRequest;
import jakarta.persistence.*;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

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
        this.business = business;
        this.area = area;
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
    }
}
