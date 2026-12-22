import React, { useEffect, useState } from 'react'
import { Button, Card, Dialog, Slider, Switch, Toast } from 'antd-mobile'
import { api, apiBlob, json } from '../api'
import { DOMAIN_LABELS as labels } from '../entityMeta'

export default function EntityCard({ entity, compact = false, onChanged }) {
  const [busy, setBusy] = useState(false)
  const [cameraUrl, setCameraUrl] = useState(null)
  const [cameraError, setCameraError] = useState(false)
  // 乐观回显：点开关立刻翻转，不等 HA 全量重拉回来（弱网下否则像"点了没反应"招致重复点）
  const [pendingState, setPendingState] = useState(null)
  const [brightness, setBrightness] = useState(() => {
    try { return JSON.parse(entity.attributesJson || '{}').brightness || 128 } catch { return 128 }
  })
  const name = entity.displayName || entity.name || entity.entityId
  const isOn = pendingState != null ? pendingState === 'on'
    : ['on', 'open', 'playing', 'cleaning', 'heat', 'cool'].includes(entity.state)

  // 真实状态回来后撤销乐观值；设备迟迟不回状态时 10 秒兜底撤销，避免长期显示假状态
  useEffect(() => { setPendingState(null) }, [entity.state, entity.entityId])
  useEffect(() => {
    if (pendingState == null) return undefined
    const timer = setTimeout(() => setPendingState(null), 10000)
    return () => clearTimeout(timer)
  }, [pendingState])

  useEffect(() => {
    if (entity.domain !== 'camera' || !entity.available) return undefined
    let disposed = false
    let objectUrl
    apiBlob(`/api/ha/cameras/${encodeURIComponent(entity.entityId)}/image`)
      .then(blob => {
        if (disposed) return
        objectUrl = URL.createObjectURL(blob)
        setCameraUrl(objectUrl)
        setCameraError(false)
      })
      .catch(() => { if (!disposed) setCameraError(true) })
    return () => {
      disposed = true
      if (objectUrl) URL.revokeObjectURL(objectUrl)
    }
  }, [entity.domain, entity.entityId, entity.available, entity.lastUpdated])

  async function call(service, data = {}) {
    setBusy(true)
    const optimistic = service === 'turn_on' ? 'on' : service === 'turn_off' ? 'off' : null
    try {
      const command = { entity_id: entity.entityId, ...data }
      if (entity.domain === 'lock' || entity.domain === 'alarm_control_panel' || entity.confirmationRequired) {
        const confirmed = await Dialog.confirm({ content: `确认要操作高风险设备“${name}”吗？` })
        if (!confirmed) return
        command._confirmed = true
      }
      if (optimistic) setPendingState(optimistic)
      await api(`/api/ha/services/${entity.domain}/${service}`, json('POST', command))
      Toast.show('指令已发送')
      onChanged?.()
    } catch (error) {
      if (optimistic) setPendingState(null) // 失败立刻回滚，不留假状态
      Toast.show({ content: error.message, position: 'top' })
    } finally {
      setBusy(false)
    }
  }

  function controls() {
    if (['light', 'switch', 'input_boolean', 'fan'].includes(entity.domain)) {
      return <div className="entity-controls">
        <Switch checked={isOn} loading={busy} onChange={checked => call(checked ? 'turn_on' : 'turn_off')} />
        {entity.domain === 'light' && !compact && <Slider value={brightness} min={1} max={255}
          onChange={setBrightness} onAfterChange={value => call('turn_on', { brightness: value })} />}
      </div>
    }
    if (entity.domain === 'cover') return <div className="button-row">
      <Button size="mini" onClick={() => call('open_cover')}>打开</Button>
      <Button size="mini" onClick={() => call('stop_cover')}>停止</Button>
      <Button size="mini" onClick={() => call('close_cover')}>关闭</Button>
    </div>
    if (entity.domain === 'vacuum') return <div className="button-row">
      <Button size="mini" color="primary" onClick={() => call('start')}>开始</Button>
      <Button size="mini" onClick={() => call('stop')}>停止</Button>
      <Button size="mini" onClick={() => call('return_to_base')}>回充</Button>
    </div>
    if (entity.domain === 'lock') return <Button size="mini" color="warning"
      onClick={() => call(entity.state === 'locked' ? 'unlock' : 'lock')}>{entity.state === 'locked' ? '解锁' : '上锁'}</Button>
    return <span className="entity-state">{entity.state || '未知'}</span>
  }

  return <Card className={`entity-card ${isOn ? 'is-on' : ''} ${!entity.available ? 'is-offline' : ''}`}>
    <div className="entity-heading">
      <div><small>{labels[entity.domain] || entity.domain}</small><strong>{name}</strong></div>
      <span className={`status-dot ${entity.available ? '' : 'offline'}`} />
    </div>
    {entity.domain === 'camera' && cameraUrl && <img className="camera-preview" src={cameraUrl} alt={`${name}实时画面`} />}
    {entity.domain === 'camera' && cameraError && <span className="camera-unavailable">画面暂不可用</span>}
    {controls()}
  </Card>
}
