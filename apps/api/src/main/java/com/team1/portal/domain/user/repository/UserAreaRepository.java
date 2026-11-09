package com.team1.portal.domain.user.repository;

import com.team1.portal.domain.user.entity.UserArea;
import com.team1.portal.domain.user.entity.UserAreaId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.EntityGraph;

import java.util.List;

public interface UserAreaRepository extends JpaRepository<UserArea, UserAreaId> {
    List<UserArea> findAllByUser_Id(Long userId);

    // 현재 후보 페이지의 영역을 한 번에 읽어 사용자별 추가 조회 방지
    @EntityGraph(attributePaths = "area")
    List<UserArea> findAllByUser_IdIn(List<Long> userIds);
}
