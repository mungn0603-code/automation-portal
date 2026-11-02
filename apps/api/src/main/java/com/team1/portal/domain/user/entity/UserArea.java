package com.team1.portal.domain.user.entity;

import com.team1.portal.domain.organization.entity.Area;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "user_areas")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class UserArea {

    @EmbeddedId
    private UserAreaId id;

    @MapsId("userId") // 관계와 복합키가 같은 컬럼 사용
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @MapsId("areaId")
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "area_id", nullable = false)
    private Area area;

    public UserArea(User user, Area area) {
        this.user = user;
        this.area = area;
        this.id = new UserAreaId(user.getId(), area.getId());
    }
}
