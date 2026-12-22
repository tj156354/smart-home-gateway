import React, { useContext, useEffect, useMemo, useState } from 'react'
import { AppContext } from '../App'
import { api, json } from '../api'
import { automationSummary } from '../utils'
import LoadFailed from '../components/LoadFailed'
import { Button, Card, Dialog, Empty, Input, Picker, Switch, Toast } from 'antd-mobile'

const triggerOptions = [[
  { label: '手动场景', value: 'MANUAL' },
  { label: 'HA 状态变化', value: 'HA_STATE' },
  { label: 'MQTT 动作', value: 'MQTT' },
  { label: '指定时间', value: 'TIME' }
]]
const actionOptions = [[
  { label: '调用 HA 服务', value: 'HA_SERVICE' },
  { label: '发送 MQTT', value: 'MQTT' },
  { label: '延时', value: 'DELAY' },
  { label: '应用内通知', value: 'NOTIFICATION' }
]]

export default function AutomationsPage() {
  const { permissions } = useContext(AppContext)
  const [rules, setRules] = useState([])
  const [entities, setEntities] = useState([])
  const [editing, setEditing] = useState(null)
  const [picker, setPicker] = useState(null)
  const elevated = permissions.elevated
  const [loadError, setLoadError] = useState(null)

  async function load() {
    try {
      const [ruleList, entityList] = await Promise.all([api('/api/automations'), api('/api/ha/entities')])
      setRules(ruleList); setEntities(entityList)
      setLoadError(null)
    } catch (error) { setLoadError(error.message || '读取失败') }
  }
  useEffect(() => { load() }, [])

  // 系统返回/侧滑：编辑器优先接管，且未保存内容先问再丢，不再静默退回页签
  useEffect(() => {
    if (!editing) return
    const onAppBack = event => {
      event.preventDefault()
      Dialog.confirm({ content: '放弃未保存的修改并退出编辑？' })
        .then(ok => { if (ok) { setEditing(null); setPicker(null) } })
    }
    window.addEventListener('app-back', onAppBack)
    return () => window.removeEventListener('app-back', onAppBack)
  }, [editing])

  function startEdit(rule) {
    const trigger = rule ? JSON.parse(rule.triggerConfigJson) : {}
    const actions = rule ? JSON.parse(rule.actionsJson) : [{ type: 'HA_SERVICE', domain: 'light', service: 'turn_on', data: {} }]
    setEditing({
      id: rule?.id, name: rule?.name || '', description: rule?.description || '', enabled: rule?.enabled ?? true,
      triggerType: rule?.triggerType || 'MANUAL', trigger, actions,
      executionMode: rule?.executionMode || 'SEQUENTIAL'
    })
  }

  async function save() {
    if (!editing.name.trim()) return Toast.show('请输入规则名称')
    const body = {
      name: editing.name, description: editing.description, enabled: editing.enabled,
      triggerType: editing.triggerType, triggerConfigJson: JSON.stringify(editing.trigger),
      conditionsJson: '[]', executionMode: editing.executionMode,
      actionsJson: JSON.stringify(editing.actions)
    }
    try {
      await api(editing.id ? `/api/automations/${editing.id}` : '/api/automations', json(editing.id ? 'PUT' : 'POST', body))
      setEditing(null); await load(); Toast.show('规则已保存')
    } catch (error) { Toast.show(error.message) }
  }

  async function run(rule) {
    try { await api(`/api/automations/${rule.id}/run`, { method: 'POST' }); Toast.show(`已执行：${rule.name}`) }
    catch (error) { Toast.show(error.message) }
  }

  async function remove(rule) {
    if (!await Dialog.confirm({ content: `删除“${rule.name}”？` })) return
    try { await api(`/api/automations/${rule.id}`, { method: 'DELETE' }); await load() } catch (error) { Toast.show(error.message) }
  }

  function setAction(index, patch) {
    setEditing(old => ({ ...old, actions: old.actions.map((action, i) => i === index ? { ...action, ...patch } : action) }))
  }

  const entityOptions = useMemo(() => [entities.map(entity => ({ label: entity.displayName || entity.name, value: entity.entityId }))], [entities])

  if (editing) return <div className="content-stack editor-page">
    <div className="section-title"><h2>{editing.id ? '编辑自动化' : '新建自动化'}</h2><Button fill="none" onClick={() => setEditing(null)}>取消</Button></div>
    <Card title="基本信息">
      <label>名称</label><Input value={editing.name} onChange={name => setEditing({ ...editing, name })} placeholder="例如：回家模式" />
      <label>说明</label><Input value={editing.description} onChange={description => setEditing({ ...editing, description })} placeholder="可选" />
      <div className="form-line"><span>启用规则</span><Switch checked={editing.enabled} onChange={enabled => setEditing({ ...editing, enabled })} /></div>
    </Card>
    <Card title="若发生什么">
      <Button block onClick={() => setPicker('trigger')}>{triggerOptions[0].find(x => x.value === editing.triggerType)?.label}</Button>
      {editing.triggerType === 'HA_STATE' && <><label>实体</label><Button block onClick={() => setPicker('entity')}>{editing.trigger.entityId || '选择实体'}</Button>
        <label>目标状态</label><Input value={editing.trigger.to || ''} onChange={to => setEditing({ ...editing, trigger: { ...editing.trigger, to } })} placeholder="例如 on、off、single" /></>}
      {editing.triggerType === 'MQTT' && <><label>Topic</label><Input value={editing.trigger.topic || ''} onChange={topic => setEditing({ ...editing, trigger: { ...editing.trigger, topic } })} placeholder="zigbee2mqtt/按钮" />
        <label>动作值（可选）</label><Input value={editing.trigger.value || ''} onChange={value => setEditing({ ...editing, trigger: { ...editing.trigger, field: 'action', value } })} placeholder="single / double / hold" /></>}
      {editing.triggerType === 'TIME' && <><label>时间</label><Input type="time" value={editing.trigger.time || ''} onChange={time => setEditing({ ...editing, trigger: { ...editing.trigger, time } })} /></>}
    </Card>
    <Card title="执行什么">
      {editing.actions.map((action, index) => <div className="action-editor" key={index}>
        <div className="form-line"><strong>动作 {index + 1}</strong><Button size="mini" color="danger" fill="none" onClick={() => setEditing({ ...editing, actions: editing.actions.filter((_, i) => i !== index) })}>删除</Button></div>
        <select value={action.type} onChange={event => setAction(index, { type: event.target.value })}>{actionOptions[0].map(x => <option key={x.value} value={x.value}>{x.label}</option>)}</select>
        {action.type === 'HA_SERVICE' && <><Input value={action.data?.entity_id || ''} onChange={entity_id => setAction(index, { data: { ...(action.data || {}), entity_id } })} placeholder="实体 ID" />
          <div className="split-input"><Input value={action.domain || ''} onChange={domain => setAction(index, { domain })} placeholder="domain" /><Input value={action.service || ''} onChange={service => setAction(index, { service })} placeholder="service" /></div></>}
        {action.type === 'MQTT' && <><Input value={action.topic || ''} onChange={topic => setAction(index, { topic })} placeholder="Topic" /><Input value={typeof action.payload === 'string' ? action.payload : ''} onChange={payload => setAction(index, { payload })} placeholder="消息内容" /></>}
        {action.type === 'DELAY' && <Input type="number" value={String(action.milliseconds || 1000)} onChange={value => setAction(index, { milliseconds: Number(value) })} placeholder="毫秒" />}
        {action.type === 'NOTIFICATION' && <Input value={action.message || ''} onChange={message => setAction(index, { message })} placeholder="通知内容" />}
      </div>)}
      <Button block fill="outline" onClick={() => setEditing({ ...editing, actions: [...editing.actions, { type: 'HA_SERVICE', domain: '', service: '', data: {} }] })}>添加动作</Button>
      <div className="form-line"><span>并行执行</span><Switch checked={editing.executionMode === 'PARALLEL'} onChange={parallel => setEditing({ ...editing, executionMode: parallel ? 'PARALLEL' : 'SEQUENTIAL' })} /></div>
    </Card>
    <Button block color="primary" size="large" onClick={save}>保存自动化</Button>
    <Picker columns={picker === 'entity' ? entityOptions : triggerOptions} visible={!!picker}
      value={picker === 'entity' ? [editing.trigger.entityId] : [editing.triggerType]}
      onClose={() => setPicker(null)} onConfirm={values => {
        if (picker === 'entity') setEditing({ ...editing, trigger: { ...editing.trigger, entityId: values[0] } })
        else setEditing({ ...editing, triggerType: values[0], trigger: {} })
        setPicker(null)
      }} />
  </div>

  return <div className="content-stack">
    <div className="section-title"><div><h2>我的自动化</h2><p>用中文步骤组织场景和设备联动</p></div>{elevated && <Button color="primary" onClick={() => startEdit()}>新建</Button>}</div>
    {rules.length ? rules.map(rule => <Card key={rule.id} className="rule-card">
      <div className="form-line"><div><strong>{rule.name}</strong><p>{automationSummary(rule)}</p></div><Switch checked={rule.enabled} disabled /></div>
      <div className="button-row"><Button size="small" color="primary" onClick={() => run(rule)}>试运行</Button>{elevated && <><Button size="small" onClick={() => startEdit(rule)}>编辑</Button><Button size="small" color="danger" fill="none" onClick={() => remove(rule)}>删除</Button></>}</div>
    </Card>) : loadError ? <LoadFailed error={loadError} onRetry={load} /> : <Empty description="尚未创建自动化规则" />}
  </div>
}
