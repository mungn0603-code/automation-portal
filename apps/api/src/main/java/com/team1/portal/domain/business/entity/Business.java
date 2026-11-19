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

    // 관리자가 확정한 이름·표시 순서·활성 상태가 달라질 때만 변경한다.
    public boolean changeSettings(String name, int sortOrder, boolean active) {
        if (name == null || name.isBlank() || name.length() > 100 || sortOrder < 0) {
            throw new IllegalArgumentException("사업 이름과 표시 순서를 확인해 주세요.");
        }
        if (this.name.equals(name) && this.sortOrder == sortOrder && this.active == active) {
            return false;
        }
        this.name = name;
        this.sortOrder = sortOrder;
        this.active = active;
        return true;
    }

    // 원본 사업의 표시 순서·활성 상태 반영
    public void applySeedData(int sortOrder, boolean active) {
        this.sortOrder = sortOrder;
        this.active = active;
    }
}
