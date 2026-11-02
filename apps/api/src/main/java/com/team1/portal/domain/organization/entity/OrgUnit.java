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

    // 업무용 코드
    @Column(nullable = false, unique = true, length = 50)
    private String code;

    @Column(nullable = false, unique = true, length = 100)
    private String name;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder = 0;

    @Column(name = "is_active", nullable = false)
    private boolean active = true;

    @Column(name = "is_closed", nullable = false)
    private boolean closed = false;

    // 조직 생성 시 필요한 값을 한 번에 전달
    public OrgUnit(
            String code,
            String name,
            int sortOrder,
            boolean active,
            boolean closed
    ) {
        this.code = code;
        this.name = name;
        this.sortOrder = sortOrder;
        this.active = active;
        this.closed = closed;
    }
}
