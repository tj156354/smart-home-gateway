#!/usr/bin/env bash
# deploy-web.sh -- 纯前端/jar 热替换 + recreate + 回验（不动存储挂载，用于只改网页包的修复）
set -x
cp /tmp/app-new.jar /vol1/smarthome/gateway/app.jar && echo JAR_COPIED
cd /vol1/smarthome || exit 1
docker compose up -d --force-recreate gateway 2>&1 | tail -2
sleep 40
curl -s -o /dev/null -w 'health=%{http_code}\n' localhost:8090/actuator/health
curl -s localhost:8090/ | grep -o 'index-[A-Za-z0-9_-]*\.js' | head -1
echo DEPLOY_WEB_DONE
