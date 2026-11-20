package com.team1.portal.domain.organization.entity;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "org_units")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OrgUnit {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 100)
    private String name;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder = 0;

    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    @Column(name = "is_closed", nullable = false)
    private boolean closed = false;

    @Version
    @Column(nullable = false)
    private long version;

    // 조직 생성 시 필요한 값을 한 번에 전달
    public OrgUnit(
            String name,
            int sortOrder,
            boolean active,
            boolean closed
    ) {
        this.name = name;
        this.sortOrder = sortOrder;
        this.active = active;
        this.closed = closed;
    }

    // 표시 설정만 변경하며 기존 폐쇄 여부와 소속·역할·과정 연결은 유지한다.
    public boolean changeSettings(String name, int sortOrder, boolean active) {
        return changeSettings(name, sortOrder, active, closed);
    }

    // 설정 이관에서는 파일의 폐쇄 여부도 함께 변경한다.
    public boolean changeSettings(String name, int sortOrder, boolean active, boolean closed) {
        if (name == null || name.isBlank() || name.length() > 100 || sortOrder < 0) {
            throw new IllegalArgumentException("조직 이름과 표시 순서를 확인해 주세요.");
        }
        if (this.name.equals(name) && this.sortOrder == sortOrder && this.active == active && this.closed == closed) {
            return false;
        }
        this.name = name;
        this.sortOrder = sortOrder;
        this.active = active;
        this.closed = closed;
        return true;
    }

    // 원본 목록의 표시 순서·활성 상태만 반영하고 폐쇄 정책은 유지
    public void applySeedData(int sortOrder, boolean active) {
        this.sortOrder = sortOrder;
        this.active = active;
    }
}
