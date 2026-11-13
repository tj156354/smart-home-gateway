export function descendantIds(nodes, rootId) {
  const ids = new Set([rootId])
  let changed = true
  while (changed) {
    changed = false
    nodes.forEach(node => {
      if (ids.has(node.parentId) && !ids.has(node.id)) {
        ids.add(node.id)
        changed = true
      }
    })
  }
  return ids
}

export function automationSummary(rule) {
  const config = JSON.parse(rule.triggerConfigJson || '{}')
  const actions = JSON.parse(rule.actionsJson || '[]')
  const when = rule.triggerType === 'MANUAL' ? '手动启动'
    : rule.triggerType === 'TIME' ? `每天 ${config.time || '--:--'}`
    : rule.triggerType === 'MQTT' ? `收到 ${config.topic || 'MQTT 消息'}`
    : `${config.entityId || '实体'} 变为 ${config.to || '任意状态'}`
  return `${when} → 执行 ${actions.length} 个动作`
}
