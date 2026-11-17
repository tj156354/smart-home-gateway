import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { Button, Switch, Toast } from 'antd-mobile'
import { api } from '../api'

const HISTORY_MAX = 48
const INTERVALS = [3, 5, 10, 30]

function readPref(key, fallback) {
  try { const v = localStorage.getItem(key); return v == null ? fallback : v } catch { return fallback }
}
function writePref(key, value) {
  try { localStorage.setItem(key, value) } catch { /* 隐私模式忽略 */ }
}

function formatGB(bytes) {
  if (!bytes) return '0 GB'
  return `${(bytes / 1024 / 1024 / 1024).toFixed(1)} GB`
}
function formatUptime(seconds) {
  if (seconds == null) return '-'
  const d = Math.floor(seconds / 86400)
  const h = Math.floor((seconds % 86400) / 3600)
  const m = Math.floor((seconds % 3600) / 60)
  if (d > 0) return `${d} 天 ${h} 小时`
  if (h > 0) return `${h} 小时 ${m} 分`
  return `${m} 分`
}
function usageColor(p) {
  if (p >= 90) return '#ef4444'
  if (p >= 70) return '#f59e0b'
  return null // 用各自渐变
}
// 热力学配色：低于 warn 绿、warn~hot 琥珀、≥hot 红
function thermal(t, warn, hot) {
  if (t == null) return '#94a3b8'
  if (t >= hot) return '#ef4444'
  if (t >= warn) return '#f59e0b'
  return '#10b981'
}

function CpuIcon() {
  return <svg viewBox="0 0 24 24" className="hd-ico" aria-hidden="true"><rect x="6" y="6" width="12" height="12" rx="2" /><rect x="9.5" y="9.5" width="5" height="5" rx="1" className="hd-ico-fill" /><g className="hd-ico-pin"><path d="M9 3v3M15 3v3M9 18v3M15 18v3M3 9h3M3 15h3M18 9h3M18 15h3" /></g></svg>
}
function MemIcon() {
  return <svg viewBox="0 0 24 24" className="hd-ico" aria-hidden="true"><rect x="3" y="7" width="18" height="10" rx="1.5" /><path d="M6 17v2M10 17v2M14 17v2M18 17v2" className="hd-ico-pin" /><rect x="6" y="10" width="3" height="4" className="hd-ico-fill" /><rect x="11" y="10" width="3" height="4" className="hd-ico-fill" /></svg>
}
function TempIcon() {
  return <svg viewBox="0 0 24 24" className="hd-ico" aria-hidden="true"><path d="M12 3a2 2 0 0 0-2 2v8.5a4 4 0 1 0 4 0V5a2 2 0 0 0-2-2z" /><circle cx="12" cy="17" r="2" className="hd-ico-fill" /></svg>
}
function DiskIcon() {
  return <svg viewBox="0 0 24 24" className="hd-ico" aria-hidden="true"><rect x="3" y="5" width="18" height="14" rx="2" /><circle cx="12" cy="12" r="3.5" /><circle cx="12" cy="12" r="1" className="hd-ico-fill" /></svg>
}

// 环形仪表：SVG 描边动画，中心叠加读数
function Gauge({ percent, gradient, color, size = 132, stroke = 11, label, value, sub }) {
  const r = (size - stroke) / 2
  const circ = 2 * Math.PI * r
  const p = Math.max(0, Math.min(100, percent || 0))
  const offset = circ * (1 - p / 100)
  const strokeRef = color || `url(#${gradient})`
  return <div className="hd-gauge" style={{ width: size, height: size }}>
    <svg width={size} height={size} viewBox={`0 0 ${size} ${size}`}>
      <circle cx={size / 2} cy={size / 2} r={r} fill="none" stroke="var(--hd-track)" strokeWidth={stroke} />
      <circle className="hd-gauge-arc" cx={size / 2} cy={size / 2} r={r} fill="none" stroke={strokeRef}
        strokeWidth={stroke} strokeLinecap="round" strokeDasharray={circ} strokeDashoffset={offset}
        transform={`rotate(-90 ${size / 2} ${size / 2})`} />
    </svg>
    <div className="hd-gauge-center">
      <strong style={color ? { color } : undefined}>{value}</strong>
      <span>{label}</span>
      {sub && <em>{sub}</em>}
    </div>
  </div>
}

// 迷你趋势图：归一化 viewBox，面积渐变填充
function Spark({ values, color, id, max, unit, display }) {
  if (!values || values.length < 2) return <div className="hd-spark-empty">采集趋势中…</div>
  const h = 44
  const mx = max != null ? max : Math.max(...values, 1)
  const lo = Math.min(...values, 0)
  const span = Math.max(mx - lo, 1)
  const pts = values.map((v, i) => [(i / (values.length - 1)) * 100, h - 3 - ((v - lo) / span) * (h - 8)])
  const line = pts.map(p => `${p[0].toFixed(2)},${p[1].toFixed(2)}`).join(' ')
  const area = `0,${h} ${line} 100,${h}`
  const last = values[values.length - 1]
  const shown = display ? display(last) : last
  return <div className="hd-spark">
    <svg viewBox={`0 0 100 ${h}`} preserveAspectRatio="none" className="hd-spark-svg">
      <defs><linearGradient id={id} x1="0" y1="0" x2="0" y2="1">
        <stop offset="0%" stopColor={color} stopOpacity="0.35" /><stop offset="100%" stopColor={color} stopOpacity="0" />
      </linearGradient></defs>
      <polygon points={area} fill={`url(#${id})`} />
      <polyline points={line} fill="none" stroke={color} strokeWidth="1.6" strokeLinejoin="round" strokeLinecap="round" vectorEffect="non-scaling-stroke" />
    </svg>
    <span className="hd-spark-now" style={{ color }}>{shown}{unit}</span>
  </div>
}

function TempBar({ label, celsius, unit, warn, hot, device }) {
  const color = thermal(celsius, warn, hot)
  const shown = unit === 'F' ? Math.round(celsius * 9 / 5 + 32) : celsius
  const pct = Math.max(4, Math.min(100, (celsius / (hot + 15)) * 100))
  return <div className="hd-temp-row">
    <span className="hd-temp-label">{label}{device && <em>{device}</em>}</span>
    <span className="hd-temp-track"><i style={{ width: `${pct}%`, background: color }} /></span>
    <strong style={{ color }}>{shown}°{unit}</strong>
  </div>
}

export default function HostDashboard() {
  const [data, setData] = useState(null)
  const [error, setError] = useState(null)
  const [busy, setBusy] = useState(false)
  const [updated, setUpdated] = useState(null)
  const [auto, setAuto] = useState(() => readPref('host_auto', '1') === '1')
  const [interval, setIntervalSec] = useState(() => {
    const v = parseInt(readPref('host_interval', '5'), 10)
    return INTERVALS.includes(v) ? v : 5
  })
  const [unit, setUnit] = useState(() => (readPref('host_unit', 'C') === 'F' ? 'F' : 'C'))
  const [history, setHistory] = useState([])
  const timerRef = useRef(null)
  const aliveRef = useRef(true)

  const fetchStatus = useCallback(async (manual) => {
    if (manual) setBusy(true)
    try {
      const view = await api('/api/admin/host-status')
      if (!aliveRef.current) return
      setData(view)
      setError(null)
      setUpdated(new Date())
      setHistory(old => {
        const next = [...old, {
          cpu: view.cpuUsagePercent ?? 0,
          mem: view.memory?.usedPercent ?? 0,
          temp: view.cpuTemperature?.maxCelsius ?? view.temperatureCelsius ?? 0,
        }]
        return next.length > HISTORY_MAX ? next.slice(next.length - HISTORY_MAX) : next
      })
    } catch (e) {
      if (!aliveRef.current) return
      setError(e.message)
      if (manual) Toast.show(e.message)
    } finally {
      if (aliveRef.current && manual) setBusy(false)
    }
  }, [])

  useEffect(() => {
    aliveRef.current = true
    fetchStatus(false)
    return () => { aliveRef.current = false }
  }, [fetchStatus])

  useEffect(() => {
    if (timerRef.current) clearInterval(timerRef.current)
    if (!auto) return undefined
    timerRef.current = setInterval(() => fetchStatus(false), interval * 1000)
    return () => clearInterval(timerRef.current)
  }, [auto, interval, fetchStatus])

  function changeAuto(v) { setAuto(v); writePref('host_auto', v ? '1' : '0') }
  function changeInterval(v) { setIntervalSec(v); writePref('host_interval', String(v)) }
  function changeUnit(u) { setUnit(u); writePref('host_unit', u) }

  const cpuHistory = useMemo(() => history.map(h => h.cpu), [history])
  const tempHistory = useMemo(() => history.map(h => h.temp), [history])
  const memHistory = useMemo(() => history.map(h => h.mem), [history])

  if (error && !data) {
    return <div className="hd-error">
      <p>无法读取主机指标：{error}</p>
      <Button color="primary" size="small" onClick={() => fetchStatus(true)}>重试</Button>
    </div>
  }
  if (!data) {
    return <div className="hd-loading"><span className="hd-pulse" />正在读取主机硬件指标…</div>
  }

  const mem = data.memory || { usedPercent: 0, totalBytes: 0, usedBytes: 0, availableBytes: 0 }
  const cpuTemp = data.cpuTemperature
  const headlineTemp = cpuTemp?.maxCelsius ?? data.temperatureCelsius
  const diskTemps = data.diskTemperatures || []
  const hasTemp = headlineTemp != null || diskTemps.length > 0 || data.ambientTemperatureCelsius != null
  const tempUnitSuffix = `°${unit}`
  const showTemp = t => t == null ? '-' : (unit === 'F' ? Math.round(t * 9 / 5 + 32) : t)

  return <div className="host-dashboard">
    <svg width="0" height="0" style={{ position: 'absolute' }} aria-hidden="true"><defs>
      <linearGradient id="hdCpuGrad" x1="0%" y1="0%" x2="100%" y2="100%">
        <stop offset="0%" stopColor="#4f6ef7" /><stop offset="55%" stopColor="#6d8bff" /><stop offset="100%" stopColor="#22d3ee" />
      </linearGradient>
      <linearGradient id="hdMemGrad" x1="0%" y1="0%" x2="100%" y2="100%">
        <stop offset="0%" stopColor="#8b5cf6" /><stop offset="60%" stopColor="#a855f7" /><stop offset="100%" stopColor="#ec4899" />
      </linearGradient>
    </defs></svg>
    {/* 控制区：常驻可见 */}
    <div className="hd-controls">
      <span className={`hd-live${auto ? ' on' : ''}`}><i />{auto ? `实时 · ${interval}s` : '已暂停'}</span>
      <label className="hd-ctl"><span>自动刷新</span><Switch checked={auto} onChange={changeAuto} /></label>
      <label className="hd-ctl"><span>间隔</span>
        <select value={interval} onChange={e => changeInterval(parseInt(e.target.value, 10))} disabled={!auto}>
          {INTERVALS.map(s => <option key={s} value={s}>{s}s</option>)}
        </select>
      </label>
      <div className="hd-unit" role="group" aria-label="温度单位">
        <button className={unit === 'C' ? 'active' : ''} onClick={() => changeUnit('C')} aria-pressed={unit === 'C'}>°C</button>
        <button className={unit === 'F' ? 'active' : ''} onClick={() => changeUnit('F')} aria-pressed={unit === 'F'}>°F</button>
      </div>
      <Button size="small" loading={busy} onClick={() => fetchStatus(true)} className="hd-refresh">刷新</Button>
    </div>

    {/* 健康横幅 */}
    <div className={`hd-hero${data.healthy ? '' : ' warn'}`}>
      <div className="hd-hero-main">
        <span className="hd-hero-badge">{data.healthy ? '运行良好' : '需要关注'}</span>
        <h2>J3160 家庭网关主机</h2>
        <p>{data.cpuModel || '未知处理器'} · {data.cpuCores} 核{data.cpuMhz ? ` · ${data.cpuMhz} MHz` : ''}</p>
      </div>
      <div className="hd-hero-side">
        <strong>{formatUptime(data.uptimeSeconds)}</strong>
        <span>连续运行</span>
      </div>
    </div>
    {!data.healthy && data.issues?.length > 0 && <div className="hd-issues">
      {data.issues.map(issue => <span key={issue} className="hd-issue">{issue}</span>)}
    </div>}

    {/* CPU / 内存 仪表 */}
    <div className="hd-gauges">
      <div className="hd-card hd-gauge-card">
        <header><CpuIcon /><span>处理器</span></header>
        <Gauge percent={data.cpuUsagePercent} gradient="hdCpuGrad" color={usageColor(data.cpuUsagePercent)}
          value={data.cpuUsagePercent == null ? '-' : `${data.cpuUsagePercent.toFixed(0)}%`} label="CPU 占用" />
        <div className="hd-gauge-meta">
          <span>{data.cpuCores} 核心</span>
          <span>{data.cpuMhz ? `${data.cpuMhz} MHz` : '频率未知'}</span>
        </div>
        <Spark values={cpuHistory} color="#4f6ef7" id="hdSparkCpu" max={100} unit="%" />
      </div>
      <div className="hd-card hd-gauge-card">
        <header><MemIcon /><span>内存</span></header>
        <Gauge percent={mem.usedPercent} gradient="hdMemGrad" color={usageColor(mem.usedPercent)}
          value={`${mem.usedPercent.toFixed(0)}%`} label="内存占用" />
        <div className="hd-gauge-meta">
          <span>{formatGB(mem.usedBytes)} / {formatGB(mem.totalBytes)}</span>
          <span>可用 {formatGB(mem.availableBytes)}</span>
        </div>
        <Spark values={memHistory} color="#a855f7" id="hdSparkMem" max={100} unit="%" />
      </div>
    </div>

    {/* 温度面板 */}
    <div className="hd-card">
      <header className="hd-card-head"><TempIcon /><span>温度</span>
        {headlineTemp != null && <strong className="hd-headline-temp" style={{ color: thermal(headlineTemp, 60, 75) }}>
          {showTemp(headlineTemp)}{tempUnitSuffix}<em>CPU 最高</em></strong>}
      </header>
      {!hasTemp ? <p className="hd-empty">当前容器未暴露温度传感器（coretemp/drivetemp），无法读取硬件温度。</p> : <>
        {cpuTemp?.cores?.length > 0 && <div className="hd-temp-group">
          <span className="hd-temp-group-title">CPU 核心</span>
          {cpuTemp.cores.map(core => <TempBar key={core.label} label={core.label} celsius={core.tempCelsius} unit={unit} warn={60} hot={75} />)}
        </div>}
        {diskTemps.length > 0 && <div className="hd-temp-group">
          <span className="hd-temp-group-title">硬盘</span>
          {diskTemps.map(disk => <TempBar key={(disk.device || disk.label) + disk.tempCelsius} label={disk.label}
            device={disk.device ? '系统盘' : null} celsius={disk.tempCelsius} unit={unit} warn={45} hot={55} />)}
        </div>}
        {data.ambientTemperatureCelsius != null && <div className="hd-temp-group">
          <span className="hd-temp-group-title">环境</span>
          <TempBar label="主板 acpitz" celsius={data.ambientTemperatureCelsius} unit={unit} warn={40} hot={50} />
        </div>}
        <Spark values={tempHistory} color={thermal(headlineTemp, 60, 75)} id="hdSparkTemp" unit={tempUnitSuffix} display={showTemp} />
      </>}
    </div>

    {/* 负载与运行 */}
    <div className="hd-metrics">
      <div className="hd-metric"><strong>{data.loadAverage1m == null ? '-' : data.loadAverage1m.toFixed(2)}</strong><span>负载 · 1 分钟</span></div>
      <div className="hd-metric"><strong>{data.cpuCores}</strong><span>CPU 核心数</span></div>
      <div className="hd-metric"><strong>{data.cpuMhz ?? '-'}</strong><span>实时频率 MHz</span></div>
      <div className="hd-metric"><strong>{formatUptime(data.uptimeSeconds)}</strong><span>运行时长</span></div>
    </div>

    {/* 存储空间 */}
    <div className="hd-card">
      <header className="hd-card-head"><DiskIcon /><span>存储空间</span></header>
      {(data.disks || []).map(disk => {
        const color = disk.usedPercent >= 90 ? '#ef4444' : disk.usedPercent >= 75 ? '#f59e0b' : '#4f6ef7'
        return <div key={disk.mountPoint} className="hd-disk">
          <div className="hd-disk-top">
            <div className="hd-disk-name"><strong>{disk.label}</strong><small>{disk.mountPoint}</small></div>
            <span className="hd-disk-fig">{formatGB(disk.usedBytes)} / {formatGB(disk.totalBytes)} · {disk.usedPercent}%</span>
          </div>
          <span className="hd-disk-track"><i style={{ width: `${Math.min(100, disk.usedPercent)}%`, background: color }} /></span>
        </div>
      })}
    </div>

    <p className="hd-foot">{updated ? `最近更新 ${updated.toLocaleTimeString('zh-CN', { hour12: false })}` : ''}
      {error ? ` · 刷新失败：${error}` : ''} · 数据来自宿主机 /proc 与 /sys</p>
  </div>
}