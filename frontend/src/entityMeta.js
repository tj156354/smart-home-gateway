// 实体域中文标签 + 主要/次要功能划分（设备详情默认只展示主要功能）
export const DOMAIN_LABELS = {
  light: '灯光', switch: '开关', input_boolean: '模式', cover: '窗帘', vacuum: '扫地机',
  camera: '摄像头', sensor: '传感器', binary_sensor: '状态', climate: '空调', media_player: '媒体',
  lock: '门锁', fan: '风扇', humidifier: '加湿器', button: '按钮', number: '数值', select: '选项',
  text: '文本', time: '时间', date: '日期', datetime: '日期时间', update: '固件', event: '事件',
  device_tracker: '定位', person: '人员', sun: '日照', weather: '天气', water_heater: '热水器',
  valve: '阀门', siren: '警报', alarm_control_panel: '安防', lawn_mower: '割草机', remote: '遥控',
  image: '图像', scene: '场景', script: '脚本', automation: '自动化', counter: '计数', timer: '定时器',
  input_number: '数值输入', input_select: '选项输入', input_text: '文本输入', input_datetime: '时间输入',
  tts: '语音', stt: '识别', conversation: '对话', wake_word: '唤醒'
}
export const labelOf = domain => DOMAIN_LABELS[domain] || domain

// 执行器与实时画面：直接操作设备或查看画面，属于"主要功能"
const ACTUATOR_DOMAINS = new Set([
  'vacuum', 'light', 'switch', 'cover', 'climate', 'fan', 'humidifier', 'media_player',
  'lock', 'water_heater', 'valve', 'input_boolean', 'siren', 'alarm_control_panel',
  'camera', 'lawn_mower', 'remote'
])
// 整机类设备：主体功能即"主要功能"，同设备的配置开关/读数全部归次要（如扫地机只露出清扫控制）
const HEADLINE_DOMAINS = new Set([
  'vacuum', 'climate', 'media_player', 'lawn_mower', 'water_heater',
  'camera', 'lock', 'alarm_control_panel', 'siren'
])
// 无执行器的设备（传感器/旋钮等）以核心读数为"主要功能"
const CORE_READING_CLASSES = new Set([
  'battery', 'temperature', 'humidity', 'illuminance', 'power', 'energy', 'voltage', 'current',
  'pressure', 'pm25', 'pm10', 'co2', 'tvoc', 'signal_strength', 'contact', 'motion', 'occupancy',
  'presence', 'door', 'window', 'smoke', 'gas', 'water_leak', 'vibration'
])

export function deviceClassOf(entity) {
  try { return JSON.parse(entity.attributesJson || '{}').device_class || null } catch { return null }
}

// 返回 { primary, secondary }：整机主体 > 执行器 > 核心读数；都没有则主要空（界面自动展开次要）
export function splitPrimary(list) {
  const headline = list.filter(entity => HEADLINE_DOMAINS.has(entity.domain))
  if (headline.length) {
    const ids = new Set(headline.map(entity => entity.entityId))
    return { primary: headline, secondary: list.filter(entity => !ids.has(entity.entityId)) }
  }
  const primary = list.filter(entity => ACTUATOR_DOMAINS.has(entity.domain))
  if (primary.length) return { primary, secondary: list.filter(entity => !ACTUATOR_DOMAINS.has(entity.domain)) }
  const readings = list.filter(entity =>
    (entity.domain === 'sensor' || entity.domain === 'binary_sensor') && CORE_READING_CLASSES.has(deviceClassOf(entity)))
  if (readings.length) {
    const ids = new Set(readings.map(entity => entity.entityId))
    return { primary: readings, secondary: list.filter(entity => !ids.has(entity.entityId)) }
  }
  return { primary: [], secondary: list }
}

// 次要功能按域分组（保持首次出现顺序），便于展开后扫读
export function groupByDomain(list) {
  const groups = []
  const index = new Map()
  for (const entity of list) {
    if (!index.has(entity.domain)) {
      index.set(entity.domain, groups.length)
      groups.push({ domain: entity.domain, label: labelOf(entity.domain), items: [] })
    }
    groups[index.get(entity.domain)].items.push(entity)
  }
  return groups
}