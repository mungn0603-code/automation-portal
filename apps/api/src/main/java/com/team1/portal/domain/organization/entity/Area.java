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

    @Version
    @Column(nullable = false)
    private long version;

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

    // 원본 영역 설정을 기존 ID를 유지한 채 반영
    public void applySeedData(
            String name, // 원본 영역 이름
            int sortOrder, // 표시 순서
            boolean active, // 활성 여부
            boolean allowCrossAreaView // 타 영역 열람 허용
    ) {
        this.name = name;
        this.sortOrder = sortOrder;
        this.active = active;
        this.allowCrossAreaView = allowCrossAreaView;
    }
}
