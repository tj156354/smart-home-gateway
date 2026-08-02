/**
 * 启动Zigbee2MQTT (本地Node.js方式)
 * 使用COM3串口连接CC2652P协调器
 */
const { start } = require('zigbee2mqtt');
const path = require('path');

// 指定配置目录
const dataPath = path.resolve(__dirname, '..', 'docker', 'zigbee2mqtt', 'data');

console.log('[Zigbee2MQTT] 启动中...');
console.log(`[Zigbee2MQTT] 配置目录: ${dataPath}`);
console.log('[Zigbee2MQTT] 串口: COM3');
console.log('');

process.env.ZIGBEE2MQTT_DATA = dataPath;

start();
