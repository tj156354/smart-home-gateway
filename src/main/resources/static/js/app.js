// ============ 智能家居中控前端 ============

const API_BASE = '';  // 同源，不需要前缀
let devices = [];
let ws = null;

// ============ 页面初始化 ============
document.addEventListener('DOMContentLoaded', () => {
    loadDevices();
    connectWebSocket();
    // 每30秒刷新一次设备列表
    setInterval(loadDevices, 30000);
});

// ============ 加载设备列表 ============
async function loadDevices() {
    try {
        const res = await fetch(`${API_BASE}/api/devices`);
        if (!res.ok) throw new Error('请求失败');
        devices = await res.json();
        renderDevices();
    } catch (e) {
        console.error('加载设备失败:', e);
        document.getElementById('deviceGrid').innerHTML = `
            <div class="empty-state">
                <div class="icon">📡</div>
                <p>无法连接服务器，请确认服务已启动</p>
            </div>
        `;
    }
}

// ============ 渲染设备列表 ============
function renderDevices() {
    const grid = document.getElementById('deviceGrid');

    if (devices.length === 0) {
        grid.innerHTML = `
            <div class="empty-state">
                <div class="icon">🔌</div>
                <p>暂无设备，请先配对你的Zigbee设备</p>
                <button class="btn btn-primary" onclick="startPairing()">开始配对</button>
            </div>
        `;
        return;
    }

    grid.innerHTML = devices.map(device => {
        const state = parseState(device.lastStateJson);
        const isOn = state.state === 'ON';
        const icon = getDeviceIcon(device.deviceType);

        return `
            <div class="device-card ${isOn ? 'on' : ''}" onclick="openDevice(${device.id})">
                <div class="device-icon">${icon}</div>
                <div class="device-name">${device.friendlyName}</div>
                <div class="device-room">${device.room || '未分配房间'}</div>
                <div class="device-status">
                    ${device.online
                        ? `<span class="device-state ${isOn ? 'on' : 'off'}">${isOn ? '已开启' : '已关闭'}</span>`
                        : '<span class="device-offline">离线</span>'
                    }
                    <div class="toggle ${isOn ? 'on' : ''}" onclick="event.stopPropagation(); toggleDevice(${device.id}, '${isOn ? 'OFF' : 'ON'}')"></div>
                </div>
            </div>
        `;
    }).join('');
}

// ============ 打开设备控制弹窗 ============
function openDevice(deviceId) {
    const device = devices.find(d => d.id === deviceId);
    if (!device) return;

    const state = parseState(device.lastStateJson);
    const isOn = state.state === 'ON';
    const icon = getDeviceIcon(device.deviceType);

    document.getElementById('modalTitle').textContent = `${icon} ${device.friendlyName}`;

    let controlHtml = `<div class="control-panel">`;

    // 电源按钮
    controlHtml += `
        <div class="power-btn ${isOn ? 'on' : ''}" onclick="toggleDevice(${device.id}, '${isOn ? 'OFF' : 'ON'}')">
            ⏻
        </div>
        <p style="color: #888; margin-bottom: 20px;">${isOn ? '点击关闭' : '点击开启'}</p>
    `;

    // 计量数据（插座类设备）
    if (device.deviceType === 'SOCKET' || state.power !== undefined) {
        controlHtml += `
            <div class="stats-grid">
                <div class="stat-item">
                    <div class="stat-value">${state.power !== undefined ? state.power.toFixed(1) : '--'}</div>
                    <div class="stat-label">功率 (W)</div>
                </div>
                <div class="stat-item">
                    <div class="stat-value">${state.voltage !== undefined ? state.voltage.toFixed(0) : '--'}</div>
                    <div class="stat-label">电压 (V)</div>
                </div>
                <div class="stat-item">
                    <div class="stat-value">${state.current !== undefined ? state.current.toFixed(2) : '--'}</div>
                    <div class="stat-label">电流 (A)</div>
                </div>
                <div class="stat-item">
                    <div class="stat-value">${state.energy !== undefined ? state.energy.toFixed(2) : '--'}</div>
                    <div class="stat-label">累计用电 (kWh)</div>
                </div>
            </div>
        `;
    }

    // 设备信息
    controlHtml += `
        <div style="margin-top: 24px; text-align: left; font-size: 13px; color: #888;">
            <p>型号: ${device.model || '未知'}</p>
            <p>制造商: ${device.manufacturer || '未知'}</p>
            <p>地址: ${device.ieeeAddress}</p>
            <p>最后活跃: ${device.lastSeen ? new Date(device.lastSeen).toLocaleString() : '未知'}</p>
        </div>
    `;

    controlHtml += `</div>`;

    document.getElementById('modalBody').innerHTML = controlHtml;
    document.getElementById('modalOverlay').classList.add('active');
}

// ============ 关闭弹窗 ============
function closeModal() {
    document.getElementById('modalOverlay').classList.remove('active');
}

// ============ 控制设备开关 ============
async function toggleDevice(deviceId, targetState) {
    try {
        const res = await fetch(`${API_BASE}/api/devices/${deviceId}/control`, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ state: targetState })
        });
        if (res.ok) {
            // 乐观更新UI
            const device = devices.find(d => d.id === deviceId);
            if (device) {
                const state = parseState(device.lastStateJson);
                state.state = targetState;
                device.lastStateJson = JSON.stringify(state);
                renderDevices();
                // 如果弹窗开着，也更新弹窗
                if (document.getElementById('modalOverlay').classList.contains('active')) {
                    openDevice(deviceId);
                }
            }
            showToast(`已${targetState === 'ON' ? '开启' : '关闭'}`);
        }
    } catch (e) {
        console.error('控制设备失败:', e);
        showToast('操作失败，请重试');
    }
}

// ============ 开始配对 ============
async function startPairing() {
    try {
        const res = await fetch(`${API_BASE}/api/devices/pair?duration=120`, { method: 'POST' });
        if (res.ok) {
            showToast('配对模式已开启 (120秒)，请操作设备进入配对状态');
            // 120秒后刷新设备列表
            setTimeout(loadDevices, 5000);
        }
    } catch (e) {
        showToast('开启配对模式失败');
    }
}

// ============ WebSocket实时连接 ============
function connectWebSocket() {
    const protocol = location.protocol === 'https:' ? 'wss:' : 'ws:';
    ws = new WebSocket(`${protocol}//${location.host}/ws/devices`);

    ws.onopen = () => {
        document.getElementById('mqttStatus').className = 'status-dot online';
        document.getElementById('mqttStatusText').textContent = '已连接';
    };

    ws.onmessage = (event) => {
        try {
            const data = JSON.parse(event.data);
            if (data.type === 'device_state') {
                // 实时更新设备状态
                const device = devices.find(d => d.id === data.deviceId);
                if (device) {
                    device.lastStateJson = JSON.stringify(data.state);
                    device.online = true;
                    renderDevices();
                }
            }
        } catch (e) {
            console.error('解析WebSocket消息失败:', e);
        }
    };

    ws.onclose = () => {
        document.getElementById('mqttStatus').className = 'status-dot offline';
        document.getElementById('mqttStatusText').textContent = '已断开';
        // 5秒后重连
        setTimeout(connectWebSocket, 5000);
    };

    ws.onerror = () => {
        document.getElementById('mqttStatus').className = 'status-dot offline';
        document.getElementById('mqttStatusText').textContent = '连接失败';
    };
}

// ============ 工具函数 ============
function parseState(json) {
    if (!json) return {};
    try {
        return JSON.parse(json);
    } catch (e) {
        return {};
    }
}

function getDeviceIcon(type) {
    const icons = {
        'SWITCH': '💡',
        'SOCKET': '🔌',
        'LIGHT': '💡',
        'CURTAIN': '🪟',
        'SENSOR': '🌡️',
        'CAMERA': '📷',
        'OTHER': '📦'
    };
    return icons[type] || '📦';
}

function showToast(message) {
    // 创建或复用toast元素
    let toast = document.querySelector('.pairing-toast');
    if (!toast) {
        toast = document.createElement('div');
        toast.className = 'pairing-toast';
        document.body.appendChild(toast);
    }
    toast.textContent = message;
    toast.style.display = 'block';
    setTimeout(() => { toast.style.display = 'none'; }, 3000);
}

// ESC关闭弹窗
document.addEventListener('keydown', (e) => {
    if (e.key === 'Escape') closeModal();
});
