# 智能家居系统目录地图（J3160 / fnOS）

> 脱敏说明：文中 `<主机SSH_IP>`、`<应用入口IP>`、`<直连域名>`、`<Funnel域名>` 等为占位符，
> 真实地址/域名只存在于主机环境变量与仓库外的配置总账，不入公开仓库。
> deploy/ 下脚本为历史留档（同样占位符化），线上实际运行的脚本在主机 /vol1/smarthome/scripts/。

本目录 /vol1/smarthome 是整个智能家居系统的**唯一根目录**，所有业务文件只在这里。
分工界限：飞牛管机器（存储池/系统/Docker 引擎），smarthome 管业务（容器/配置/数据/备份）。

## 目录结构
- compose.yaml　　　唯一编排入口：docker compose up -d / down / ps / logs
- gateway/　　　　　自研网关（APP 后端）
  - app.jar　　　　　程序本体（前端页面打包在 jar 内）；更新=替换此文件+restart
  - Dockerfile.runtime　精简运行时镜像构建文件（镜像只含 JRE）
  - config/　　　　　外置配置目录（application.yml 等，改配置免重新打包）
  - data/　　　　　　数据库（H2）与自动备份
  - logs/　　　　　　日志目录
- homeassistant/　　Home Assistant 配置（设备/自动化/界面，自 N1 整体迁移）
- mosquitto/　　　　MQTT broker 的 config / data / log
- zigbee2mqtt/　　　Zigbee 网关配置与已配对设备数据
- tailscale/　　　　外网穿透（Tailscale/Funnel）状态目录
- backups/　　　　　统一备份区（迁移前 N1 全量备份、日常快照）
- scripts/　　　　　运维脚本（外接盘挂载、一键备份、看门狗）
- media -> /mnt/usb　外接 USB 硬盘（家庭照片/视频），按卷标自动挂载

## 日常操作（均在本目录执行）
- 启停全部：　docker compose up -d　/　docker compose down
- 更新网关：　替换 gateway/app.jar 后 docker compose restart gateway
- 看日志：　　docker compose logs -f <服务名>
- 改配置：　　直接改各服务 config/ 目录下的文件再 restart 对应服务，不要进容器改
- 全量备份：　scripts/backup.sh（压缩各配置目录到 backups/<日期>/）

## 约定
1. 新增任何东西都放本根目录下，禁止散落到系统目录
2. 容器挂载与本目录一一对应，排查问题先来这里
3. 媒体盘为物理外接设备，挂载点统一 /mnt/usb，本目录仅放符号链接
4. IP 约定：【2026-10-31 网段迁移】光猫已桥接、小米 BE3600 Pro 主路由拨号，J3160 静态 <主机SSH_IP>（SSH）+ <应用入口IP>（应用），网关 <路由网关IP>；旧 192.168.1.x 段作废，N1 退居冷备已退役

## deploy/ 脚本索引（2026-12-21 收敛）

> 脚本一律留档不删，但**只有下面「线上运维」一组是当前在用的**；其余为历史一次性排查/修复留档，
> 复用前先确认结论是否仍成立。线上实际执行的副本在主机 `/vol1/smarthome/scripts/`，仓库改动需 scp 覆盖后才生效。

**部署与校验（唯一入口）**
- `deploy.sh`　　　　幂等部署：构建→上传暂存→sudo 替换→recreate→哈希+健康双判据；哈希已一致则跳过。sudo 密码从 stdin 读一次，不落盘
- `diag.sh`　　　　　只读一站式体检：负载/磁盘/挂载/入口/相册索引进度/防火墙自检（`--logs` 追加容器日志）
- `verify-deploy.sh`　单独比对本地构建与主机在跑 jar 的哈希（deploy.sh 已内置该判据）
- `Dockerfile.runtime` / `compose.fnos.yaml` / `docker-compose.yml`　运行时镜像与编排
- 排障速查见 `docs/排障手册.md`

**线上运维（主机 cron / 常驻）**
- `ddns-dynv6.sh`　　DDNS 更新（cron）
- `v6-firewall.sh` + `install-v6fw.sh`　IPv6 入站过滤与 MSS 钳制（cron + @reboot）
- `dns-guard.sh`　　容器 DNS 兜底（cron */5，只 restart 不 recreate）
- `funnel-keep.sh` + `install-funnel-keep.sh`　Funnel 黄金配置守护
- `remount-usb-fnos.sh` / `remount-usb.sh` + `cron-smarthome-usb`　外接盘失效挂载自愈（fnOS / N1 两版）
- `cpu-calm.sh` + `cpu-calm.service`　负载尖峰抑制
- `z2m-autostart.sh` + `cron-smarthome-z2m`　Zigbee2MQTT 自启
- `j3160-net.sh` / `j3160-net-31x.sh` / `j3160-wifi-new.sh` / `j3160-wifi-failover.sh`　有线/无线备份链路
- `inventory-config.sh`　配置盘点
- `setup-apk-dist.sh`　APK 同源分发（/download/）
- `alist-start.sh` / `alist-add-local.sh` / `alist-reset-pwd.sh` / `deploy-alist.sh`　AList 运维
- `vol1-rescue.sh`　存储池救援
- `drv_connect.py`　盘符连接辅助

**历史一次性留档（勿直接复用）**
- 排查类：`diag-*.sh`、`wan-diag.sh`、`wan-serve.sh`、`cap-v6dl.sh`、`cap2.sh`、`dl-*.sh`、`ont-*.sh`
- 修复类：`fix-*.sh`（结论已并入对应运维脚本或配置总账）
- 旧发布流程：`deploy-all.sh`、`deploy-gw2.sh`、`deploy-gw3.sh`、`deploy-apk6/7/8.sh`、`deploy-subpath-fix*.sh`、`try-dl-xmir*.sh`
- 退役相关：`n1-retire.sh`
