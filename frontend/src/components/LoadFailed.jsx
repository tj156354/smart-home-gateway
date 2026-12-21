import { Button } from 'antd-mobile'

// 读取失败态：必须与「真的没有内容」分开，否则弱网或主机未开机被误读成硬盘没插、没有设备、没有规则
export default function LoadFailed({ error, onRetry }) {
  return <div className="empty-tip load-failed">
    <div>读取失败：{error}</div>
    <Button size="small" onClick={onRetry}>重试</Button>
  </div>
}