package com.team1.portal.domain.user.repository;

import com.team1.portal.domain.user.entity.UserArea;
import com.team1.portal.domain.user.entity.UserAreaId;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface UserAreaRepository extends JpaRepository<UserArea, UserAreaId> {
    List<UserArea> findAllByUser_Id(Long userId);
}
