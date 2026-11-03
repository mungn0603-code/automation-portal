package com.team1.portal.domain.organization.repository;

import com.team1.portal.domain.organization.entity.Area;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface AreaRepository extends JpaRepository<Area, Long> {
    Optional<Area> findByCode(String code);
}
