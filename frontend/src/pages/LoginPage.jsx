import React, { useEffect, useState } from 'react'
import { Button, Card, Form, Input, Toast } from 'antd-mobile'
import { api, json, lastUser, rememberUser } from '../api'

export default function LoginPage({ setup, onSuccess }) {
  const [isSetup, setIsSetup] = useState(setup)
  const [loading, setLoading] = useState(false)
  useEffect(() => setIsSetup(setup), [setup])

  async function submit(values) {
    setLoading(true)
    try {
      const result = await api(isSetup ? '/api/auth/setup' : '/api/auth/login', json('POST', values))
      rememberUser(values.username)
      onSuccess(result)
      Toast.show(isSetup ? '主账号初始化完成' : '欢迎回家')
    } catch (error) {
      Toast.show({ content: error.message, position: 'top' })
    } finally {
      setLoading(false)
    }
  }

  return <div className="login-page">
    <div className="login-hero">
      <div className="brand-mark">H</div>
      <h1>我的智能家</h1>
      <p>一个入口，安全管理全屋设备</p>
    </div>
    <Card className="login-card">
      <h2>{isSetup ? '创建主账号' : '登录家庭网关'}</h2>
      <Form layout="horizontal" initialValues={{ username: lastUser() || undefined }} onFinish={submit} footer={<Button block color="primary" type="submit" loading={loading}>
        {isSetup ? '完成初始化' : '登录'}
      </Button>}>
        <Form.Item name="username" label="账号" rules={[{ required: true, message: '请输入账号' }]}>
          <Input placeholder="3-32 位字母、数字" clearable />
        </Form.Item>
        {isSetup && <Form.Item name="displayName" label="称呼"><Input placeholder="例如：家长" /></Form.Item>}
        <Form.Item name="password" label="密码" rules={[{ required: true, min: 8, message: '密码至少 8 位' }]}>
          <Input type="password" placeholder="至少 8 位" clearable />
        </Form.Item>
      </Form>
    </Card>
    <p className="login-tip">服务器地址已自动使用当前域名，无需在内网和远程访问间切换</p>
  </div>
}
