package com.team1.portal.domain.organization.repository;

import com.team1.portal.domain.organization.entity.OrgUnit;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface OrgUnitRepository extends JpaRepository<OrgUnit, Long> {
    Optional<OrgUnit> findByCode(String code);
}
