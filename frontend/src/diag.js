// 黑匣子记录器：手势返回链 / 下载桥等关键链路打点写入 localStorage，
// 真机问题由用户在设置页截图诊断区回传，避免隔着 WebView 盲猜。
const KEY = 'smart_home_diag'

let buffer = []
try { buffer = JSON.parse(localStorage.getItem(KEY) || '[]') } catch { buffer = [] }

export function diag(msg) {
  try {
    buffer = [...buffer.slice(-79), `${new Date().toISOString().slice(11, 19)} ${msg}`]
    localStorage.setItem(KEY, JSON.stringify(buffer))
  } catch { /* 记录失败不影响主流程 */ }
}

export const readDiag = () => buffer.join('\n')

export function clearDiag() {
  buffer = []
  try { localStorage.removeItem(KEY) } catch { /* ignore */ }
}
