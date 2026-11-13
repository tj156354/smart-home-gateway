// 入口双向兜底：页面加载于直连域名时，若同源 /api/ 连续 3 次失败则回跳 Funnel 入口。
// 配置由 /api/public/ingress 运行时下发，服务端可改，无需重发 APK。
let fails = 0
let cfg = null

function jumpBack(base, prefix) {
  const target = base.replace(/\/$/, '') + prefix + location.pathname + location.search
  if (location.href !== target) location.replace(target)
}

fetch('/api/public/ingress', { cache: 'no-store' })
  .then(r => (r.ok ? r.json() : null))
  .then(c => {
    if (!c || !c.directUrl || !c.funnelBase) return
    let directHost
    try {
      directHost = new URL(c.directUrl).hostname
    } catch (e) {
      return
    }
    if (location.hostname !== directHost) return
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
  })
  .catch(() => {})
