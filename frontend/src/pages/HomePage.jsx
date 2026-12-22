import React, { useContext, useEffect, useMemo, useState } from 'react'
import { AppContext } from '../App'
import { api, connectEvents } from '../api'
import { Badge, Button, Card, DotLoading, Empty, Toast } from 'antd-mobile'
import EntityCard from '../components/EntityCard'

const defaultSectionOrder = ['status', 'scenes', 'favorites', 'recent', 'cameras', 'alerts']

export default function HomePage({ onNavigate }) {
  const { user, permissions } = useContext(AppContext)
  const [entities, setEntities] = useState([])
  const [status, setStatus] = useState(null)
  const [rules, setRules] = useState([])
  const [alerts, setAlerts] = useState([])
  const [recent, setRecent] = useState([])
  const [loading, setLoading] = useState(true)
  const [draggedSection, setDraggedSection] = useState(null)
  const [arranging, setArranging] = useState(false)
  const [sectionOrder, setSectionOrder] = useState(() => {
    try {
      const stored = JSON.parse(localStorage.getItem(`smart_home_layout_${user.username}`) || '[]')
      return stored.length === defaultSectionOrder.length && defaultSectionOrder.every(key => stored.includes(key))
        ? stored : defaultSectionOrder
    } catch { return defaultSectionOrder }
  })

  async function load() {
    try {
      const [entityList, gatewayStatus, activeAlerts, recentEntities] = await Promise.all([
        api('/api/ha/entities'), api('/api/ha/status'), api('/api/alerts'), api('/api/ha/entities/recent?limit=6')
      ])
      setEntities(entityList)
      setStatus(gatewayStatus)
      setAlerts(activeAlerts)
      setRecent(recentEntities)
      if (permissions.elevated || permissions.pages?.automation) {
        setRules(await api('/api/automations'))
      }
    } catch (error) {
      Toast.show(error.message)
    } finally {
      setLoading(false)
    }
  }

  useEffect(() => {
    load()
    const socket = connectEvents(event => {
      if (event.type === 'ha_state') {
        setEntities(old => old.map(item => item.entityId === event.data.entityId ? event.data : item))
      }
      if (event.type === 'notification') Toast.show({ content: event.data.message, position: 'top' })
      if (event.type === 'automation_execution' && event.data.status === 'FAILED') load()
    })
    return () => socket.close()
  }, [])

  const favorites = useMemo(() => entities.filter(item => item.favorite).slice(0, 8), [entities])
  const cameras = useMemo(() => entities.filter(item => item.domain === 'camera').slice(0, 4), [entities])
  const scenes = useMemo(() => rules.filter(item => item.triggerType === 'MANUAL' && item.enabled).slice(0, 6), [rules])

  async function run(rule) {
    try {
      await api(`/api/automations/${rule.id}/run`, { method: 'POST' })
      Toast.show(`已执行：${rule.name}`)
    } catch (error) { Toast.show(error.message) }
  }

  function showConnection() {
    if (user.role === 'MASTER') { onNavigate('admin', 'system'); return }
    Toast.show(status?.connected ? 'HA 连接正常' : 'HA 连接已断开，请联系管理员')
  }

  function moveSection(target) {
    if (!draggedSection || draggedSection === target) return
    const next = sectionOrder.filter(key => key !== draggedSection)
    next.splice(next.indexOf(target), 0, draggedSection)
    persistOrder(next)
    setDraggedSection(null)
  }

  function persistOrder(next) {
    setSectionOrder(next)
    localStorage.setItem(`smart_home_layout_${user.username}`, JSON.stringify(next))
  }

  // 触屏上 HTML5 draggable 不生效，改用显式上移/下移：任何设备都能调整，且不与页面滚动抢手势
  function shiftSection(key, delta) {
    const shown = sectionOrder.filter(item => sections[item])
    const from = shown.indexOf(key)
    const to = from + delta
    if (from < 0 || to < 0 || to >= shown.length) return
    const next = [...shown]
    next.splice(from, 1)
    next.splice(to, 0, key)
    persistOrder([...next, ...sectionOrder.filter(item => !sections[item])])
  }

  if (loading) return <div className="loading-block"><DotLoading /> 正在加载家庭状态</div>

  const sections = {
    status: <section><div className="section-title"><h2>家庭状态</h2><Button size="mini" fill="none" onClick={load}>刷新</Button></div>
      <div className="metric-grid">
        <Card className="metric-link" onClick={() => onNavigate('devices')}><strong>{status?.visibleCount ?? 0}</strong><span>实体</span></Card>
        <Card className="metric-link" onClick={() => onNavigate('devices')}><strong>{status?.deviceCount || 0}</strong><span>设备</span></Card>
        <Card className="metric-link" onClick={showConnection}><Badge content={status?.connected ? '正常' : '断开'} color={status?.connected ? '#22c55e' : '#ef4444'}><strong>HA</strong></Badge><span>连接</span></Card>
      </div></section>,
    scenes: scenes.length > 0 ? <section><div className="section-title"><h2>常用场景</h2></div>
      <div className="scene-grid">{scenes.map(rule => <button key={rule.id} onClick={() => run(rule)}>
        <span className="scene-icon">{rule.name.slice(0, 1)}</span><strong>{rule.name}</strong>
      </button>)}</div></section> : null,
    favorites: <section><div className="section-title"><h2>收藏设备</h2><Button size="mini" fill="none" onClick={() => onNavigate('devices')}>全部设备</Button></div>
      {favorites.length ? <div className="card-grid">{favorites.map(entity => <EntityCard key={entity.entityId} entity={entity} compact onChanged={load} />)}</div>
        : <Empty description="在管理页将常用实体加入收藏" />}</section>,
    recent: recent.length > 0 ? <section><div className="section-title"><h2>最近使用</h2></div>
      <div className="card-grid">{recent.map(entity => <EntityCard key={entity.entityId} entity={entity} compact onChanged={load} />)}</div></section> : null,
    cameras: cameras.length > 0 ? <section><div className="section-title"><h2>摄像头</h2></div>
      <div className="card-grid">{cameras.map(entity => <EntityCard key={entity.entityId} entity={entity} />)}</div></section> : null,
    alerts: alerts.length > 0 ? <section><div className="section-title"><h2>需要处理</h2><span>{alerts.length} 项</span></div>
      <div className="alert-list">{alerts.slice(0, 8).map(alert => <div className={`alert-card ${alert.severity.toLowerCase()}`} key={alert.id}>
        <strong>{alert.title}</strong><span>{alert.message}</span>
      </div>)}</div></section> : null
  }

  return <div className="content-stack">
    <section className="welcome-panel">
      <div><span>欢迎回家</span><h1>{user.displayName}</h1>{user.role === 'MASTER' && <Button size="mini" fill="none"
        onClick={() => setArranging(value => !value)}>{arranging ? '完成调整' : '调整布局'}</Button>}</div>
      <div className="home-health"><strong>{alerts.length}</strong><span>项异常</span></div>
    </section>
    {sectionOrder.map(key => sections[key] && <div key={key} className={user.role === 'MASTER' ? 'home-section draggable' : 'home-section'}
      draggable={user.role === 'MASTER' && !arranging} onDragStart={() => setDraggedSection(key)}
      onDragOver={event => event.preventDefault()} onDrop={() => moveSection(key)}>
      {arranging && <div className="section-arrange">
        <span>调整顺序</span>
        <Button size="mini" disabled={sectionOrder.filter(item => sections[item]).indexOf(key) <= 0}
          onClick={() => shiftSection(key, -1)}>上移</Button>
        <Button size="mini" disabled={sectionOrder.filter(item => sections[item]).indexOf(key) >= sectionOrder.filter(item => sections[item]).length - 1}
          onClick={() => shiftSection(key, 1)}>下移</Button>
      </div>}
      {sections[key]}</div>)}
  </div>
}
