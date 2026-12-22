import React, { useContext, useEffect, useMemo, useState } from 'react'
import { Button, Checkbox, Empty, SearchBar, Switch, Toast } from 'antd-mobile'
import { AppContext } from '../App'
import { api, connectEvents, json } from '../api'
import EntityCard from '../components/EntityCard'
import LoadFailed from '../components/LoadFailed'
import { splitPrimary, groupByDomain } from '../entityMeta'

const UNGROUPED = '__ungrouped__'

export default function DevicesPage() {
  const { user } = useContext(AppContext)
  // 子实体显隐走 /api/admin/*，后端限定 MASTER；elevated 含 ADMIN，用它会让管理员选完才吃 403
  const isMaster = user?.role === 'MASTER'
  const [devices, setDevices] = useState([])
  const [entities, setEntities] = useState([])
  const [activeDevice, setActiveDevice] = useState(null)
  const [query, setQuery] = useState('')
  const [offlineOnly, setOfflineOnly] = useState(false)
  const [managing, setManaging] = useState(false)
  const [picked, setPicked] = useState(() => new Set())
  const [showSecondary, setShowSecondary] = useState(false)
  const [loadError, setLoadError] = useState(null)

  // 系统返回/侧滑：先退出子实体管理，再退回设备列表，最后才交给全局返回链
  useEffect(() => {
    if (!activeDevice) return
    const onAppBack = event => {
      event.preventDefault()
      if (managing) { setManaging(false); setPicked(new Set()); return }
      setActiveDevice(null)
    }
    window.addEventListener('app-back', onAppBack)
    return () => window.removeEventListener('app-back', onAppBack)
  }, [activeDevice, managing])

  async function load() {
    try {
      const [deviceList, list] = await Promise.all([api('/api/ha/devices'), api('/api/ha/entities')])
      setDevices(deviceList)
      setEntities(list)
      setLoadError(null)
    } catch (error) { setLoadError(error.message || '读取失败') }
  }

  useEffect(() => {
    load()
    const socket = connectEvents(event => {
      if (event.type === 'ha_state') setEntities(old => old.map(item => item.entityId === event.data.entityId ? event.data : item))
    })
    return () => socket.close()
  }, [])

  // 按 HA 设备注册表归组：同一设备下的全部可见实体收进一张设备卡片
  const byDevice = useMemo(() => {
    const map = new Map()
    for (const entity of entities) {
      const key = entity.deviceId || UNGROUPED
      if (!map.has(key)) map.set(key, [])
      map.get(key).push(entity)
    }
    return map
  }, [entities])

  const cards = useMemo(() => {
    const list = devices
      .filter(device => (byDevice.get(device.deviceId)?.length || 0) > 0)
      .map(device => ({
        id: device.deviceId,
        name: device.name,
        meta: [device.manufacturer, device.model].filter(Boolean).join(' · '),
        list: byDevice.get(device.deviceId),
        ...splitPrimary(byDevice.get(device.deviceId))
      }))
    const ungrouped = byDevice.get(UNGROUPED)
    if (ungrouped?.length) list.push({ id: UNGROUPED, name: '未分组实体', meta: '未挂到具体设备的实体', list: ungrouped, ...splitPrimary(ungrouped) })
    const kw = query.trim().toLowerCase()
    return list.filter(card => {
      if (offlineOnly && !card.list.some(item => !item.available)) return false
      if (!kw) return true
      return `${card.name} ${card.meta}`.toLowerCase().includes(kw)
        || card.list.some(item => `${item.displayName || ''} ${item.name} ${item.entityId}`.toLowerCase().includes(kw))
    })
  }, [devices, byDevice, query, offlineOnly])

  const current = activeDevice ? cards.find(card => card.id === activeDevice) : null

  // 进入设备详情默认收起次要功能；没有主要功能或搜索词命中次要功能时自动展开
  useEffect(() => {
    if (!activeDevice) return
    const card = cards.find(item => item.id === activeDevice)
    if (!card) return
    const kw = query.trim().toLowerCase()
    const hitSecondary = kw && card.secondary.some(item =>
      `${item.displayName || ''} ${item.name} ${item.entityId}`.toLowerCase().includes(kw))
    setShowSecondary(card.primary.length === 0 || Boolean(hitSecondary))
  }, [activeDevice])

  function togglePick(entityId, checked) {
    setPicked(old => {
      const next = new Set(old)
      if (checked) next.add(entityId)
      else next.delete(entityId)
      return next
    })
  }

  async function hidePicked() {
    try {
      const result = await api('/api/admin/entities/bulk-presentation',
        json('POST', { entityIds: [...picked], visible: false }))
      Toast.show(`已隐藏 ${result.updated} 个子实体`)
      setManaging(false)
      setPicked(new Set())
      await load()
    } catch (error) { Toast.show(error.message) }
  }

  if (!current) return <div className="content-stack">
    <div className="device-toolbar">
      <SearchBar placeholder="搜索设备或功能" value={query} onChange={setQuery} />
      <label className="offline-filter"><span>仅离线</span><Switch checked={offlineOnly} onChange={setOfflineOnly} /></label>
    </div>
    <div className="result-meta">共 {cards.length} 台设备，点进查看所属子实体</div>
    {cards.length ? <div className="card-grid device-cards">{cards.map(card => <button key={card.id}
      className="device-card" onClick={() => setActiveDevice(card.id)}>
      <strong>{card.name}</strong>
      <span className="device-card-meta">{card.meta || '未知品牌'}</span>
      <span className="device-card-count">{card.primary.length ? `主要 ${card.primary.length} · 共 ${card.list.length} 项` : `共 ${card.list.length} 项`}{card.list.some(item => !item.available) ? ' · 含离线' : ''}</span>
    </button>)}</div> : loadError ? <LoadFailed error={loadError} onRetry={load} /> : <Empty description="没有匹配的设备" />}
  </div>

  return <div className="content-stack">
    <div className="device-toolbar">
      <Button size="small" onClick={() => { setActiveDevice(null); setManaging(false); setPicked(new Set()) }}>返回</Button>
      <strong className="device-detail-title">{current.name}</strong>
      {isMaster && <Button size="small" color="primary" fill={managing ? 'solid' : 'none'}
        onClick={() => { setManaging(!managing); setPicked(new Set()) }}>{managing ? '退出管理' : '管理子实体'}</Button>}
    </div>
    <div className="result-meta">{managing
      ? `${current.list.length} 个子实体，已选 ${picked.size} 个`
      : `${current.primary.length ? `${current.primary.length} 项主要功能 · ` : ''}共 ${current.list.length} 个子实体`}</div>
    {managing
      ? <div className="admin-list">{current.list.map(entity => <label key={entity.entityId} className="manage-row">
          <Checkbox checked={picked.has(entity.entityId)} onChange={checked => togglePick(entity.entityId, checked)} />
          <div className="grow"><strong>{entity.displayName || entity.name}</strong><small>{entity.entityId}</small></div>
          <span className="entity-state">{entity.available ? entity.state : '离线'}</span>
        </label>)}</div>
      : <>
        {current.primary.length > 0 && <div className="card-grid">{current.primary.map(entity => <EntityCard key={entity.entityId} entity={entity} onChanged={load} />)}</div>}
        {current.secondary.length > 0 && <>
          <button className={`secondary-toggle ${showSecondary ? 'open' : ''}`} onClick={() => setShowSecondary(!showSecondary)}>
            <span className="secondary-chevron">▸</span>
            <span className="secondary-toggle-label">次要功能（{current.secondary.length}）</span>
            <span className="secondary-toggle-hint">{showSecondary ? '点击收起' : '传感器读数、配置项等，点击展开'}</span>
          </button>
          {showSecondary && <div className="secondary-body">{groupByDomain(current.secondary).map(group => <section key={group.domain} className="secondary-group">
            <h4 className="secondary-group-title">{group.label}<small>{group.items.length}</small></h4>
            <div className="card-grid">{group.items.map(entity => <EntityCard key={entity.entityId} entity={entity} onChanged={load} />)}</div>
          </section>)}</div>}
        </>}
      </>}
    {managing && picked.size > 0 && <div className="manage-bar">
      <Button color="danger" size="small" onClick={hidePicked}>隐藏所选（{picked.size}）</Button>
      <Button size="small" fill="none" onClick={() => setPicked(new Set())}>清空</Button>
    </div>}
  </div>
}
