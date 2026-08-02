const { contextBridge } = require('electron');

// 预留：后续需要主进程与页面通信时在此扩展
contextBridge.exposeInMainWorld('smartHome', {
  version: '0.1.0'
});
