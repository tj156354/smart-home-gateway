package com.smarthome.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 设备状态（从Zigbee2MQTT接收到的实时状态）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class DeviceState {

    /** 开关状态: ON / OFF */
    private String state;

    /** 亮度 0-255（灯光设备） */
    private Integer brightness;

    /** 色温（灯光设备） */
    private Integer colorTemp;

    /** 功率（计量插座，单位W） */
    private Double power;

    /** 电压（计量插座，单位V） */
    private Double voltage;

    /** 电流（计量插座，单位A） */
    private Double current;

    /** 累计用电量（计量插座，单位kWh） */
    private Double energy;

    /** 窗帘位置 0-100 */
    private Integer position;

    /** 温度（传感器） */
    private Double temperature;

    /** 湿度（传感器） */
    private Double humidity;

    /** 设备是否在线 */
    private Boolean online;

    /** 链路质量（信号强度） */
    private Integer linkQuality;
}
