// 入口双向兜底，配置由 /api/public/ingress 运行时下发，服务端可改，无需重发 APK。
// 1) 页面加载于直连域名时：同源 /api/ 连续 3 次失败回跳 Funnel 入口。
// 2) 页面加载于 Funnel 域名时：服务端报 directHealthy 且直连域名探活可达，
//    自动迁回直连（反向自愈），避免局域网/直连恢复后仍驻留慢中继。
let fails = 0
let cfg = null

function jumpBack(base, prefix) {
  const target = base.replace(/\/$/, '') + prefix + location.pathname + location.search
  if (location.href !== target) location.replace(target)
}

// Funnel 源 pathname 带 /app 前缀，直连源服务在根路径，回跳必须剥掉前缀
function jumpToDirect(directUrl) {
  const target = directUrl.replace(/\/$/, '') + location.pathname.replace(/^\/app/, '') + location.search
  if (location.href !== target) location.replace(target)
}

function probeDirect() {
  fetch('/api/public/ingress', { cache: 'no-store' })
    .then(r => (r.ok ? r.json() : null))
    .then(latest => {
      if (!latest || !latest.directHealthy || !latest.directUrl) return
      // no-cors 得 opaque 响应：读不到内容但 resolve 即网络可达，无需改服务端 CORS
      return fetch(latest.directUrl.replace(/\/$/, '') + '/api/public/ingress', { mode: 'no-cors', cache: 'no-store' })
        .then(() => jumpToDirect(latest.directUrl))
        .catch(() => {})
    })
    .catch(() => {})
}

fetch('/api/public/ingress', { cache: 'no-store' })
  .then(r => (r.ok ? r.json() : null))
  .then(c => {
    if (!c || !c.directUrl || !c.funnelBase) return
    let directHost
    let funnelHost
    try {
      directHost = new URL(c.directUrl).hostname
      funnelHost = new URL(c.funnelBase).hostname
    } catch (e) {
      return
    }
    if (location.hostname === directHost) {
      cfg = c
      const raw = window.fetch.bind(window)
      window.fetch = function (input, init) {
        const url = typeof input === 'string' ? input : (input && input.url) || ''
        const sameOriginApi = (url.startsWith('/') || url.startsWith(location.origin)) && url.includes('/api/')
        const p = raw(input, init)
        if (!sameOriginApi) return p
        return p.then(
          res => {
            fails = 0
            return res
          },
          err => {
            fails += 1
            if (fails >= 3 && cfg) jumpBack(cfg.funnelBase, cfg.funnelPrefix || '/app')
            throw err
          }
        )
      }
    } else if (location.hostname === funnelHost) {
      setInterval(probeDirect, 60000)
      document.addEventListener('visibilitychange', () => {
        if (!document.hidden) probeDirect()
      })
      window.addEventListener('online', probeDirect)
    }
  })
  .catch(() => {})
