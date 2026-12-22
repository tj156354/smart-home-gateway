import React, { useEffect, useState } from 'react'
import { Button, Dialog, Input, Popup, Toast } from 'antd-mobile'
import { App } from '@capacitor/app'
import { apkDownloadUrl, nativeShellCode, openExternalDownload, publicIngress, updateMetaUrl } from '../api'
import { clearDiag, diag, readDiag } from '../diag'
import { currentEntry, fetchLatestEntry } from '../webupdate'

const SERVER_KEY = 'smart_home_server_url'
const INGRESS_KEY = 'smart_home_ingress_cache'

function normalize(url) {
  let value = (url || '').trim()
  if (!value) return ''
  if (!/^https?:\/\//i.test(value)) value = 'http://' + value
  if (!value.endsWith('/')) value += '/'
  return value
}

function readIngressCache() {
  try { return JSON.parse(localStorage.getItem(INGRESS_KEY)) || {} } catch { return {} }
}

export default function SettingsPopup({ visible, onClose, onLogout }) {
  const [custom, setCustom] = useState(() => localStorage.getItem(SERVER_KEY) || '')
  const [shellVer, setShellVer] = useState('')
  const [diagText, setDiagText] = useState('')
  const [checking, setChecking] = useState(false)
  const [entries, setEntries] = useState(readIngressCache)
  const current = `${location.origin}${new URL(document.baseURI).pathname}`

  // 入口地址全部由服务端运行时下发（域名/内网 IP 轮换后无需重发网页包），上次结果缓存兜底
  useEffect(() => {
    let alive = true
    publicIngress().then(c => {
      if (!alive || !c) return
      const next = {
        lan: normalize(c.lanUrl),
        direct: normalize(c.directUrl),
        funnel: normalize(c.funnelBase ? c.funnelBase.replace(/\/$/, '') + (c.funnelPrefix || '/app') : '')
      }
      setEntries(next)
      try { localStorage.setItem(INGRESS_KEY, JSON.stringify(next)) } catch { /* 隐私模式下可能写不进去 */ }
    }).catch(() => {})
    return () => { alive = false }
  }, [])

  // 打开弹窗时读 APK 壳版本与诊断记录：UA 的 SmartHomeBuild/N 标记优先（远程页桥接必死，
  // 且 build 8 起 isNativePlatform() 在远程页恒真、App.getInfo 必败，不能当判据）；仅无 UA 标记
  // 且桥接在（本地探测页类场景）才走 Capacitor
  useEffect(() => {
    if (!visible) return undefined
    setDiagText(readDiag())
    const byUa = (navigator.userAgent || '').match(/SmartHomeBuild\/(\d+)/)?.[1]
    if (byUa) {
      setShellVer(`build ${byUa}（无桥 WebView 壳，UA 标记）`)
      return undefined
    }
    if (window.Capacitor?.isNativePlatform?.()) {
      let alive = true
      App.getInfo().then(info => { if (alive) setShellVer(`${info.version}（build ${info.build}）`) }).catch(() => { if (alive) setShellVer('未知') })
      return () => { alive = false }
    }
    setShellVer('无（浏览器环境）')
    return undefined
  }, [visible])

  // 手动检查更新：网页包发现新代际当场 reload；壳落后则弹窗引导下载（下载分支由 openExternalDownload 统一处理）
  async function checkUpdate() {
    if (checking) return
    setChecking(true)
    const notes = []
    try {
      const latest = await fetchLatestEntry()
      const now = currentEntry()
      if (latest && now && latest !== now) {
        diag(`manualupd:web ${now} -> ${latest}`)
        Toast.show('网页包有新版本，正在切换…')
        window.location.reload()
        return
      }
      notes.push('网页包已最新')
    } catch { notes.push('网页包检查失败') }
    try {
      const inShell = !!window.Capacitor?.isNativePlatform?.() || /wv/.test(navigator.userAgent || '')
      if (!inShell) notes.push('浏览器环境无需壳更新')
      else {
        const shellCode = await nativeShellCode()
        const resp = await fetch(updateMetaUrl(), { cache: 'no-store' })
        if (!resp.ok) notes.push(`壳版本读取失败(${resp.status})`)
        else {
          const meta = await resp.json()
          if (Number(meta.versionCode) > shellCode) {
            diag(`manualupd:apk shell=${shellCode} meta=${meta.versionCode}`)
            const go = await Dialog.confirm({
              title: `发现新壳版本 ${meta.versionName || ''}`,
              content: meta.notes || '下载完成后在通知栏点安装包完成更新。',
              confirmText: '立即下载',
              cancelText: '稍后再说'
            })
            if (go) await openExternalDownload(apkDownloadUrl(), { name: 'SmartHome.apk' })
          } else notes.push(`壳已最新(build ${shellCode})`)
        }
      }
    } catch { notes.push('壳检查失败') }
    setChecking(false)
    setDiagText(readDiag())
    Toast.show({ content: notes.join('；'), position: 'bottom', duration: 3500 })
  }

  function legacyCopy(text) {
    const ta = document.createElement('textarea')
    ta.value = text
    ta.style.position = 'fixed'
    ta.style.opacity = '0'
    document.body.appendChild(ta)
    ta.select()
    let ok = false
    try { ok = document.execCommand('copy') } catch { ok = false }
    ta.remove()
    return ok
  }

  function copyDiag() {
    const text = readDiag()
    if (!text) { Toast.show('暂无记录可复制'); return }
    const done = () => Toast.show('已复制，可粘贴到反馈消息里')
    const fail = () => Toast.show('复制失败，请长按记录全选复制')
    if (navigator.clipboard?.writeText) {
      navigator.clipboard.writeText(text).then(done).catch(() => (legacyCopy(text) ? done() : fail()))
    } else if (legacyCopy(text)) done()
    else fail()
  }

  async function switchTo(url, remember) {
    const target = normalize(url)
    if (!target) { Toast.show('请先输入地址'); return }
    // 换地址会把整个 APP 搬走：不在该网络里就会打不开且回不来，必须先说清再跳
    if (!target.startsWith(location.origin)) {
      const ok = await Dialog.confirm({
        title: '切换服务器地址？',
        content: `整个 APP 会改从 ${target} 打开。若手机当前不在该地址所在的网络（例如在外面点「家里局域网」），页面会打不开，也不会自动切回，需要手动改地址或换回原入口。`,
        confirmText: '仍要切换',
      })
      if (!ok) return
    }
    if (remember) localStorage.setItem(SERVER_KEY, target)
    location.href = target
  }

  return <Popup visible={visible} onMaskClick={onClose} bodyClassName="settings-popup">
    <div className="settings-body">
      <h3>设置</h3>
      <div className="settings-section">
        <span className="settings-label">当前连接</span>
        <p className="settings-value">{current}</p>
      </div>
      <div className="settings-section">
        <span className="settings-label">版本信息（核对手机是否拉到新包）</span>
        <p className="settings-value">网页包构建时间：{__WEB_BUILD__}</p>
        <p className="settings-value">运行环境：{/SmartHomeBuild\/\d+/.test(navigator.userAgent || '') ? 'APP 内打开（手机功能暂未接通）' : window.Capacitor?.isNativePlatform?.() ? 'APP 内打开（手机功能已接通）' : '浏览器'}</p>
        <p className="settings-value">APP 壳版本：{shellVer || '读取中…'}</p>
      </div>
      <div className="settings-section">
        <Button block color="primary" loading={checking} onClick={checkUpdate}>检查更新（网页包 + APP 壳）</Button>
        <p className="settings-tip">网页包发现新版当场切换；APP 壳落后会弹下载（旧壳自动转交系统浏览器下载，装完重开 APP 生效）。</p>
      </div>
      <div className="settings-section">
        <span className="settings-label">服务器地址（下载来源）</span>
        <div className="settings-row">
          {entries.lan && <Button size="small" onClick={() => switchTo(entries.lan, false)}>家里局域网</Button>}
          {entries.direct && <Button size="small" onClick={() => switchTo(entries.direct, false)}>固定域名外网</Button>}
          {entries.funnel && <Button size="small" onClick={() => switchTo(entries.funnel, false)}>Tailscale 外网</Button>}
        </div>
        <div className="settings-row">
          <Input placeholder="自定义地址，如 192.168.1.10:8090" value={custom} onChange={setCustom} />
          <Button size="small" color="primary" onClick={() => switchTo(custom, true)}>切换并记住</Button>
        </div>
        {!(entries.lan || entries.direct || entries.funnel)
          && <p className="settings-tip">入口地址由服务器下发，暂时读取失败，请用上方自定义地址。</p>}
        <p className="settings-tip">切换后整个 APP 将从新地址打开，文件下载也来自该地址；下载经系统浏览器完成，文件保存在手机“下载/Download”目录。</p>
      </div>
      <div className="settings-section">
        <span className="settings-label">诊断记录（出问题时就这一屏截图回传）</span>
        <pre className="settings-diag">{diagText || '暂无记录'}</pre>
        <div className="settings-row">
          <Button size="small" onClick={() => setDiagText(readDiag())}>刷新</Button>
          <Button size="small" color="primary" onClick={copyDiag}>复制</Button>
          <Button size="small" onClick={() => { clearDiag(); setDiagText('') }}>清空</Button>
        </div>
      </div>
      <div className="settings-section">
        <Button block color="danger" fill="outline" onClick={onLogout}>登出当前账号</Button>
      </div>
      <div className="settings-section">
        <Button block onClick={onClose}>关闭</Button>
      </div>
    </div>
  </Popup>
}
