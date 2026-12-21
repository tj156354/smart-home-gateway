import React, { useEffect, useState } from 'react'
import { api, json } from '../api'
import { Button, Card, Checkbox, Dialog, Empty, Form, Input, List, Switch, Tabs, Toast } from 'antd-mobile'
import HostDashboard from '../components/HostDashboard'

function formatGigabytes(bytes) {
  if (!bytes) return '0 GB'
  return `${(bytes / 1024 / 1024 / 1024).toFixed(1)} GB`
}

export default function AdminPage({ initialTab }) {
  const [active, setActive] = useState(initialTab || 'pending')
  const [entities, setEntities] = useState([])
  const [pending, setPending] = useState([])
  const [users, setUsers] = useState([])
  const [tree, setTree] = useState([])
  const [audit, setAudit] = useState([])
  const [status, setStatus] = useState(null)
  const [rules, setRules] = useState([])
  const [dragged, setDragged] = useState(null)
  const [grantUser, setGrantUser] = useState(null)
  const [grantLoadingId, setGrantLoadingId] = useState(null)
  const [editUser, setEditUser] = useState(null)
  const [editName, setEditName] = useState('')
  const [editRole, setEditRole] = useState('MEMBER')
  const [grants, setGrants] = useState([])
  const [spaceStatus, setSpaceStatus] = useState(null)

  async function load() {
    try {
      const [entityList, deviceList, userList, nodes, logs, gateway, automationRules] = await Promise.all([
        api('/api/ha/entities?includeHidden=true'), api('/api/ha/devices?pendingOnly=true'),
        api('/api/admin/users'), api('/api/tree'), api('/api/admin/audit?limit=50'), api('/api/ha/status'),
        api('/api/automations')
      ])
      setEntities(entityList); setPending(deviceList); setUsers(userList); setTree(nodes)
      setAudit(logs); setStatus(gateway); setRules(automationRules)
    } catch (error) { Toast.show(error.message) }
    try { setSpaceStatus(await api('/api/files/status')) } catch { /* 家庭空间不可用时静默降级 */ }
  }
  useEffect(() => { load() }, [])

  async function patchEntity(entity, patch) {
    try {
      const updated = await api(`/api/admin/entities/${encodeURIComponent(entity.entityId)}/presentation`, json('PATCH', patch))
      setEntities(old => old.map(item => item.entityId === updated.entityId ? updated : item))
    } catch (error) { Toast.show(error.message) }
  }

  async function hideSecondary() {
    if (!window.confirm('将按 HA 官方分类批量隐藏配置/诊断/内部元件类实体（主功能、电池等保留），之后可在本页单独恢复显示，继续吗？')) return
    try {
      const result = await api('/api/admin/entities/hide-secondary', { method: 'POST' })
      Toast.show(`已隐藏 ${result.hidden} 个次要实体`)
      await load()
    } catch (error) { Toast.show(error.message) }
  }

  async function organize(device) {
    try {
      await api(`/api/admin/devices/${device.deviceId}/organized`, { method: 'POST' })
      setPending(old => old.filter(item => item.deviceId !== device.deviceId))
      Toast.show('已移出待整理列表')
    } catch (error) { Toast.show(error.message) }
  }

  async function createUser(values) {
    try {
      await api('/api/admin/users', json('POST', { ...values, role: values.role || 'MEMBER' }))
      Toast.show('账号已创建'); await load()
    } catch (error) { Toast.show(error.message) }
  }

  async function toggleUser(user, enabled) {
    try {
      await api(`/api/admin/users/${user.id}`, json('PATCH', { enabled }))
      await load()
    } catch (error) { Toast.show(error.message) }
  }

  function openEdit(user) {
    setEditUser(user); setEditName(user.displayName); setEditRole(user.role)
  }

  async function saveEdit() {
    try {
      await api(`/api/admin/users/${editUser.id}`, json('PATCH', { displayName: editName, role: editRole }))
      Toast.show('已保存'); setEditUser(null); await load()
    } catch (error) { Toast.show(error.message) }
  }

  async function removeUser(user) {
    const ok = await Dialog.confirm({
      content: `删除账号「${user.displayName}（${user.username}）」？其私有文件夹和里面的文件会保留，不会被删除。`
    })
    if (!ok) return
    try {
      await api(`/api/admin/users/${user.id}`, { method: 'DELETE' })
      Toast.show('账号已删除'); await load()
    } catch (error) { Toast.show(error.message) }
  }

  async function openPermissions(user) {
    setGrantLoadingId(user.id)
    try {
      // 必须先拉到该账号的权限再开弹窗：否则弹窗标题是本人、勾选框却是上一个账号的，保存会串号
      const loaded = await api(`/api/admin/users/${user.id}/permissions`)
      setGrants(loaded)
      setGrantUser(user)
    } catch (error) {
      Toast.show(`读取权限失败，请重试：${error.message}`)
    } finally { setGrantLoadingId(null) }
  }

  function grantValue(type, id, control = false) {
    const grant = grants.find(item => item.targetType === type && item.targetId === id)
    return control ? grant?.canControl === true : grant?.canView === true
  }

  function setGrant(type, id, checked, control = false) {
    setGrants(old => {
      const found = old.find(item => item.targetType === type && item.targetId === id)
      const next = found ? old.map(item => item === found ? {
        ...item, canView: control ? (checked || item.canView) : checked,
        canControl: control ? checked : (checked ? item.canControl : false)
      } : item) : [...old, { targetType: type, targetId: id, canView: true, canControl: control && checked }]
      return next.filter(item => item.canView || item.canControl)
    })
  }

  async function savePermissions() {
    try {
      await api(`/api/admin/users/${grantUser.id}/permissions`, json('PUT', grants.map(({ targetType, targetId, canView, canControl }) => ({ targetType, targetId, canView, canControl }))))
      setGrantUser(null); Toast.show('权限已更新')
    } catch (error) { Toast.show(error.message) }
  }

  async function moveNode(targetId) {
    if (!dragged || dragged.id === targetId) return
    const source = tree.find(item => item.id === dragged.id)
    try {
      const updated = await api(`/api/tree/${source.id}`, json('PUT', { ...source, parentId: targetId }))
      setTree(old => old.map(item => item.id === updated.id ? updated : item)); setDragged(null)
    } catch (error) { Toast.show(error.message) }
  }

  async function addRoot() {
    const name = window.prompt('请输入分类名称')
    if (!name?.trim()) return
    try {
      const created = await api('/api/tree', json('POST', { name: name.trim(), nodeType: 'CATEGORY', sortOrder: tree.length * 10 }))
      setTree(old => [...old, created])
    } catch (error) { Toast.show(error.message) }
  }

  async function seedTree() {
    try { setTree(await api('/api/tree/suggestions', { method: 'POST' })); Toast.show('已生成建议树') }
    catch (error) { Toast.show(error.message) }
  }

  async function exportConfig() {
    try {
      const snapshot = await api('/api/admin/config/export')
      const blob = new Blob([JSON.stringify(snapshot, null, 2)], { type: 'application/json' })
      const url = URL.createObjectURL(blob)
      const link = document.createElement('a')
      link.href = url
      link.download = `smart-home-config-${new Date().toISOString().slice(0, 10)}.json`
      link.click()
      URL.revokeObjectURL(url)
      Toast.show('配置已导出，密码和令牌未包含在文件中')
    } catch (error) { Toast.show(error.message) }
  }

  async function importConfig(event) {
    const file = event.target.files?.[0]
    event.target.value = ''
    if (!file) return
    if (!window.confirm('导入会替换设备树、自动化和现有账号权限，确认继续吗？')) return
    try {
      const snapshot = JSON.parse(await file.text())
      const result = await api('/api/admin/config/import', json('POST', snapshot))
      Toast.show(`已恢复 ${result.treeNodes} 个树节点和 ${result.automations} 条自动化`)
      await load()
    } catch (error) { Toast.show(error.message) }
  }

  async function createDatabaseBackup() {
    try {
      const result = await api('/api/admin/config/backups', { method: 'POST' })
      Toast.show(`数据库备份已创建：${result.filename}`)
      await load()
    } catch (error) { Toast.show(error.message) }
  }

  function renderTree(parentId = null, depth = 0) {
    return tree.filter(node => node.parentId === parentId).map(node => <div key={node.id}>
      <div className="admin-tree-node" draggable onDragStart={() => setDragged(node)}
        onDragOver={event => event.preventDefault()} onDrop={() => moveNode(node.id)} style={{ paddingLeft: 12 + depth * 18 }}>
        <span className="drag-handle">⋮⋮</span><strong>{node.name}</strong><small>{node.entityId || node.nodeType}</small>
      </div>
      {renderTree(node.id, depth + 1)}
    </div>)
  }

  return <div className="content-stack admin-page">
    <Tabs activeKey={active} onChange={setActive} stretch={false}>
      <Tabs.Tab title={`待整理 ${pending.length}`} key="pending" />
      <Tabs.Tab title="功能展示" key="entities" />
      <Tabs.Tab title="设备树" key="tree" />
      <Tabs.Tab title="账号权限" key="users" />
      <Tabs.Tab title="主机状态" key="host" />
      <Tabs.Tab title="系统" key="system" />
    </Tabs>

    {active === 'pending' && <section><div className="section-title"><div><h2>新设备整理</h2><p>HA 新接入的设备会自动出现在这里</p></div><Button onClick={() => api('/api/ha/sync', { method: 'POST' }).then(load)}>立即同步</Button></div>
      {pending.length ? pending.map(device => <Card key={device.deviceId} className="admin-card"><div className="form-line"><div><strong>{device.name}</strong><p>{device.manufacturer || '未知品牌'} · {device.model || '未知型号'}</p></div><Button size="small" color="primary" onClick={() => organize(device)}>完成整理</Button></div></Card>) : <Empty description="没有待整理设备" />}</section>}

    {active === 'entities' && <section><div className="section-title"><div><h2>功能展示</h2><p>摄像头等多功能设备可只保留常用实体</p></div><Button size="small" onClick={hideSecondary}>一键屏蔽配置/诊断类</Button></div>
      <div className="admin-list">{entities.map(entity => <Card key={entity.entityId} className="admin-card">
        <div className="form-line"><div className="grow"><Input value={entity.displayName ?? entity.name} onChange={displayName => setEntities(old => old.map(item => item.entityId === entity.entityId ? { ...item, displayName } : item))} onBlur={() => patchEntity(entity, { displayName: entity.displayName ?? entity.name })} /><small>{entity.entityId}{entity.entityCategory ? ` · ${entity.entityCategory}` : ''}</small></div>
          <label className="switch-label">显示<Switch checked={entity.visible} onChange={visible => patchEntity(entity, { visible })} /></label>
          <label className="switch-label">收藏<Switch checked={entity.favorite} onChange={favorite => patchEntity(entity, { favorite })} /></label>
          <label className="switch-label">高风险<Switch checked={entity.confirmationRequired} onChange={confirmationRequired => patchEntity(entity, { confirmationRequired })} /></label></div>
      </Card>)}</div></section>}

    {active === 'tree' && <section><div className="section-title"><div><h2>设备树</h2><p>拖动节点到另一个节点上即可移动层级</p></div><div className="button-row"><Button size="small" onClick={addRoot}>新建分类</Button><Button size="small" color="primary" onClick={seedTree}>生成建议树</Button></div></div>
      <div className="tree-drop-root" onDragOver={event => event.preventDefault()} onDrop={() => moveNode(null)}>拖到此处移至根层级</div>
      <div className="admin-tree">{renderTree()}</div></section>}

    {active === 'users' && <section><div className="section-title"><div><h2>账号与权限</h2><p>主账号不可停用，子账号按页面和实体授权</p></div></div>
      <Card title="创建子账号"><Form layout="horizontal" onFinish={createUser} footer={<Button block color="primary" type="submit">创建账号</Button>}>
        <Form.Item name="username" label="账号" rules={[{ required: true }]}><Input /></Form.Item>
        <Form.Item name="displayName" label="称呼"><Input /></Form.Item>
        <Form.Item name="password" label="密码" rules={[{ required: true, min: 8 }]}><Input type="password" /></Form.Item>
        <Form.Item name="role" label="角色"><select defaultValue="MEMBER"><option value="MEMBER">家庭成员</option><option value="GUEST">访客</option><option value="ADMIN">管理员</option></select></Form.Item>
      </Form></Card>
      {users.map(user => <Card key={user.id} className="admin-card"><div className="form-line"><div><strong>{user.displayName}</strong><p>{user.username} · {user.role}</p></div>
        <Switch checked={user.enabled} disabled={user.role === 'MASTER'} onChange={enabled => toggleUser(user, enabled)} />
        <Button size="small" onClick={() => openEdit(user)}>编辑</Button>
        {user.role !== 'MASTER' && <Button size="small" loading={grantLoadingId === user.id}
          disabled={grantLoadingId !== null && grantLoadingId !== user.id}
          onClick={() => openPermissions(user)}>{grantLoadingId === user.id ? '读取中' : '权限'}</Button>}
        {user.role !== 'MASTER' && <Button size="small" color="danger" fill="outline" onClick={() => removeUser(user)}>删除</Button>}</div></Card>)}
      <Dialog visible={!!editUser} title={`编辑账号 ${editUser?.username || ''}`}
        content={<div className="content-stack">
          <Input placeholder="称呼" value={editName} onChange={setEditName} clearable />
          <select value={editRole} disabled={editUser?.role === 'MASTER'} onChange={event => setEditRole(event.target.value)}>
            <option value="MEMBER">家庭成员</option><option value="GUEST">访客</option><option value="ADMIN">管理员</option>
          </select>
        </div>}
        actions={[{ key: 'cancel', text: '取消' }, { key: 'ok', text: '保存', bold: true }]}
        onAction={action => { if (action.key === 'ok') saveEdit(); else setEditUser(null) }}
        onClose={() => setEditUser(null)} /></section>}

    {active === 'host' && <HostDashboard />}

    {active === 'system' && <section className="content-stack"><div className="metric-grid"><Card><strong>{status?.connected ? '正常' : '断开'}</strong><span>HA WebSocket</span></Card><Card><strong>{status?.entityCount || 0}</strong><span>同步实体</span></Card><Card><strong>{status?.offlineCount || 0}</strong><span>离线项</span></Card></div>
      <Card title="家庭空间存储">{spaceStatus?.available
        ? <div className="metric-grid"><Card><strong>{spaceStatus.available ? '正常' : '离线'}</strong><span>存储状态</span></Card><Card><strong>{formatGigabytes(spaceStatus.freeSpace)}</strong><span>剩余空间</span></Card><Card><strong>{formatGigabytes(spaceStatus.totalSpace)}</strong><span>总容量</span></Card></div>
        : <p>{spaceStatus?.message || '家庭空间目录不可用，智能家居其他功能不受影响。'}</p>}
        <small className="block">{spaceStatus?.directory}</small>
      </Card>
      <Card title="备份与恢复"><p>配置文件不包含账号密码、JWT 密钥、HA token 或刷新令牌。</p><div className="button-row backup-actions">
        <Button size="small" color="primary" onClick={exportConfig}>导出配置</Button>
        <label className="file-button">导入配置<input type="file" accept="application/json,.json" onChange={importConfig} /></label>
        <Button size="small" onClick={createDatabaseBackup}>立即备份数据库</Button>
      </div></Card>
      <div><h2>最近操作</h2><List>{audit.map(log => <List.Item key={log.id} description={`${log.username} · ${new Date(log.createdAt).toLocaleString()}`} extra={log.success ? '成功' : '失败'}>{log.action}<small className="block">{log.target}</small></List.Item>)}</List></div></section>}

    <Dialog visible={!!grantUser} title={`配置 ${grantUser?.displayName || ''} 的权限`} content={<div className="permission-dialog">
      <h4>页面</h4>{['automation'].map(page => <Checkbox key={page} checked={grantValue('PAGE', page)} onChange={checked => setGrant('PAGE', page, checked)}>{page === 'automation' ? '自动化页面' : page}</Checkbox>)}
      <h4>场景执行</h4>{rules.map(rule => <Checkbox key={rule.id} checked={grantValue('ACTION', `automation:${rule.id}`, true)} onChange={checked => setGrant('ACTION', `automation:${rule.id}`, checked, true)}>{rule.name}</Checkbox>)}
      <h4>实体功能</h4>{entities.map(entity => <div className="permission-row" key={entity.entityId}><span>{entity.displayName || entity.name}</span><Checkbox checked={grantValue('ENTITY', entity.entityId)} onChange={checked => setGrant('ENTITY', entity.entityId, checked)}>查看</Checkbox><Checkbox checked={grantValue('ENTITY', entity.entityId, true)} onChange={checked => setGrant('ENTITY', entity.entityId, checked, true)}>控制</Checkbox></div>)}
    </div>} actions={[[{ key: 'cancel', text: '取消', onClick: () => setGrantUser(null) }, { key: 'save', text: '保存', bold: true, onClick: savePermissions }]]} />
  </div>
}
