package com.team1.portal.domain.tag.entity;

import com.team1.portal.domain.business.entity.Business;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "tags")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TemplateTag {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "business_id", nullable = false, updatable = false)
    private Business business;

    @Column(nullable = false, length = 50)
    private String name;

    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    @Version
    private long version;

    // 값이 달라질 때만 이름·선택 상태를 변경해 무변경 요청의 버전을 유지한다.
    public boolean changeSettings(String name, boolean active) {
        if (this.name.equals(name) && this.active == active) {
            return false;
        }
        this.name = name;
        this.active = active;
        return true;
    }
}
