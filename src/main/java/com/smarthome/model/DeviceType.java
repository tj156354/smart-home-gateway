package com.smarthome.model;

/**
 * 设备类型枚举
 */
public enum DeviceType {
    /** 开关（如Sonoff MiniL2，控制灯光） */
    SWITCH,
    /** 插座（如Zigbee智能墙壁插座） */
    SOCKET,
    /** 灯光（智能灯泡） */
    LIGHT,
    /** 窗帘（电动窗帘电机） */
    CURTAIN,
    /** 传感器（温湿度、人体感应等） */
    SENSOR,
    /** 摄像头 */
    CAMERA,
    /** 其他 */
    OTHER
}
