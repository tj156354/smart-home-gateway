import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'

// 构建时间戳注入包内（设置弹窗展示），用于核对手机端是否拉到了新包。
// 用构建机本地时间（北京时间）而非 toISOString 的 UTC：UTC 会比北京时间慢 8 小时、
// 跨天后显示成“昨天”，用户曾误以为手机还驻留旧包（实际已是新包）。
const d = new Date()
const pad = n => String(n).padStart(2, '0')
const BUILD_STAMP = `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`

export default defineConfig({
  // 相对基路径：同一构建既可挂在 LAN 根路径，也可挂在 Funnel /app/ 子路径
  base: './',
  define: { __WEB_BUILD__: JSON.stringify(BUILD_STAMP) },
  plugins: [
    react()
  ],
  build: {
    outDir: '../src/main/resources/static',
    emptyOutDir: true,
    rollupOptions: {
      output: {
        // react/react-dom 极少变动，单独成 vendor 块利于浏览器长期缓存；
        // 各页面已由 React.lazy 动态 import 自然分包，首屏只加载登录页所需代码。
        manualChunks: {
          'react-vendor': ['react', 'react-dom', 'scheduler']
        }
      }
    }
  },
  server: {
    port: 5173,
    proxy: {
      '/api': 'http://localhost:8090',
      '/ws': { target: 'ws://localhost:8090', ws: true }
    }
  }
})
