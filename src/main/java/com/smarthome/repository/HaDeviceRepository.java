package com.smarthome.repository;

import com.smarthome.model.HaDevice;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface HaDeviceRepository extends JpaRepository<HaDevice, String> {
    List<HaDevice> findByPendingTrueOrderByNameAsc();
}
