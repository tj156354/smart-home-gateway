/**
 * 本地MQTT Broker (基于Aedes)
 * 替代Docker中的Mosquitto，Windows原生运行
 */
const { Aedes } = require('aedes');
const aedes = new Aedes();
const net = require('net');

const PORT = 1883;

const server = net.createServer(aedes.handle);

server.listen(PORT, () => {
    console.log(`[MQTT Broker] 已启动，端口: ${PORT}`);
    console.log(`[MQTT Broker] 等待连接...`);
});

// 客户端连接事件
aedes.on('client', (client) => {
    console.log(`[MQTT] 客户端连接: ${client.id}`);
});

// 客户端断开事件
aedes.on('clientDisconnect', (client) => {
    console.log(`[MQTT] 客户端断开: ${client.id}`);
});

// 消息发布事件（调试用）
aedes.on('publish', (packet, client) => {
    if (client && !packet.topic.startsWith('$SYS')) {
        console.log(`[MQTT] 消息: ${packet.topic} -> ${packet.payload.toString().substring(0, 100)}`);
    }
});

console.log('按 Ctrl+C 停止 MQTT Broker');
