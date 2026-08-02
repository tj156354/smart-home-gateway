package com.smarthome.repository;

import com.smarthome.model.Device;
import com.smarthome.model.DeviceType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface DeviceRepository extends JpaRepository<Device, Long> {

    Optional<Device> findByIeeeAddress(String ieeeAddress);

    Optional<Device> findByFriendlyName(String friendlyName);

    List<Device> findByDeviceType(DeviceType deviceType);

    List<Device> findByRoom(String room);

    List<Device> findByOnlineTrue();
}
