package com.team1.portal.domain.business.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "businesses")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Business {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 100)
    private String name;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    @Version
    @Column(nullable = false)
    private long version;

    // 사업 설정에 필요한 기본값을 지정
    public Business(
            String name,
            int sortOrder,
            boolean active
    ) {
        this.name = name;
        this.sortOrder = sortOrder;
        this.active = active;
    }

    // 원본 사업의 표시 순서·활성 상태 반영
    public void applySeedData(int sortOrder, boolean active) {
        this.sortOrder = sortOrder;
        this.active = active;
    }
}
