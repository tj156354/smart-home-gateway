# 智能家居网关（Smart Home Gateway）

自研家庭智能中控 + 私有云盘一体网关：把 Home Assistant / Zigbee2MQTT 的设备控制、家庭共享存储、相册式文件浏览、主机健康监测收进一个统一的中文 Web/APP 入口，跑在一台低功耗 x86 小主机（fnOS / Debian 12 + Docker）上，替代各厂商分散的 APP 与付费云服务。

> 本仓库为公开仓库：**不含任何真实域名、内网地址与凭据**。生产入口域名、密钥等一律由主机环境变量注入（见下文「配置与安全」）。文中 `<占位符>` 的真值只存在于部署主机。

## 功能总览

- **设备控制**：对接 Home Assistant（REST + WebSocket 实时状态）与 Zigbee2MQTT（MQTT），设备两级分层展示、按 HA 官方 `entity_category` 收敛次要实体、自动化与告警（离线/低电量）。
- **家庭共享空间 / 私有云盘**：多用户权限隔离、外接硬盘自动挂载与热拔降级、回收站制删除、微信式上传类型选择、多选批量 zip 下载。
- **相册式文件浏览**：日期分组缩略图墙（EXIF 拍照时间优先）、实况照片（LivePhoto）配对预览、捏合缩放、竖屏视频适配。
- **相册智能分类（阶段 1）**：主机 SQLite 索引 + JPEG 缩略图 LRU + GPS 离线逆地理「地点」分类 + dHash/MIH「相似」分组 + 每日夜间增量索引 + 人工地点归集（后端已上线，前端入口迭代中）。
- **主机监测**：CPU 核温/盘温/内存/硬盘在线状态硬件看板，自主心跳/温度/网络/硬错日志与开机死机现场归档。
- **外网访问自愈**：IPv6 固定域名直连（DDNS + 自动证书）与 Tailscale Funnel 兜底双入口，服务端 302 自动切换；前端/APP 壳内置断网自救入口。
- **多端**：Web（React SPA）、Android 壳（Capacitor，独立仓库）、桌面（Electron，`desktop/`）。

## 技术栈

| 层 | 技术 |
| --- | --- |
| 后端 | Java 21 · Spring Boot 3.3.0 · Spring Data JPA（H2 开发 / 生产文件库）· WebSocket · MQTT |
| 前端 | React · Vite · Vitest（构建产物直接输出到 `src/main/resources/static/`，随后端 jar 一体分发） |
| 部署 | Docker Compose（fnOS / Debian 12 小主机）· Tailscale Funnel · dynv6 DDNS |
| 安卓壳 | Capacitor（独立仓库，仅壳配置变更才需重编 APK） |

## 快速开始（本地开发）

```bash
# 后端（需 JDK 21；Windows 注意 JAVA_HOME 必须指向 JDK 而非 JRE/旧版）
mvn spring-boot:run          # 默认 H2 内存库，无需外部依赖

# 前端（另开终端）
cd frontend
npm install
npm run dev                  # Vite 开发服务器，代理到后端

# 测试
mvn test                     # 后端单测
cd frontend && npm test      # 前端单测
```

前后端一体构建（部署形态）：

```bash
cd frontend && npm run build   # 产物写入 ../src/main/resources/static/
cd .. && mvn package           # target/smart-home-gateway-0.1.0-SNAPSHOT.jar
```

## 部署

生产以 Docker Compose 运行于小主机，jar 以只读卷挂入容器。部署脚本与说明见 [deploy/SMARTHOME-README.md](deploy/SMARTHOME-README.md)（历史脚本归档，主机地址均为占位符）。

**部署生效判据**：主机 gateway 目录文件权限收紧（000），直接 scp 覆盖 `app.jar` 会静默失败。必须走「scp 暂存 `app.jar.new` → `sudo mv` 原子替换 → 重建容器」，并用哈希比对确认：

```bash
./deploy/verify-deploy.sh <user@主机IP>    # 本地构建 vs 主机在跑 jar 的 sha256 比对
```

## 配置与安全

- 所有敏感配置经环境变量注入（compose `env_file`），仓库内默认值留空或占位：
  - `INGRESS_DIRECT_URL` / `INGRESS_FUNNEL_BASE`：外网直连域名与 Funnel 兜底入口（留空则 302 自愈与直连探测自动关闭，本地开发安全）。
  - `HA_URL` / `HA_TOKEN`、`JWT_SECRET`、TLS keystore 及口令等：只存在于主机。
- 日志生产默认 `INFO`；排障可用 `LOG_LEVEL_APP=DEBUG` 环境变量，或登录后 `POST /actuator/loggers/com.smarthome`（body `{"configuredLevel":"DEBUG"}`）运行时调级，重启即恢复。
- 前端 `SettingsPopup` 中的兜底地址常量为**有意保留**的断网自救入口（已随 APK 分发，不构成额外暴露面）；运行时以 `/api/public/ingress` 返回值为准。

## 文档索引（docs/）

| 文档 | 内容 |
| --- | --- |
| [需求规格文档](docs/需求规格文档.md) | 总体需求与功能规格 |
| [系统迁移指南](docs/系统迁移指南.md) | 主机迁移（N1 → J3160）流程 |
| [N1盒子部署实操手册](docs/N1盒子部署实操手册.md) | ARM 盒子部署手册（历史环境，含 Docker/MQTT 踩坑） |
| [IPv6自愈收尾实施方案](docs/IPv6自愈收尾实施方案.md) | 外网直连 + Funnel 双入口自愈设计 |
| [无线备份链路入口失效分析与修改方案](docs/无线备份链路入口失效分析与修改方案.md) | WiFi 备份链路入口故障分析 |
| [新家网络布线与组网方案](docs/新家网络布线与组网方案.md) | 有线 Mesh 与预埋布线决策 |
| [Zigbee组网架构与采购清单](docs/Zigbee组网架构与采购清单.md) | 协调器选型/采购清单/到货接线步骤（待采购） |
| [毛坯房测试方案](docs/毛坯房测试方案.md) | 装修前 Zigbee 本地控制验证方案 |
| [文件媒体分类查看技术方案](docs/文件媒体分类查看技术方案.md) | 文件页媒体分类设计 |
| [地点分类优化方案](docs/地点分类优化方案.md) | 相册「其他地点」归集与人工打标设计 |
| [人脸分类方案](docs/人脸分类方案.md) | 人脸聚类 + 命名/合并/纠错交互设计（已实施） |
| [排障手册](docs/排障手册.md) | 症状→检查→处置速查，配套 deploy.sh / diag.sh |
| [待办议题](docs/待办议题.md) | 全屋广告拦截等待办清单 |

## License

[MIT](LICENSE)