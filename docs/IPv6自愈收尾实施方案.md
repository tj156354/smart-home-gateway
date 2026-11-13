# IPv6 直连自愈 — 收尾实施方案（交接执行文档）

> 本文档由规划模型于 2026-11-13 22:15 编写，供后续执行模型（低成本模型）逐步实施。
> **执行前必须完整读完第 0 节和第 1 节，再按第 3 节顺序做，不要跳步、不要自行改架构。**
> 背景与历史坑详见项目记忆：`C:\Users\Admin\.qoder\projects\D--qoderWorkSpace-smart-home-gateway\memory\j3160-ipv6-app.md`

---

## 0. 执行须知（硬性约束）

### 0.1 沟通与节奏
- 全程中文汇报。每完成一个步骤，先报"验收结果"，再做下一步。
- 用户已授权"构建 → 部署 → 验证"连续操作免逐次确认；但**重启路由器、停生产服务、删文件、改 sudoers 之外的系统配置**必须先问。
- 遇到与本文档描述不符的现状：**停下报告**，不要猜测着改。

### 0.2 绝对禁止
1. **禁止把任何密码/token/密钥写进 git 仓库**（本仓库有 GitHub CI，会外泄）。配置总账只能写在仓库外（见步骤 F）。
2. **禁止记录 J3160 的 root/sudo 密码**到任何文件、记忆、文档。需要时向用户索取，仅当次会话通过 stdin 使用，用完即弃。
3. **禁止 `acme.sh --force` 重新签发证书**。Let's Encrypt 对共享后缀 `dns.army` 限流（50 证书/168h）已耗尽，当前用 ZeroSSL，也有配额。只允许 `--install-cert`（改安装参数）和 `--cron`（到期才续）。
4. **禁止执行 `tailscale serve ...`**。历史坑：`serve` 会关掉已启用的 Funnel。只允许 `tailscale funnel status` / `serve status` 这类**只读**命令，以及步骤 D 中明确写出的幂等重申命令。
5. **禁止 `tailscale up` / `logout` / 改 hostname**，会导致节点身份变化、Funnel 域名失效。
6. **禁止 `rm -rf`、`git reset --hard`、`git clean`、删分支**。删除只允许针对本次自己创建的临时文件。
7. **禁止删用户家庭文件**（`/mnt/usb`、共享空间下的任何数据）。
8. 不要为了测试而停生产网关；步骤 E 的兜底 JS 验证按文档写法做。

### 0.3 必须向用户索取的东西
- J3160 sudo 密码（步骤 C、D 需要）。索取话术："需要 J3160 的 sudo 密码用于本次操作，只在会话内使用、不写入任何文件。"
- Tailscale 管理台的一次性操作（步骤 D3，若 node key 未禁用过期）。
- 配置总账里缺失的账号密码（步骤 F，标"待用户提供"，不要编造）。

### 0.4 通用陷阱（每条都踩过）
| 陷阱 | 正确做法 |
|---|---|
| `cmd \| tail` 吞掉退出码，导致把失败构建当成功部署 | `cmd > build.log 2>&1; RC=$?; echo RC=$RC; [ $RC -eq 0 ] \|\| tail -40 build.log` |
| mvn 报 "No compiler is provided ... JRE" | 必须 `JAVA_HOME="D:/new/jdk"`（JDK 21 在 `D:\new\jdk`） |
| sudo 时间戳不跨 ssh 会话共享，`sudo -n` 每次新会话都失败 | 每个需要 root 的会话都用 `printf '%s\n' "$PW" \| ssh ... 'sudo -S -p "" bash /tmp/xxx.sh'`；root 操作批量写成一个脚本一次执行 |
| Windows 写的脚本带 CRLF，Linux 报 `command not found` / `\r` | scp 后在主机执行 `sed -i 's/\r$//' 文件` |
| 网关容器（eclipse-temurin:21-jre）**没有 iproute2**，有 curl/bash | 容器内取 IPv6 只能读 `/proc/net/if_inet6`，不要调 `ip` |
| `/proc/net/if_inet6` 列序 | `addr, ifindex, prefixlen, scope, flags, ifname`；scope 是 **f[3]**（global=00），flags 是 **f[4]**（0x01 temporary / 0x20 deprecated / 0x40 tentative），ifname 是 **f[5]** |
| 网关启动慢，recreate 后立刻 curl 得到 000 | `sleep 50` 再验证 |
| TJ **不在 docker 组**（groups: Users, Administrators） | 所有 docker 命令都要 sudo |
| `tailscale` 命令在宿主机 **不存在** | Tailscale 跑在容器里：`sudo docker exec tailscale tailscale ...` |
| 路由器本地 DNS 有负缓存，AAAA 看起来"没有" | 用 DoH（`https://dns.alidns.com/resolve`）或权威 `ns2.dynv6.com` 复核 |
| PowerShell 里 ssh 传 sed/YAML 容易转义炸 | 一律用 Git Bash（本环境默认 shell）+ 脚本文件，不要在命令行里堆复杂引号 |

---

## 1. 已完成的部分（**不要重做**）

昨天（2026-11-12 夜）已全部部署并内网验证通过：

| 项 | 状态 | 证据 |
|---|---|---|
| `deploy/v6-firewall.sh` 硬编码 LAN6 前缀 BUG | 已修，动态取当前 /64，幂等重建自有链 | GUARD6 曾显示 `-s 240e:35c:3f32:8600::/64 -j ACCEPT`；root cron `*/5` + `@reboot` |
| dynv6 DDNS 上报 | 已部署 | `/vol1/smarthome/scripts/ddns-dynv6.sh`，TJ cron `*/5`，日志 `/vol1/smarthome/logs/ddns.log` |
| 证书签发 + 自动续期 | 已部署（ZeroSSL） | `~/.acme.sh`（gitee 作者镜像，用户指定），TJ cron `16 3,9,15,21 * * *`，`Le_NextRenewTime=1801152789`（约 2027-01-26） |
| 网关 8443 TLS 连接器 | 已部署 | `HttpsConnectorConfig.java`；证书 `CN=j3160-x7k2m9.dns.army`，`Verify return code: 0 (ok)` |
| Funnel 入口健康门控 302 | 已部署 | `IngressRedirectFilter.java` + `IngressHealthService.java`；funnel_nav=302、funnel_api=200、lan=200 |
| 前端 fetch 兜底 JS | 已部署 | `frontend/src/ingressFallback.js`，在 `main.jsx` 最先 import |
| 公开状态接口 | 已部署 | `GET /api/public/ingress`（SecurityConfig 已放行） |

**核心设计（不要改）**：PD 前缀随光猫/路由重启轮换，唯一稳定的是主机 EUI-64 后缀 `2e0:70ff:fe89:2c5e`（含 `ff:fe`）。
链路 = DDNS 上报稳定 GUA → 固定域名 → 证书 → 8443 TLS → Funnel 入口对 HTML 导航 302 到直连域名（健康门控防环）→ 前端 fetch 三连失败反向兜底回 Funnel。
**零 APK 改动**是硬约束：任何失效都必须服务端可修，不强制旧版 APP 更新。

---

## 2. 当前实时状态（2026-11-13 22:10 采集，执行时请重新采集）

```
主机        membank (J3160 fnOS)，TJ@192.168.31.164，uptime 6 分钟（刚重启过）
PD 前缀     又轮换了一次：240e:35c:3f32:8600::/64  →  240e:35c:3f41:9700::/64
当前稳定GUA 240e:35c:3f41:9700:2e0:70ff:fe89:2c5e
另有地址    240e:35c:3f41:9700::8af/128（DHCPv6 IA_NA）、...:842d:8283:8600:4332/64（隐私临时）
网关        health=200；/api/public/ingress → directHealthy=false
DDNS 日志   22:05:01 ERR no global v6 on enp2s0（开机早期 IPv6 还没起来，属正常瞬态）
            00:30:31 rc=0 resp=curl:(28) timed out  ← rc 是假的，见步骤 B
Tailscale   容器 tailscale/tailscale:stable，container_name=tailscale，host 网络，profile=cut
            状态目录 /vol1/smarthome/tailscale → /var/lib/tailscale，TS_EXTRA_ARGS=--accept-dns=false --hostname=n1-ha
acme        Le_API=https://acme.zerossl.com/v2/DV90，Le_Webroot=dns_dynv6
            Le_RealKeyPath=/vol1/smarthome/secrets/tls.key
            Le_RealFullChainPath=/vol1/smarthome/secrets/fullchain.pem
            Le_ReloadCmd（base64）解码后 = openssl pkcs12 -export ... && chmod 600 gateway.p12;
                                          sudo -n docker compose -f /vol1/smarthome/compose.yaml up -d --force-recreate gateway || echo RESTART_SKIPPED
secrets     /vol1/smarthome/secrets/{dynv6.token,keystore.pw,tls.key,fullchain.pem,gateway.p12} 均 600，属主 TJ
env keys    gateway/.env 里有 INGRESS_TLS_KEYSTORE、SSL_KEYSTORE_PASSWORD
```

**关键判断**：主机刚重启 + 前缀刚轮换 = 一次**天然的自愈测试**正在发生。`directHealthy=false` 此刻是**预期的瞬态**（DNS 还没追上新地址），不是 BUG。步骤 A 就是确认它自己恢复。

---

## 3. 实施步骤（按顺序，每步都有验收）

### 步骤 A：确认本次前缀轮换已自愈（只读，最先做）

**目的**：验证"路由重启 → 前缀轮换 → DDNS 上报 → DNS 生效 → 健康门控转真 → 302 恢复"整条自愈链在真实事件中成立。

```bash
ssh -o BatchMode=yes -o ConnectTimeout=8 TJ@192.168.31.164 'date; echo "--- ddns ---"; tail -6 /vol1/smarthome/logs/ddns.log; echo "--- stable gua ---"; ip -6 -o addr show dev enp2s0 scope global | grep "ff:fe"; echo "--- ingress ---"; curl -s -m 6 http://127.0.0.1:8090/api/public/ingress; echo; echo "--- doh ---"; curl -s -m 8 -H "Accept: application/dns-json" "https://dns.alidns.com/resolve?name=j3160-x7k2m9.dns.army&type=AAAA"; echo; echo "--- tls local ---"; curl -sk -o /dev/null -w "tls8443=%{http_code}\n" https://127.0.0.1:8443/actuator/health'
```

**验收标准（全部满足才算过）**
1. ddns 日志最新一行 `v6=` 等于当前稳定 GUA，且 `resp=addresses updated`
2. DoH 返回的 `Answer` 里 type=28 的 data 等于当前稳定 GUA
3. `/api/public/ingress` 的 `directHealthy` 为 `true`
4. `tls8443=200`

**若 10 分钟后仍 false，按此顺序排查（不要跳）**
1. ddns 日志是否还在报 ERR / 超时 → 是则先做步骤 B
2. DoH 的 AAAA 是否仍是旧前缀 → 是则等 TTL（dynv6 TTL 较短），可用权威复核：`nslookup -type=AAAA j3160-x7k2m9.dns.army ns2.dynv6.com`（主机若无 nslookup 就跳过，只等）
3. `tls8443` 是否 200 → 不是则看网关日志 TLS 连接器
4. 证书是否过期/域名不符：`openssl pkcs12 -in /vol1/smarthome/secrets/gateway.p12 -passin file:/vol1/smarthome/secrets/keystore.pw -nokeys -clcerts 2>/dev/null | openssl x509 -noout -subject -dates`
5. 容器内能否看到 enp2s0：`sudo docker exec smart-home-gateway cat /proc/net/if_inet6`（host 网络，应该能看到；列序见 0.4）
6. 网关日志：`sudo docker logs --tail 200 smart-home-gateway 2>&1 | grep -i -E "ingress|ssl|keystore"`

**产出**：把"轮换前缀 / 轮换后前缀 / DDNS 追平耗时 / directHealthy 转真耗时"记成一行结论，最后写进记忆。

---

### 步骤 B：修 DDNS 脚本"rc 恒为 0"的 BUG + 失败重试

**问题定位（已确认，不要重新调查）**：`deploy/ddns-dynv6.sh` 第 22 行
```bash
echo "$(date '+%F %T') rc=$? v6=$V6 resp=$RESP" >>"$LOG"
```
`$?` 在同一串参数里被前面的 `$(date ...)` 命令替换重置成 0，所以**日志里的 rc 永远是 0**，curl 超时/失败被掩盖（00:30 那行就是证据：rc=0 但 resp 是 curl 28 超时）。

**改法**：编辑 `deploy/ddns-dynv6.sh`，把第 20–24 行替换为：
```bash
TOKEN=$(cat "$TOKEN_FILE")
URL="https://dynv6.com/api/update?zone=$ZONE&token=$TOKEN&ipv6=$V6&ipv4=auto"
RESP=$(curl -fsS -m 30 "$URL" 2>&1)
RC=$?
if [ "$RC" -ne 0 ]; then
  sleep 5
  RESP=$(curl -fsS -m 30 "$URL" 2>&1)
  RC=$?
fi
echo "$(date '+%F %T') rc=$RC v6=$V6 resp=$RESP" >>"$LOG"
tail -n 400 "$LOG" >"$LOG.tmp" && mv "$LOG.tmp" "$LOG"
exit "$RC"
```
要点：`RC=$?` 必须是 curl 赋值后的**下一条语句**，中间不能有任何命令替换。不要引入函数/抽象，就这样直白写。

**部署（不需要 sudo，TJ 拥有 scripts 目录）**
```bash
scp deploy/ddns-dynv6.sh TJ@192.168.31.164:/vol1/smarthome/scripts/ddns-dynv6.sh
ssh TJ@192.168.31.164 'sed -i "s/\r$//" /vol1/smarthome/scripts/ddns-dynv6.sh && chmod 755 /vol1/smarthome/scripts/ddns-dynv6.sh && bash /vol1/smarthome/scripts/ddns-dynv6.sh; echo "manual_rc=$?"; tail -2 /vol1/smarthome/logs/ddns.log'
```

**验收标准**
1. 手动执行 `manual_rc=0`，日志新行 `rc=0 ... resp=addresses updated`
2. 负向测试（安全、不影响生产）：`ssh TJ@... 'IFACE=nonexist0 bash /vol1/smarthome/scripts/ddns-dynv6.sh; echo rc=$?; tail -1 /vol1/smarthome/logs/ddns.log'` → 应 `rc=1` 且日志 `ERR no global v6 on nonexist0`
3. 等一个 cron 周期（≤5 分钟）后再看日志，确认 cron 跑的是新脚本且 rc 真实

---

### 步骤 C：让证书续期后自动生效（当前会 RESTART_SKIPPED）

**问题**：acme.sh 的 reloadcmd 里 `sudo -n docker compose ... recreate` 因 TJ 无免密 sudo 而失败，续期后新 `gateway.p12` 不会被网关加载（JVM 只在启动时读 keystore）。

**方案（已选定，不要改成别的）**：给 TJ 一条**最小范围**免密 sudo——只允许重启这一个容器，然后把 reloadcmd 改成用它。
- 选 `docker restart smart-home-gateway` 而不是 compose 命令：参数短、sudoers 精确匹配可靠、非破坏性、约 60 天一次、停机约 45 秒可接受。
- 不选"Java 热加载 keystore"：改动大、Tomcat SSL 重载复杂，交给低成本模型风险高。

#### C1. 创建 sudoers  drop-in（需 root，先向用户索取 sudo 密码）
把下面内容用 Write 工具写成**本地临时文件** `deploy/tmp-gwrestart.sudoers`（LF 结尾），scp 到主机 `/tmp/`，再在一个 root 脚本里安装：
```
TJ ALL=(root) NOPASSWD: /usr/bin/docker restart smart-home-gateway
```
root 脚本（`/tmp/rootops-c.sh`）内容：
```bash
#!/bin/bash
set -e
sed -i 's/\r$//' /tmp/tmp-gwrestart.sudoers
install -m 0440 -o root -g root /tmp/tmp-gwrestart.sudoers /etc/sudoers.d/smarthome-gw-restart
visudo -c
echo SUDOERS_OK
```
执行（`PW` 是用户当次会话给的密码，**不要写进任何文件**，只在命令里用变量）：
```bash
printf '%s\n' "$PW" | ssh TJ@192.168.31.164 'sudo -S -p "" bash /tmp/rootops-c.sh'
```
**安全阀**：`visudo -c` 必须输出 OK。若报错，立刻 `sudo rm -f /etc/sudoers.d/smarthome-gw-restart` 并停下报告（只删这一个自己刚建的文件）。
做完后删除本地 `deploy/tmp-gwrestart.sudoers`（这是本次自己创建的临时文件，可删）。

#### C2. 验证免密重启生效（会重启网关，停机约 45 秒）
```bash
ssh TJ@192.168.31.164 'sudo -n /usr/bin/docker restart smart-home-gateway && echo RESTART_OK; sleep 50; curl -s -o /dev/null -w "health=%{http_code}\n" http://127.0.0.1:8090/actuator/health; curl -sk -o /dev/null -w "tls8443=%{http_code}\n" https://127.0.0.1:8443/actuator/health'
```
验收：`RESTART_OK`、`health=200`、`tls8443=200`。

#### C3. 改写 acme.sh 的 reloadcmd（TJ 用户，无需 sudo，**不重新签发**）
```bash
ssh TJ@192.168.31.164 '~/.acme.sh/acme.sh --install-cert -d j3160-x7k2m9.dns.army --key-file /vol1/smarthome/secrets/tls.key --fullchain-file /vol1/smarthome/secrets/fullchain.pem --reloadcmd "openssl pkcs12 -export -in /vol1/smarthome/secrets/fullchain.pem -inkey /vol1/smarthome/secrets/tls.key -out /vol1/smarthome/secrets/gateway.p12 -passout file:/vol1/smarthome/secrets/keystore.pw && chmod 600 /vol1/smarthome/secrets/gateway.p12 && sudo -n /usr/bin/docker restart smart-home-gateway"'
```
注意：`keystore.pw` 内容不变，所以 `gateway/.env` 里的 `SSL_KEYSTORE_PASSWORD` 不用改。

#### C4. 演练续期链路（**禁止 --force**）
手动执行一次 reloadcmd 的等价命令，确认 p12 重新生成 + 容器重启 + TLS 正常：
```bash
ssh TJ@192.168.31.164 'ls -l --time-style=+%F_%T /vol1/smarthome/secrets/gateway.p12; openssl pkcs12 -export -in /vol1/smarthome/secrets/fullchain.pem -inkey /vol1/smarthome/secrets/tls.key -out /vol1/smarthome/secrets/gateway.p12 -passout file:/vol1/smarthome/secrets/keystore.pw && chmod 600 /vol1/smarthome/secrets/gateway.p12 && sudo -n /usr/bin/docker restart smart-home-gateway && echo RELOAD_OK; sleep 50; ls -l --time-style=+%F_%T /vol1/smarthome/secrets/gateway.p12; curl -sk -o /dev/null -w "tls8443=%{http_code}\n" https://127.0.0.1:8443/actuator/health; echo | openssl s_client -connect 127.0.0.1:8443 -servername j3160-x7k2m9.dns.army 2>/dev/null | openssl x509 -noout -subject -dates'
```
再核对 conf 里的 reloadcmd 已更新（base64 要解码看）：
```bash
ssh TJ@192.168.31.164 'grep -h "^Le_ReloadCmd=" ~/.acme.sh/j3160-x7k2m9.dns.army*/j3160-x7k2m9.dns.army.conf | sed -e "s/.*__ACME_BASE64__START_//" -e "s/__ACME_BASE64__END_.*//" | base64 -d; echo'
```

**验收标准**
1. `RELOAD_OK`，p12 的 mtime 变成刚才
2. `tls8443=200`，证书 subject 仍是 `CN=j3160-x7k2m9.dns.army`，有效期未变（没被重新签发）
3. 解码后的 reloadcmd 里是 `sudo -n /usr/bin/docker restart smart-home-gateway`，**不再有** `RESTART_SKIPPED`
4. `Le_NextRenewTime` 仍是 `1801152789` 附近（没被重置）

**回滚**：`sudo rm -f /etc/sudoers.d/smarthome-gw-restart`，并把 reloadcmd 改回原 compose 版本（原文见第 2 节）。

---

### 步骤 D：Funnel 链路加固（任务 #7）

#### D1. 先只读摸清现状（需 sudo）
```bash
ssh TJ@192.168.31.164 'sudo docker exec tailscale tailscale version; echo "--- funnel ---"; sudo docker exec tailscale tailscale funnel status; echo "--- serve ---"; sudo docker exec tailscale tailscale serve status; echo "--- self ---"; sudo docker exec tailscale tailscale status --json | head -c 3000'
```
从输出里记录：
- Funnel 的对外路径映射（已知 `funnelPrefix=/app`，公网域名 `https://n1-ha.tailbd9532.ts.net`）
- `Self.KeyExpiry`（节点密钥过期时间）、`Self.Online`
- 当前 https 端口与后端目标（应为 `http://127.0.0.1:8090` 一类）

**这一步只读。看清之前不要执行任何修改命令。**

#### D2. 写幂等重申脚本，挂到 **root** cron（避免再加 sudoers 条目）
新建 `deploy/funnel-keep.sh`，逻辑：
1. `docker exec tailscale tailscale funnel status` 取当前配置
2. 与"期望配置"比对（期望值来自 D1 实测，写成脚本顶部的变量，**不要凭空猜**）
3. 不一致才执行 D1 确认过的那条 `tailscale funnel ...` 重申命令；一致就只记一行 OK
4. 顺带检查 `Self.KeyExpiry`：若距今 < 30 天，日志打 `WARN key expiry soon`
5. 日志 `/vol1/smarthome/logs/funnel.log`，`tail -n 400` 截断（照抄 ddns 脚本写法）
6. **只用 `funnel` 子命令，绝不出现 `serve`、`up`、`logout`**

部署到 `/vol1/smarthome/scripts/funnel-keep.sh`（scp + `sed -i 's/\r$//'` + chmod 755），然后加进 **root** crontab `*/10`。
追加 cron 必须保留原有任务（root 现有 v6-firewall `*/5` + `@reboot`）：
```bash
( crontab -l 2>/dev/null; echo '*/10 * * * * /vol1/smarthome/scripts/funnel-keep.sh >/dev/null 2>&1' ) | crontab -
crontab -l
```
（在 root 脚本里执行；`2>/dev/null` 不能省，否则空 crontab 会报错中断。）

#### D3. 节点密钥过期处理
- 若 D1 显示 `KeyExpiry` 为空/零 → 已禁用过期，把结论写进配置总账即可。
- 若有具体日期 → **CLI 无法禁用**，必须请用户在 Tailscale 管理台做一次性操作：
  `Machines → n1-ha → 右侧 ⋯ → Disable key expiry`
  给用户这句话即可，不要尝试用 CLI 绕过。做完后重新跑 D1 确认 `KeyExpiry` 消失。

**验收标准**
1. `funnel-keep.sh` 连跑两次：第一次可能重申，第二次必须"无变更"（幂等）
2. `funnel status` 与 D1 记录一致，路径没丢
3. 外网侧：`funnel_nav=302`（Location 指向直连域名）、`funnel_api=200`、`lan=200` 三项无回归
4. root crontab 里 v6-firewall 两条 + funnel-keep 一条都在
5. key 过期状态已记录，或已明确告知用户去管理台操作

** Funnel 侧验证命令（在主机上跑，模拟外网入口）**
```bash
curl -s -o /dev/null -w "funnel_nav=%{http_code} loc=%{redirect_url}\n" -H "Accept: text/html" https://n1-ha.tailbd9532.ts.net/app/
curl -s -o /dev/null -w "funnel_api=%{http_code}\n" https://n1-ha.tailbd9532.ts.net/app/api/public/ingress
curl -s -o /dev/null -w "lan=%{http_code}\n" http://127.0.0.1:8090/actuator/health
```

---

### 步骤 E：外网真实实测（任务 #8 收尾）

#### E1. Windows 本机（若本机有 IPv6 才有效）
```bash
curl -sS -o /dev/null -w "code=%{http_code} ssl_verify=%{ssl_verify_result} time=%{time_total}\n" https://j3160-x7k2m9.dns.army:8443/actuator/health
curl -sS -I https://j3160-x7k2m9.dns.army:8443/ | head -5
```
验收：`code=200`、`ssl_verify=0`（证书链校验通过）。若超时且本机无 IPv6，属正常，转 E2。

#### E2. 手机浏览器（**关 WiFi，用移动数据**，这是真外网）
1. 打开 `https://n1-ha.tailbd9532.ts.net/app`
2. 期望：地址栏跳到 `https://j3160-x7k2m9.dns.army:8443/`，页面正常加载、证书无告警
3. 记录：跳转耗时、首屏耗时、是否被拦/是否跳到外部浏览器

#### E3. APP 实测（同一台手机，移动数据）
冷启动 APP → 登录 → 首页统计 → 设备页 → 文件页缩略图 → 视频播放 → 下载一个文件。
**重点观察 ≤build 7 的壳是否允许导航到 `dns.army` 外部域名**（`allowNavigation` 白名单未知，这是本方案唯一未验证的兼容点）。
- 若壳把 302 拦下或甩到外部浏览器 → **停下报告**，候选对策是服务端按 UA 分层（识别壳 UA 时不 302，继续走 Funnel），但**不要自行实施**，先让用户决定。
- 若一切正常 → 记录壳版本号与结论。

#### E4. 前端兜底 JS 验证（不停生产服务）
`frontend/src/ingressFallback.js` 的逻辑是：仅当 `location.hostname` 等于直连域名时，给 `window.fetch` 打补丁，同源 `/api/` **连续 3 次**失败 → `location.replace(funnelBase + '/app' + pathname + search)`。
验证方式：手机/浏览器停在直连域名页面，用开发者工具把网络切成 offline 或阻断 `/api/`，触发 3 次请求，确认跳回 Funnel。
**不要为了造失败去停网关容器。** 若无法在真机造失败，就做代码走查 + 记录"未真机验证"，不要谎报通过。

#### E5. 前缀轮换演练
本次主机重启已天然完成（步骤 A）。**不要再主动重启路由器**（会断全家网络），除非用户明确要求。

**产出**：一张结果表（路径 / 期望 / 实测 / 结论），任何一项失败就停下报告。

---

### 步骤 F：配置总账文档（任务 #9，用户明确要求）

**位置（必须在 git 仓库外）**：
`C:\Users\Admin\.qoder\projects\D--qoderWorkSpace-smart-home-gateway\配置总账.md`

**章节结构**
1. 主机与系统：J3160 fnOS（hostname membank）、TJ@192.168.31.164、31.x 有线双地址、WiFi 备份已停用、N1 已退役且唯一性配置已移交
2. 网络：光猫/小米路由 PPPoEv6、**PD 前缀每次重启轮换**、稳定 IID `2e0:70ff:fe89:2c5e`、IPv6 防火墙策略（路由关墙 + 主机 GUARD6 精准放行 8090/8443）、MSS 钳制 1400
3. 域名与证书：dynv6 账号 `18700889044@163.com`、zone `j3160-x7k2m9.dns.army`、token（值 + 主机路径 `/vol1/smarthome/secrets/dynv6.token`）、CA=ZeroSSL（**为什么不用 LE：dns.army 共享后缀限流**）、续期 cron、下次续期时间、acme.sh 来源=gitee 作者镜像
4. Tailscale：tailnet `tailbd9532`、节点名 `n1-ha`、Funnel 公网域名与路径映射、容器与状态目录、node key 过期状态、管理台账号
5. 服务与端口：8090 网关 HTTP / 8443 网关 HTTPS / 8123 HA / 1883 MQTT / 9001 Z2M / 5244 AList
6. 账号密码表：已知的填（如 AList admin、HA、MQTT、GitHub、dynv6），**未知的标"待用户提供 / 密码管理器"，不要编造**
7. 机密文件位置与权限：`/vol1/smarthome/secrets/*`（600）、`/vol1/smarthome/gateway/.env`（含 `SSL_KEYSTORE_PASSWORD`）
8. cron 清单：root（v6-firewall `*/5` + `@reboot`、funnel-keep `*/10`）、TJ（ddns `*/5`、acme `16 3,9,15,21`）
9. 部署与回滚速查：第 4 节内容摘要
10. 已知限制与死角：Funnel 挂 + 人在外网 + 旧壳（用户已接受）；≤build7 allowNavigation 未验证；证书续期依赖 C1 的免密重启

**硬规则**
- 文件开头写明"敏感文件：含明文口令，禁止提交 git、禁止分享、禁止贴进聊天"。
- **不记录 J3160 root/sudo 密码**（用户明确要求用完即弃）。
- 需要读主机上的机密值时用只读命令（TJ 拥有这些 600 文件，可直接 cat），但**不要把值打印到会话输出里**再抄——直接在主机侧生成片段或用重定向，尽量减少明文 exposure。若必须读取，读完即写入总账，不在汇报里复述。
- 完成后在 `MEMORY.md` 加一行索引。**注意索引已接近 200 行上限**：加行前先合并重复的 tailscale 条目（`tailscale-funnel.md` / `tailscale-funnel-2.md` / `tailscale-serve-funnel.md` / `tailscale-serve-funnel-2.md` 有重叠），保持总行数不超 200。

---

### 步骤 G（可选，**必须先问用户**）：APP build 9

 only 在服务端稳定验证通过后做，用户表态"版本可随意迭代只要整体有益"。
1. 先定位壳工程（不在本仓库，参考记忆 `smart-home-app-apk-download-smarthome-apk-funnel-ipv6-only.md`、`app-build-7.md`、`windows-capacitor-apk.md`）
2. 读 `capacitor.config.*` 的 `allowNavigation` 与 MainActivity，确认 ≤build7 是否会拦外部域名（这也是 E3 的答案来源）
3. build 9 改动：壳冷启动探测候选加入固定域名 `https://j3160-x7k2m9.dns.army:8443`（省一跳 Funnel、闭合新壳死角）+ 把该域名加进 `allowNavigation`
4. 构建、上传分发（`/download/SmartHome.apk`）、验证更新弹窗链路

**不要在本轮主动做 G**，除非用户点头。

---

## 4. 构建与部署标准流程（唯一正确姿势）

### 4.1 本地构建（Git Bash，工作目录 `D:/qoderWorkSpace/smart-home-gateway`）
```bash
cd "D:/qoderWorkSpace/smart-home-gateway/frontend" && npm run build > ../fe-build.log 2>&1; RC=$?; echo "FE_RC=$RC"; [ $RC -eq 0 ] || tail -30 ../fe-build.log
cd "D:/qoderWorkSpace/smart-home-gateway" && JAVA_HOME="D:/new/jdk" mvn -DskipTests package > build.log 2>&1; RC=$?; echo "BE_RC=$RC"; [ $RC -eq 0 ] || tail -40 build.log
ls -l target/smart-home-gateway-0.1.0-SNAPSHOT.jar
```
- 前端 vite `outDir=../src/main/resources/static`、`emptyOutDir=true`、`base='./'` → **必须先构建前端再打 jar**，否则 jar 里是旧页面。
- 判断前端是否真的进 jar：`unzip -l target/*.jar | grep -c "static/assets/"`，或部署后 `curl -s localhost:8090/ | grep -o 'index-[A-Za-z0-9_-]*\.js'` 比对哈希。

### 4.2 部署到 J3160
```bash
# 1) 备份现网 jar（回滚用）
ssh TJ@192.168.31.164 'cp /vol1/smarthome/gateway/app.jar /vol1/smarthome/gateway/app.jar.bak && echo BACKUP_OK'
# 2) 传新 jar
scp target/smart-home-gateway-0.1.0-SNAPSHOT.jar TJ@192.168.31.164:/tmp/app-new.jar
ssh TJ@192.168.31.164 'cp /tmp/app-new.jar /vol1/smarthome/gateway/app.jar && echo JAR_COPIED'
# 3) recreate（需 sudo，用 root 脚本 + stdin 密码）
printf '%s\n' "$PW" | ssh TJ@192.168.31.164 'sudo -S -p "" docker compose -f /vol1/smarthome/compose.yaml up -d --force-recreate gateway'
# 4) 等启动再验证
ssh TJ@192.168.31.164 'sleep 50; curl -s -o /dev/null -w "health=%{http_code}\n" http://127.0.0.1:8090/actuator/health; curl -s http://127.0.0.1:8090/api/public/ingress; echo; curl -sk -o /dev/null -w "tls8443=%{http_code}\n" https://127.0.0.1:8443/actuator/health'
```
**只改了主机脚本（ddns / funnel-keep / v6-firewall）时不需要重建 jar、不需要 recreate**，scp + chmod + 手动跑一次即可。

### 4.3 关键配置项（`gateway/.env`，改完必须 recreate 才生效）
```
INGRESS_DIRECT_URL=https://j3160-x7k2m9.dns.army:8443
INGRESS_FUNNEL_BASE=https://n1-ha.tailbd9532.ts.net
INGRESS_FUNNEL_HOST_SUFFIX=.ts.net
INGRESS_REDIRECT_ENABLED=true
INGRESS_HEALTH_IFACE=enp2s0
INGRESS_TLS_PORT=8443
INGRESS_TLS_KEYSTORE=/app/secrets/gateway.p12
SSL_KEYSTORE_PASSWORD=<keystore.pw 的内容>
```
compose 里 gateway 必须有 `- /vol1/smarthome/secrets:/app/secrets:ro`。

### 4.4 302 门控的触发条件（`IngressRedirectFilter`，改之前先读懂）
全部满足才 302：`directHealthy==true` → Host 以 `.ts.net` 结尾 → 方法是 GET → URI 不以 `/api/`、`/assets/`、`/download/`、`/actuator/`、`/icons/`、`/ws` 开头 → 无静态文件扩展名 → 且（URI 是 `/` 或 `.html` 结尾，或 `Accept` 含 `text/html`）。
即：**只跳 HTML 导航，API/静态资源/下载一律不跳**（避免 CORS 与断链）。

---

## 5. 回滚方案

| 改了什么 | 怎么回滚 |
|---|---|
| 网关 jar | `cp /vol1/smarthome/gateway/app.jar.bak /vol1/smarthome/gateway/app.jar` 再 recreate |
| 302 跳转 | `gateway/.env` 设 `INGRESS_REDIRECT_ENABLED=false` + recreate（Funnel 恢复原样直供） |
| 8443 TLS | `gateway/.env` 设 `INGRESS_TLS_KEYSTORE=`（空）+ recreate（特性自动关闭，8090 不受影响） |
| sudoers drop-in | `sudo rm -f /etc/sudoers.d/smarthome-gw-restart`（只删这一个文件） |
| acme reloadcmd | 用 `--install-cert` 改回原 compose 版本（原文见第 2 节） |
| ddns / funnel-keep 脚本 | 保留上一版副本再覆盖；cron 条目用 `crontab -l` 核对后精确删除自己加的那行 |
| 前端兜底 JS | 从 `main.jsx` 移除 import + 重新构建部署 |

**任何回滚都不要动 `/mnt/usb` 与共享空间数据。**

---

## 6. 完成定义（Definition of Done）

- [ ] A：真实前缀轮换事件下，自愈链在 ≤10 分钟内恢复 `directHealthy=true`，并记录追平耗时
- [ ] B：ddns 日志 rc 真实可信，失败有重试，负向测试通过
- [ ] C：`sudo -n docker restart smart-home-gateway` 可用；reloadcmd 已改；演练后 p12 更新且 TLS 正常；证书未被重新签发
- [ ] D：funnel-keep 幂等、root cron 就位、三项入口无回归、key 过期状态已记录或已告知用户
- [ ] E：外网结果表填完（Windows / 手机浏览器 / APP / 兜底 JS），≤build7 兼容性有明确结论
- [ ] F：配置总账写在仓库外、不含 root 密码、MEMORY.md 索引已加且 ≤200 行
- [ ] 记忆 `j3160-ipv6-app.md` 更新为最新状态（含本次轮换实测数据、新修的 BUG、剩余死角）
- [ ] 任务 #7 #8 #9 状态更新为 completed
- [ ] G 未做（除非用户点头）

**最后向用户汇报**：改了什么、验证结果表、剩余风险与死角、是否需要发 build 9。汇报里**不要出现任何明文密码**。
