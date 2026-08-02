/* ===========================================================
 * 2.5D 户型图 App - 配置文件
 * -----------------------------------------------------------
 * 你只需要改这个文件，就能调整房间范围、设备、图标位置。
 * 所有坐标都是「相对户型图的百分比」(0~100)，与图片分辨率无关。
 *
 * 小技巧：在 App 里点右下角「定位」按钮开启调试，
 *        然后点图片任意位置，会显示该点的 top/left 百分比，
 *        把数字填到下面对应房间/设备即可精确对准。
 * =========================================================== */
window.FLOORPLAN_CONFIG = {
  // 户型图图片地址（放在 HA 的 www 目录下）
  image: '/local/floorplan.png',

  // 设备状态刷新间隔（毫秒）
  pollInterval: 4000,

  // 房间标题字号（相对图片，百分比高度）
  roomLabelSize: 2.4,

  /* -----------------------------------------------------------
   * 房间划分
   *   id      : 唯一标识
   *   name    : 房间名（弹层标题）
   *   hotspot : 可点击热区 { top, left, width, height } 均为百分比
   *   devices : 该房间内的设备列表
   *      entity : HA 实体ID
   *      name   : 显示名
   *      type   : 'switch'(可开关) 或 'sensor'(只读数值)
   *      unit   : 传感器单位（可选，sensor 用）
   *      icon   : 覆盖图标（可选，mdi 名字，不含 mdi: 前缀）
   * --------------------------------------------------------- */
  rooms: [
    {
      id: 'study',
      name: '书房 / 次卧',
      hotspot: { top: 12, left: 28, width: 16, height: 22 },
      devices: [
        { entity: 'switch.0xb0e8e8fffe9a22c8', name: '开关1', type: 'switch' }
      ]
    },
    {
      id: 'living',
      name: '客厅',
      hotspot: { top: 32, left: 38, width: 22, height: 26 },
      devices: [
        { entity: 'switch.cha_zuo_1', name: '插座1', type: 'switch' },
        { entity: 'sensor.cha_zuo_1_power', name: '实时功率', type: 'sensor', unit: 'W' },
        { entity: 'sensor.cha_zuo_1_voltage', name: '电压', type: 'sensor', unit: 'V' },
        { entity: 'sensor.cha_zuo_1_current', name: '电流', type: 'sensor', unit: 'A' },
        { entity: 'sensor.cha_zuo_1_energy', name: '累计用电', type: 'sensor', unit: 'kWh' }
      ]
    },
    {
      id: 'kitchen',
      name: '厨房',
      hotspot: { top: 12, left: 42, width: 14, height: 16 },
      devices: []
    },
    {
      id: 'bath1',
      name: '公卫',
      hotspot: { top: 12, left: 55, width: 12, height: 14 },
      devices: []
    },
    {
      id: 'bed2',
      name: '卧室',
      hotspot: { top: 52, left: 40, width: 18, height: 22 },
      devices: []
    },
    {
      id: 'bath2',
      name: '主卫',
      hotspot: { top: 62, left: 52, width: 10, height: 12 },
      devices: []
    },
    {
      id: 'master',
      name: '主卧',
      hotspot: { top: 50, left: 58, width: 22, height: 24 },
      devices: []
    }
  ],

  /* -----------------------------------------------------------
   * 主页设备小圆点（只显示状态，不可点击）
   *   entity : 实体ID（开关类，用于亮灭着色）
   *   top/left : 百分比坐标
   * --------------------------------------------------------- */
  markers: [
    { entity: 'switch.0xb0e8e8fffe9a22c8', top: 22, left: 36 },
    { entity: 'switch.cha_zuo_1', top: 44, left: 47 }
  ]
};
