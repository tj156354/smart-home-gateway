const { app, BrowserWindow, Menu, Tray, shell, dialog } = require('electron');
const path = require('path');
const fs = require('fs');

let mainWindow = null;
let tray = null;

// 读取配置（服务器地址）。打包后config.json在resources目录，开发时在同目录
function loadConfig() {
  const candidates = [
    path.join(process.resourcesPath || '', 'config.json'),
    path.join(__dirname, 'config.json')
  ];
  for (const p of candidates) {
    try {
      if (fs.existsSync(p)) {
        return { path: p, data: JSON.parse(fs.readFileSync(p, 'utf-8')) };
      }
    } catch (e) {
      console.error('读取配置失败:', p, e.message);
    }
  }
  return { path: candidates[candidates.length - 1], data: { serverUrl: 'http://localhost:8123' } };
}

function saveServerUrl(configPath, url) {
  try {
    const data = { serverUrl: url, remark: '本地: http://localhost:8123；远程: cpolar公网地址' };
    fs.writeFileSync(configPath, JSON.stringify(data, null, 2), 'utf-8');
    return true;
  } catch (e) {
    console.error('保存配置失败:', e.message);
    return false;
  }
}

let config = loadConfig();

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 1280,
    height: 820,
    minWidth: 900,
    minHeight: 600,
    title: '智能家居中控',
    webPreferences: {
      nodeIntegration: false,
      contextIsolation: true,
      preload: path.join(__dirname, 'preload.cjs')
    },
    autoHideMenuBar: false,
    show: false
  });

  loadServer();

  mainWindow.once('ready-to-show', () => mainWindow.show());

  mainWindow.on('close', (event) => {
    if (!app.isQuitting) {
      event.preventDefault();
      mainWindow.hide();
    }
  });

  createMenu();
}

function loadServer() {
  const url = (config.data && config.data.serverUrl) || 'http://localhost:8123';
  console.log('加载服务器地址:', url);
  mainWindow.loadURL(url).catch(err => {
    console.error('加载失败:', err);
    mainWindow.loadURL('data:text/html;charset=utf-8,' +
      encodeURIComponent('<h2 style="font-family:sans-serif;text-align:center;margin-top:20%">无法连接服务器<br><br>' +
        url + '<br><br>请确认 Home Assistant 已启动，或在【设置→服务器地址】中修改</h2>'));
  });
}

// 弹窗修改服务器地址（本地/远程切换）
async function changeServerUrl() {
  const current = (config.data && config.data.serverUrl) || 'http://localhost:8123';
  const result = await dialog.showMessageBox(mainWindow, {
    type: 'question',
    title: '服务器地址',
    message: '当前地址：' + current,
    detail: '本地访问：http://localhost:8123\n远程访问：填 cpolar 分配的公网地址\n\n点"切换到远程"手动输入，或"重置本地"。',
    buttons: ['取消', '重置为本地', '切换到远程(手动改config.json)'],
    defaultId: 0,
    cancelId: 0
  });
  if (result.response === 1) {
    config.data.serverUrl = 'http://localhost:8123';
    saveServerUrl(config.path, config.data.serverUrl);
    loadServer();
  } else if (result.response === 2) {
    // 打开config.json让用户手动填远程地址
    shell.openPath(config.path);
    dialog.showMessageBox(mainWindow, {
      type: 'info',
      title: '提示',
      message: '已打开配置文件',
      detail: '把 serverUrl 改成 cpolar 公网地址后保存，然后重启本程序即可。'
    });
  }
}

function createMenu() {
  const template = [
    {
      label: '文件',
      submenu: [
        { label: '刷新', accelerator: 'CmdOrCtrl+R', role: 'reload' },
        { type: 'separator' },
        { label: '退出', accelerator: 'CmdOrCtrl+Q', click: () => { app.isQuitting = true; app.quit(); } }
      ]
    },
    {
      label: '设置',
      submenu: [
        { label: '服务器地址(本地/远程)', click: () => changeServerUrl() },
        { type: 'separator' },
        { label: '重新连接', click: () => loadServer() }
      ]
    },
    {
      label: '视图',
      submenu: [
        { label: '放大', accelerator: 'CmdOrCtrl+Plus', role: 'zoomIn' },
        { label: '缩小', accelerator: 'CmdOrCtrl+-', role: 'zoomOut' },
        { label: '重置缩放', accelerator: 'CmdOrCtrl+0', role: 'resetZoom' },
        { type: 'separator' },
        { label: '全屏', accelerator: 'F11', role: 'togglefullscreen' },
        { label: '开发者工具', accelerator: 'F12', role: 'toggleDevTools' }
      ]
    },
    {
      label: '帮助',
      submenu: [
        {
          label: '关于',
          click: () => {
            dialog.showMessageBox(mainWindow, {
              type: 'info',
              title: '关于',
              message: '智能家居中控',
              detail: '版本: 0.1.0\n\n基于 Home Assistant 的全屋智能控制客户端'
            });
          }
        }
      ]
    }
  ];
  Menu.setApplicationMenu(Menu.buildFromTemplate(template));
}

function createTray() {
  try {
    // 无自定义图标时跳过托盘，避免报错
    const iconPath = path.join(__dirname, 'icon.png');
    if (!fs.existsSync(iconPath)) return;
    tray = new Tray(iconPath);
    tray.setToolTip('智能家居中控');
    tray.setContextMenu(Menu.buildFromTemplate([
      { label: '显示主窗口', click: () => mainWindow.show() },
      { type: 'separator' },
      { label: '退出', click: () => { app.isQuitting = true; app.quit(); } }
    ]));
    tray.on('click', () => mainWindow.show());
  } catch (e) {
    console.log('托盘创建跳过:', e.message);
  }
}

app.whenReady().then(() => {
  createWindow();
  createTray();
  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow();
  });
});

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') app.quit();
});

app.on('before-quit', () => { app.isQuitting = true; });
