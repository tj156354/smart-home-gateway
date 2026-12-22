import React, { createContext, Suspense, useEffect, useMemo, useRef, useState } from 'react'
import { Button, Dialog, DotLoading, NavBar, SafeArea, Toast } from 'antd-mobile'
import { AppOutline, PictureOutline, SetOutline, UnorderedListOutline, UserOutline } from 'antd-mobile-icons'
import { api, apkDownloadUrl, json, nativeShellCode, openExternalDownload, rememberUser, restoreSession, session, updateMetaUrl } from './api'
import { createBackGuard } from './backguard'
import { diag } from './diag'
import { currentEntry, fetchLatestEntry } from './webupdate'
import LoginPage from './pages/LoginPage'
import SettingsPopup from './pages/SettingsPopup'

// 登录后的大页面按需懒加载：首屏（未登录时的登录页）不再打包这些页面代码，
// 显著减小外网经慢速穿透首次加载的体积，进入某页时才拉取对应分包。
const HomePage = React.lazy(() => import('./pages/HomePage'))
const DevicesPage = React.lazy(() => import('./pages/DevicesPage'))
const AutomationsPage = React.lazy(() => import('./pages/AutomationsPage'))
const FilesPage = React.lazy(() => import('./pages/FilesPage'))
const AdminPage = React.lazy(() => import('./pages/AdminPage'))

export const AppContext = createContext(null)

// 每次 APP 进程生命周期内更新弹窗只问一次，避免回前台重复检查时反复打扰
let updatePrompted = false
// 构建时间戳只给主账号看一次：家人不需要这串代号，排查旧包时主账号仍能一眼核对
let buildToastShown = false

const pages = [
  { key: 'home', title: '首页', icon: <AppOutline /> },
  { key: 'devices', title: '设备', icon: <UnorderedListOutline /> },
  { key: 'automation', title: '自动化', icon: <SetOutline /> },
  { key: 'files', title: '文件', icon: <PictureOutline /> },
  { key: 'admin', title: '管理', icon: <UserOutline /> }
]

export default function App() {
  const [loading, setLoading] = useState(true)
  const [bootError, setBootError] = useState(null)
  const [requiresSetup, setRequiresSetup] = useState(false)
  const [user, setUser] = useState(null)
  const [permissions, setPermissions] = useState({ elevated: false, pages: {} })
  const [active, setActive] = useState('home')
  const [adminTab, setAdminTab] = useState(null)
  const [settingsOpen, setSettingsOpen] = useState(false)
  const [online, setOnline] = useState(navigator.onLine)
  const [theme, setTheme] = useState(() => localStorage.getItem('smart_home_theme')
    || (window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light'))
  const tabStackRef = useRef([])
  const settingsOpenRef = useRef(false)
  const lastBackTsRef = useRef(0)
  const guardRef = useRef(null)

  async function loadSession() {
    setLoading(true)
    setBootError(null)
    try {
      const status = await api('/api/auth/status')
      setRequiresSetup(status.requiresSetup)
      if (await restoreSession()) {
        const [me, mine] = await Promise.all([api('/api/auth/me'), api('/api/permissions/mine')])
        setUser(me)
        setPermissions(mine)
      }
    } catch (error) {
      // 401 已由 api() 统一清会话并广播 auth-expired；其余失败（主机未开机/502/断网）必须保留令牌，
      // 否则在关机时段打开一次 App 就把刷新令牌清了，下次开机还得重新登录
      setBootError(error.message || '连接不上家庭网关')
    } finally {
      setLoading(false)
    }
  }

  useEffect(() => {
    if (user?.role !== 'MASTER' || buildToastShown) return
    buildToastShown = true
    Toast.show({ content: `网页包 ${__WEB_BUILD__}`, position: 'bottom', duration: 2500 })
  }, [user])

  useEffect(() => {
    loadSession()
    const updateOnline = () => setOnline(navigator.onLine)
    const expired = () => setUser(null)
    window.addEventListener('online', updateOnline)
    window.addEventListener('offline', updateOnline)
    window.addEventListener('auth-expired', expired)
    return () => {
      window.removeEventListener('online', updateOnline)
      window.removeEventListener('offline', updateOnline)
      window.removeEventListener('auth-expired', expired)
    }
  }, [])

  useEffect(() => {
    document.documentElement.dataset.theme = theme
    localStorage.setItem('smart_home_theme', theme)
  }, [theme])

  useEffect(() => {
    checkAppUpdate()
  }, [])

  // 网页包自刷新：APP 未划掉时 WebView 把旧页面常驻内存，回前台不会重拉 index.html，
  // 服务器部署的新包永远不生效（表现为“功能没修复/手势只生效一次”）。
  // 挂载时与每次回前台拉 index.html（no-store）比对入口 chunk 文件名，变了就原地 reload 换新包。
  useEffect(() => {
    let lastCheck = 0
    async function refreshWebIfStale() {
      if (Date.now() - lastCheck < 30000) return
      lastCheck = Date.now()
      try {
        const current = currentEntry()
        const latest = await fetchLatestEntry()
        if (latest && current && latest !== current) window.location.reload()
      } catch { /* 网络抖动不影响使用，跳过本次检查 */ }
    }
    refreshWebIfStale()
    // 兜底轮询：部分 WebView 回前台不触发 visibilitychange/pageshow（温启动续跑旧包），
    // 驻留前台期间每 5 分钟主动核一次代际，部署新包后最迟 5 分钟自动换上
    const timer = window.setInterval(refreshWebIfStale, 5 * 60 * 1000)
    const onVisible = () => {
      if (document.visibilityState !== 'visible') return
      refreshWebIfStale()
      // 回前台也复查壳更新：启动那一次若网络未就绪/用户没注意，这里补弹
      checkAppUpdate()
    }
    document.addEventListener('visibilitychange', onVisible)
    window.addEventListener('pageshow', onVisible)
    return () => {
      window.clearInterval(timer)
      document.removeEventListener('visibilitychange', onVisible)
      window.removeEventListener('pageshow', onVisible)
    }
  }, [])

  // 打开 APP 即检查壳版本：服务器 version.json 声明最新版，落后则弹窗引导下载
  async function checkAppUpdate() {
    if (updatePrompted) return
    try {
      // 壳版本只能靠 UA 的 SmartHomeBuild/N 标记：远程页无 capacitor.js  native 连线，
      // App.getInfo 必败；且 build 8 起 androidBridge 被注入所有源、isNativePlatform()
      // 在远程页恒真，不能再拿它当"桥接可用/在壳内"的判据（曾致每次开 APP 都弹更新）
      const shellCode = await nativeShellCode()
      if (!shellCode) return // 纯浏览器无壳可更新
      const response = await fetch(updateMetaUrl(), { cache: 'no-store' })
      if (!response.ok) { diag(`upd:http-${response.status}`); return }
      const meta = await response.json()
      const behind = Number(meta.versionCode) > Number(shellCode)
      diag(`upd:shell=${shellCode} meta=${meta.versionCode} behind=${behind}`)
      if (!behind) return
      updatePrompted = true
      const go = await Dialog.confirm({
        title: `发现新版本 ${meta.versionName || ''}`,
        content: meta.notes || '修复问题并优化体验，建议立即更新。',
        confirmText: '下载更新',
        cancelText: '稍后再说'
      })
      if (go) await openExternalDownload(apkDownloadUrl(), { name: 'SmartHome.apk' })
    } catch (error) { diag(`upd:err:${error?.message}`) }
  }

  function signedIn(auth) {
    session.save(auth)
    rememberUser(auth.user?.username)
    setUser(auth.user)
    api('/api/permissions/mine').then(setPermissions).catch(() => {})
  }

  async function logout() {
    try { await api('/api/auth/logout', json('POST', { refreshToken: session.refresh() })) } catch { /* local logout */ }
    session.clear()
    setUser(null)
  }

  function navigate(page, tab) {
    if (page !== active) tabStackRef.current = [...tabStackRef.current.slice(-9), active]
    setAdminTab(page === 'admin' ? tab || null : null)
    setActive(page)
  }

  // 返回键优先级链：设置弹窗 → 各页弹层/预览/文件夹层级（app-back 事件）→ 上一个底部页签 → 退 APP。
  // 历史跑道的铺设法/补铺/校准全部在 backguard.js 内（重写版：补铺移出 popstate 回调 + 每秒巡检校准，
  // 修旧版“只返回一级，再划无反应”的断链）；这里只声明“返回一级”的业务语义。
  useEffect(() => {
    settingsOpenRef.current = settingsOpen
  }, [settingsOpen])

  useEffect(() => {
    function popTab() {
      const stack = tabStackRef.current
      if (!stack.length) return false
      tabStackRef.current = stack.slice(0, -1)
      setAdminTab(null)
      setActive(stack[stack.length - 1])
      return true
    }
    // 返回值约定：'stay'=留在应用内（backguard 补铺跑道）；'leave'=放行退出（不再补铺）
    // source='native' 表示 build 6 壳 onBackPressed 直接调入，退出确认后返回 leave 由壳 finish
    function exitApp(source) {
      // 两段式退出：到底后第一次右滑/返回只提示，2 秒内第二次才真正退到系统页面，
      // 统一覆盖系统侧滑、页内手势与硬件返回键，避免误触直接退出。
      if (Date.now() - lastBackTsRef.current >= 2000) {
        lastBackTsRef.current = Date.now()
        Toast.show('再右滑一次退出应用')
        diag('exit:first-toast')
        return 'stay'
      }
      lastBackTsRef.current = 0
      // build 6 壳原生接管返回键：退出确认完成，返回 leave 由壳侧 finish
      if (source === 'native') {
        diag('exit:native-leave')
        return 'leave'
      }
      if (window.Capacitor?.isNativePlatform?.()) {
        diag('exit:native-exitApp')
        import('@capacitor/app').then(({ App }) => App.exitApp()).catch(() => {})
        return 'leave'
      }
      // 无桥 WebView 壳（远程域拿不到 Capacitor 桥）无法从 JS 关闭 Activity，提示手动划掉
      if (/wv/.test(navigator.userAgent || '')) {
        diag('exit:wv-tip')
        Toast.show('请从系统最近任务中划掉应用完成退出')
        return 'stay'
      }
      // 普通浏览器：一次性跨过整条跑道回落到应用前一条历史（即系统页面），
      // 单条 back 只会落到下一条 guard 而无法真正退出。
      diag('exit:hist-go')
      window.history.go(-(guardRef.current?.exitDepth() || 1))
      return 'leave'
    }
    function runBackChain(source) {
      diag('chain:enter')
      if (settingsOpenRef.current) { setSettingsOpen(false); diag('chain:settings'); return 'stay' }
      const event = new CustomEvent('app-back', { cancelable: true })
      window.dispatchEvent(event)
      if (event.defaultPrevented) { diag('chain:appback'); return 'stay' }
      if (popTab()) { diag('chain:poptab'); return 'stay' }
      const result = exitApp(source)
      diag(`chain:exit:${result}`)
      return result
    }
    // build 6 壳原生返回入口：壳 onBackPressed 直接 evaluateJavascript 调本函数，与页内侧滑
    // 同一条纯 JS 返回链，不再走“WebView.goBack→popstate”异步链（该链在部分手势环境会被
    // 系统静默吞掉，表现为侧滑间歇性无反应）。旧壳（build ≤5）不调本入口、仍走 history 跑道，两路并存。
    window.__shellBack = () => {
      diag('shell-back')
      try {
        return runBackChain('native')
      } catch (error) {
        diag(`shell:err:${error?.message}`)
        return 'stay'
      }
    }
    guardRef.current = createBackGuard(runBackChain)
    let remove
    if (window.Capacitor?.isNativePlatform?.()) {
      import('@capacitor/app')
        .then(({ App }) => App.addListener('backButton', () => { diag('bb:fire'); runBackChain() })
          .then(handler => { remove = () => handler.remove(); diag('bb:listener-ok') })
          .catch(error => diag(`bb:listener-err:${error?.message}`)))
        .catch(error => diag(`bb:import-err:${error?.message}`))
    }
    return () => {
      guardRef.current?.destroy()
      guardRef.current = null
      window.__shellBack = undefined
      if (remove) remove()
    }
  }, [])

  const visiblePages = useMemo(() => pages.filter(page => {
    if (page.key === 'home' || page.key === 'devices' || page.key === 'files') return true
    if (page.key === 'admin') return user?.role === 'MASTER'
    return permissions.elevated || permissions.pages?.[page.key] === true
  }), [permissions, user])

  if (loading) return <div className="center-screen"><DotLoading color="primary" /> 正在连接家庭网关</div>
  if (bootError && !user) return <div className="center-screen boot-error">
    <strong>连不上家庭网关</strong>
    <p className="settings-tip">主机可能没开机，或当前网络不通。登录状态已保留，开机后点重试即可，不用重新登录。</p>
    <Button color="primary" size="small" onClick={loadSession}>重试</Button>
  </div>
  if (!user) return <LoginPage setup={requiresSetup} onSuccess={signedIn} />

  const value = { user, permissions, online, theme, logout }
  return <AppContext.Provider value={value}>
    <div className="app-shell">
      {!online && <div className="offline-banner">网络已断开，当前显示可能是缓存内容，控制不会伪装成功</div>}
      <header className="topbar">
        <NavBar back={null}>{visiblePages.find(item => item.key === active)?.title || '我的智能家'}</NavBar>
        <div className="topbar-actions">
          <Button size="mini" fill="none" onClick={() => setSettingsOpen(true)}>设置</Button>
          <Button size="mini" fill="none" onClick={() => setTheme(theme === 'dark' ? 'light' : 'dark')}>
            {theme === 'dark' ? '浅色' : '深色'}
          </Button>
          <Button size="mini" fill="none" onClick={() => logout().catch(error => Toast.show(error.message))}>退出</Button>
        </div>
      </header>
      <main className="page-content">
        <Suspense fallback={<div className="center-screen"><DotLoading color="primary" /></div>}>
          {active === 'home' && <HomePage onNavigate={navigate} />}
          {active === 'devices' && <DevicesPage />}
          {active === 'automation' && <AutomationsPage />}
          {active === 'files' && <FilesPage />}
          {active === 'admin' && <AdminPage initialTab={adminTab} />}
        </Suspense>
      </main>
      <nav className="bottom-nav">
        {visiblePages.map(page => <button key={page.key} className={active === page.key ? 'active' : ''}
          onClick={() => navigate(page.key)}>{page.icon}<span>{page.title}</span></button>)}
      </nav>
      <SafeArea position="bottom" />
      <SettingsPopup visible={settingsOpen} onClose={() => setSettingsOpen(false)}
        onLogout={() => { setSettingsOpen(false); logout().catch(error => Toast.show(error.message)) }} />
    </div>
  </AppContext.Provider>
}
