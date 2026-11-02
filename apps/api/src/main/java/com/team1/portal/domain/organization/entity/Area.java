package com.team1.portal.domain.organization.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "areas")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Area {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // 업무용 코드
    @Column(nullable = false, unique = true, length = 50)
    private String code;

    @Column(nullable = false, unique = true, length = 100)
    private String name;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder = 0;

    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    @Column(name = "allow_cross_area_view", nullable = false)
    private boolean allowCrossAreaView = false;

    // 영역 생성 시 필요한 값을 한 번에 전달
    public Area(
            String code,
            String name,
            int sortOrder,
            boolean active,
            boolean allowCrossAreaView
    ) {
        this.code = code;
        this.name = name;
        this.sortOrder = sortOrder;
        this.active = active;
        this.allowCrossAreaView = allowCrossAreaView;
    }
}
