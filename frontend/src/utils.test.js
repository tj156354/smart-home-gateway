import { describe, expect, it } from 'vitest'
import { automationSummary, descendantIds } from './utils'

describe('设备树', () => {
  it('包含所选节点的全部后代', () => {
    const nodes = [{ id: 1, parentId: null }, { id: 2, parentId: 1 }, { id: 3, parentId: 2 }, { id: 4, parentId: null }]
    expect([...descendantIds(nodes, 1)]).toEqual([1, 2, 3])
  })
})

describe('自动化摘要', () => {
  it('生成中文的触发到动作摘要', () => {
    const summary = automationSummary({
      triggerType: 'HA_STATE',
      triggerConfigJson: '{"entityId":"binary_sensor.door","to":"on"}',
      actionsJson: '[{"type":"HA_SERVICE"},{"type":"NOTIFICATION"}]'
    })
    expect(summary).toBe('binary_sensor.door 变为 on → 执行 2 个动作')
  })
})
