package com.smarthome.repository;

import com.smarthome.model.HaEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface HaEntityRepository extends JpaRepository<HaEntity, String> {
    List<HaEntity> findByVisibleTrueOrderBySortOrderAscNameAsc();
    List<HaEntity> findByFavoriteTrueAndVisibleTrueOrderBySortOrderAscNameAsc();
    List<HaEntity> findByDeviceIdOrderBySortOrderAscNameAsc(String deviceId);
    List<HaEntity> findByDomainAndVisibleTrueOrderByNameAsc(String domain);
    long countByAvailableFalse();
    long countByVisibleTrue();
}
