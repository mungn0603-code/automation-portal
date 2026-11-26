package com.team1.portal.domain.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AccessLevel;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.io.Serial;
import java.io.Serializable;

@Embeddable // 다른 엔티티 안에 포함할 수 있는 타입
@Getter
@EqualsAndHashCode // 두 ID가 같으면 같은 키로 판단
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class UserAreaId implements Serializable { // 복합키 클래스
    @Serial
    private static final long serialVersionUID = 1L;


    @Column(name = "user_id")
    private Long userId;

    @Column(name = "area_id")
    private Long areaId;

    public UserAreaId(Long userId, Long areaId) {
        this.userId = userId;
        this.areaId = areaId;
    }
}
