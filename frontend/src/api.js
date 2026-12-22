import { diag } from './diag'

const ACCESS_KEY = 'smart_home_access'
const REFRESH_KEY = 'smart_home_refresh'
const LAST_USER_KEY = 'smart_home_last_user'

// 基路径自适应：局域网根路径为 '/'，经 Tailscale Funnel /app/ 子路径访问时为 '/app/'
const BASE = (() => {
  try {
    const p = new URL(document.baseURI || location.href).pathname
    return p.endsWith('/') ? p : p.slice(0, p.lastIndexOf('/') + 1)
  } catch { return '/' }
})()
const withBase = path => (path.startsWith(BASE) ? path : BASE + String(path).replace(/^\//, ''))

export const lastUser = () => localStorage.getItem(LAST_USER_KEY)
export const rememberUser = name => {
  if (name) localStorage.setItem(LAST_USER_KEY, name)
}

export const session = {
  access: () => localStorage.getItem(ACCESS_KEY),
  refresh: () => localStorage.getItem(REFRESH_KEY),
  save(data) {
    localStorage.setItem(ACCESS_KEY, data.accessToken)
    localStorage.setItem(REFRESH_KEY, data.refreshToken)
  },
  clear() {
    localStorage.removeItem(ACCESS_KEY)
    localStorage.removeItem(REFRESH_KEY)
  }
}

async function renew() {
  const refreshToken = session.refresh()
  if (!refreshToken) return false
  const response = await fetch(withBase('/api/auth/refresh'), {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ refreshToken })
  })
  if (!response.ok) return false
  session.save(await response.json())
  return true
}

export async function api(path, options = {}, retry = true) {
  const headers = { ...(options.body ? { 'Content-Type': 'application/json' } : {}), ...options.headers }
  if (session.access()) headers.Authorization = `Bearer ${session.access()}`
  const response = await fetch(withBase(path), { ...options, headers })
  if (response.status === 401 && retry && await renew()) return api(path, options, false)
  if (!response.ok) {
    let message = `请求失败 (${response.status})`
    try { message = (await response.json()).message || message } catch { /* empty */ }
    if (response.status === 401) {
      session.clear()
      window.dispatchEvent(new Event('auth-expired'))
    }
    throw new Error(message)
  }
  if (response.status === 204) return null
  return response.json()
}

export async function apiBlob(path, retry = true) {
  const headers = session.access() ? { Authorization: `Bearer ${session.access()}` } : {}
  const response = await fetch(withBase(path), { headers })
  if (response.status === 401 && retry && await renew()) return apiBlob(path, false)
  if (!response.ok) {
    let message = `请求失败 (${response.status})`
    try { message = (await response.json()).message || message } catch { /* empty */ }
    throw new Error(message)
  }
  return response.blob()
}

export const json = (method, body) => ({ method, body: JSON.stringify(body) })

// 本机登录过则尽量静默恢复会话：有 access 直接用，仅剩 refresh 时尝试续期
export async function restoreSession() {
  if (session.access()) return true
  return renew()
}

export function uploadFile(path, file, onProgress, retry = true, abortRef = null) {
  return new Promise((resolve, reject) => {
    const form = new FormData()
    form.append('file', file)
    const request = new XMLHttpRequest()
    if (abortRef) abortRef.current = request
    request.open('POST', withBase(path))
    request.setRequestHeader('Authorization', `Bearer ${session.access() || ''}`)
    request.upload.onprogress = event => {
      if (onProgress && event.lengthComputable) onProgress(event.loaded / event.total)
    }
    request.onload = async () => {
      // 大批量/大文件上传耗时可能超过 access token 有效期（默认 15 分钟）：
      // 遇 401 先静默续期再重传一次，避免传到一半报"登录已失效"。
      if (request.status === 401 && retry && await renew()) {
        try { resolve(await uploadFile(path, file, onProgress, false, abortRef)) } catch (error) { reject(error) }
        return
      }
      if (request.status >= 200 && request.status < 300) {
        try { resolve(JSON.parse(request.responseText)) } catch { resolve(null) }
      } else {
        if (request.status === 401) {
          session.clear()
          window.dispatchEvent(new Event('auth-expired'))
        }
        let message = `上传失败 (${request.status})`
        try { message = JSON.parse(request.responseText).message || message } catch { /* empty */ }
        reject(new Error(message))
      }
    }
    request.onerror = () => reject(new Error('上传失败，请检查网络'))
    request.onabort = () => reject(new Error('已取消'))
    request.send(form)
  })
}

export async function mediaUrl(itemId, disposition = 'inline') {
  const { ticket } = await api(`/api/files/items/${itemId}/ticket`, json('POST', {}))
  return withBase(`/api/files/items/${itemId}/content?ticket=${encodeURIComponent(ticket)}&disposition=${disposition}`)
}

// 文件管理器：ticket 换取 content 直连地址（供 <img>/<video>/下载）
export async function fsContentUrl(path, disposition = 'inline') {
  const { ticket } = await api('/api/fs/ticket', json('POST', { path }))
  return withBase(`/api/fs/content?ticket=${encodeURIComponent(ticket)}&disposition=${disposition}`)
}
export const fsThumbUrl = path => withBase(`/api/fs/thumbnail?path=${encodeURIComponent(path)}`)
export const fsPreviewUrl = path => withBase(`/api/fs/preview?path=${encodeURIComponent(path)}`)
export const fsUploadUrl = (path, conflict) => withBase(`/api/fs/upload?path=${encodeURIComponent(path || '')}`
  + (conflict && conflict !== 'rename' ? `&conflict=${encodeURIComponent(conflict)}` : ''))

// tier2 分类异步补判（360 XMP / 全景比例），list 返回后调用，失败时分类栏退化为 tier1 计数
export const fsEnrich = path => api(`/api/fs/enrich?path=${encodeURIComponent(path || '')}`)

// 相册分类（地点/相似分组）：索引由后端夜间作业建立，查询按当前用户可见性过滤
export const fsAlbumPlaces = () => api('/api/fs/album/places')
export const fsAlbumSimilar = () => api('/api/fs/album/similar')
export const fsAlbumPhotosByPlace = place => api(`/api/fs/album/photos?place=${encodeURIComponent(place)}`)
export const fsAlbumPhotosByGroup = group => api(`/api/fs/album/photos?group=${encodeURIComponent(group)}`)
// 场景分类（Places365）：scene 为规范英文键，label 为后端映射的中文展示名
export const fsAlbumScenes = () => api('/api/fs/album/scenes')
export const fsAlbumPhotosByScene = scene => api(`/api/fs/album/photos?scene=${encodeURIComponent(scene)}`)
// 人物（人脸聚类）：命名/合并/纠错运营
export const fsAlbumPersons = () => api('/api/fs/album/persons')
export const fsAlbumPhotosByPerson = person => api(`/api/fs/album/photos?person=${encodeURIComponent(person)}`)
export const fsAlbumPersonRename = payload => api('/api/fs/album/person/rename', json('POST', payload))
export const fsAlbumPersonMerge = payload => api('/api/fs/album/person/merge', json('POST', payload))
export const fsAlbumFaceReassign = payload => api('/api/fs/album/face/reassign', json('POST', payload))
export const fsAlbumStatus = () => api('/api/fs/album/status')

// 证件分类（人工标注样本 + 夜间线性探针预测）
export const fsAlbumDocuments = () => api('/api/fs/album/documents')
export const fsAlbumPhotosByDoc = doc => api(`/api/fs/album/photos?doc=${encodeURIComponent(doc)}`)
export const fsAlbumDocTypes = () => api('/api/fs/album/doc/types')
export const fsAlbumDocLabel = payload => api('/api/fs/album/doc/label', json('POST', payload))
// 地点运营：「其他地点」按目录归集 + 人工批量指定地点（rels 或 dir 二选一，manual 来源重索引不覆盖）
export const fsAlbumUnplaced = () => api('/api/fs/album/unplaced')
export const fsAlbumAssignPlace = payload => api('/api/fs/album/place', json('POST', payload))

// 批量下载：选中文件列表换一次性打包票据，再取 zip 直连地址（供系统浏览器下载）
export async function fsZipUrl(paths) {
  const { ticket } = await api('/api/fs/zip-ticket', json('POST', { paths }))
  return withBase(`/api/fs/zip?ticket=${encodeURIComponent(ticket)}`)
}

// 长按操作/批量管理：显示别名（不改磁盘真实名）、移动、删除入回收站、回收站管理
export const fsAlias = (path, alias) => api('/api/fs/alias', json('POST', { path, alias }))
export const fsMove = (paths, target) => api('/api/fs/move', json('POST', { paths, target }))
export const fsDelete = paths => api('/api/fs/delete', json('POST', { paths }))
export const fsTrash = () => api('/api/fs/trash')
export const fsTrashRestore = id => api('/api/fs/trash/restore', json('POST', { id }))
export const fsTrashPurge = id => api('/api/fs/trash/purge', json('POST', { id }))
export const fsTrashEmpty = () => api('/api/fs/trash/empty', json('POST', {}))

// 下载：壳 versionCode>=4 的 WebView 装了 DownloadListener，location.href 会被接管为系统下载任务；
// 旧壳退回调起系统浏览器；纯浏览器优先 fetch+blob 本地落盘（见 openExternalDownload 内注释）
export const SHELL_WITH_DOWNLOAD_LISTENER = 4
// 纯浏览器 blob 下载上限：超过则退回直导航（blob 全量进内存，超大文件不适用）
const BLOB_DOWNLOAD_MAX = 100 * 1024 * 1024

let shellCodePromise
export function nativeShellCode() {
  if (!shellCodePromise) {
    shellCodePromise = (async () => {
      // 壳跳远程页后桥接失效，Capacitor 读不到；UA 里的 SmartHomeBuild/N 标记是无桥环境唯一可靠判据
      const byUa = Number((navigator.userAgent || '').match(/SmartHomeBuild\/(\d+)/)?.[1] || 0)
      if (byUa) return byUa
      try {
        if (!window.Capacitor?.isNativePlatform?.()) return 0
        const { App } = await import('@capacitor/app')
        // Capacitor 的 App.getInfo 返回 build=versionCode（没有 versionCode 字段）
        return Number((await App.getInfo()).build || 0)
      } catch { return 0 }
    })()
  }
  return shellCodePromise
}

// 纯浏览器环境判定（无壳无桥）：浏览器的"多次自动下载"拦截会吞掉第二个起的程序化下载，
// 多文件必须合并为单次下载（zip）；壳环境走 DownloadManager 队列可逐个下载
export async function isPlainBrowser() {
  if (window.Capacitor?.isNativePlatform?.()) return false
  if (/wv/.test(navigator.userAgent || '')) return false
  return (await nativeShellCode()) === 0
}

export async function openExternalDownload(url, { name = '', size = 0 } = {}) {
  const abs = new URL(url, document.baseURI).href
  const shellCode = await nativeShellCode()
  if (shellCode >= SHELL_WITH_DOWNLOAD_LISTENER) {
    diag(`dl:webview-listener shell=${shellCode}`)
    // 壳的 DownloadListener 会接管为系统下载任务，WebView 不会跳走（无桥环境同样生效，监听在原生侧）
    window.location.href = abs
    return
  }
  if (window.Capacitor?.isNativePlatform?.()) {
    const { Browser } = await import('@capacitor/browser')
    // Custom Tab 不解析相对路径（withBase 只拼基路径），必须补成绝对地址再调起，否则静默失败
    // 桥接挂死时 Browser.open 会永久 pending（表现为“没反应”），加 5s 超时竞态让它报错可见
    diag(`dl:browser-open shell=${shellCode}`)
    const started = Date.now()
    try {
      await Promise.race([
        Browser.open({ url: abs }),
        new Promise((resolve, reject) => setTimeout(
          () => reject(new Error('调起系统浏览器超时（桥接无响应）')), 5000))
      ])
      diag(`dl:browser-open-ok ${Date.now() - started}ms`)
    } catch (error) {
      diag(`dl:browser-open-err ${Date.now() - started}ms ${error.message}`)
      throw error
    }
    return
  }
  // 无桥旧壳（<4，无 DownloadListener）：intent 协议 URL 交给壳的 WebViewClient 转系统浏览器下载
  if (/wv/.test(navigator.userAgent || '')) {
    const proto = abs.split(':')[0]
    const intentUrl = `intent://${abs.slice(proto.length + 3)}#Intent;scheme=${proto};action=android.intent.action.VIEW;end`
    diag(`dl:intent-handoff shell=${shellCode}`)
    window.location.href = intentUrl
    return
  }
  // 纯浏览器：UC 等国产浏览器会把 attachment 导航劫持给自带下载器/云端加速，云端回源不了
  // IPv6 字面量直连地址，表现为永远停在"下载开始"页（pcap 实证：导航请求发出几十毫秒即被浏览器
  // FIN+RST，其下载器再未向源站发起任何请求）。改走 fetch+blob：请求走页面自身连接（与预览同路，
  // 已证可达），拿到本地 blob 后用 <a download> 落盘，云端无从劫持；超大文件退回直导航。
  if (!size || size <= BLOB_DOWNLOAD_MAX) {
    const started = Date.now()
    try {
      diag(`dl:blob-start ${size || '?'}`)
      const response = await fetch(abs)
      if (!response.ok) throw new Error(`下载失败 (${response.status})`)
      const blob = await response.blob()
      const objectUrl = URL.createObjectURL(blob)
      const anchor = document.createElement('a')
      anchor.href = objectUrl
      anchor.download = name || ''
      document.body.appendChild(anchor)
      anchor.click()
      anchor.remove()
      window.setTimeout(() => URL.revokeObjectURL(objectUrl), 60000)
      diag(`dl:blob-ok ${blob.size}B ${Date.now() - started}ms`)
      return
    } catch (error) {
      diag(`dl:blob-err ${error.message}`)
      // blob 失败退回直导航（老路径，聊胜于无）
    }
  } else {
    diag(`dl:nav-big ${size}`)
  }
  window.location.href = abs
}

// 入口配置下发（公共端点、免鉴权）：写死绝对路径在 Funnel /app/ 子路径下会 404，必须走 withBase
export async function publicIngress() {
  const response = await fetch(withBase('/api/public/ingress'), { cache: 'no-store' })
  if (!response.ok) throw new Error(`入口配置读取失败 (${response.status})`)
  return response.json()
}

// 更新清单与 APK 安装包：由网关同源挂载在 /download/，局域网与外网 /app/ 子路径均可直达
export const updateMetaUrl = () => withBase('/download/version.json')
export const apkDownloadUrl = () => withBase('/download/SmartHome.apk')

export function connectEvents(onEvent) {
  // 带自动重连的实时连接：手机 WiFi 闪断/切后台导致 socket 断开时按指数退避自动重建，
  // 避免一次瞬时断网就把实时推送永久打死（表现为"跟服务器断联"）。
  let stopped = false
  let current = null
  let timer = null
  let delay = 1000
  function open() {
    if (stopped) return
    const protocol = location.protocol === 'https:' ? 'wss:' : 'ws:'
    const socket = new WebSocket(`${protocol}//${location.host}${withBase('/ws/devices')}?access_token=${encodeURIComponent(session.access() || '')}`)
    current = socket
    socket.onmessage = event => {
      try { onEvent(JSON.parse(event.data)) } catch { /* ignore malformed event */ }
    }
    socket.onopen = () => { delay = 1000 }
    socket.onclose = () => {
      if (stopped) return
      timer = setTimeout(open, delay)
      delay = Math.min(delay * 2, 15000)
    }
    socket.onerror = () => { try { socket.close() } catch { /* ignore */ } }
  }
  open()
  return {
    close() {
      stopped = true
      if (timer) clearTimeout(timer)
      if (current) { current.onclose = null; try { current.close() } catch { /* ignore */ } }
    }
  }
}
