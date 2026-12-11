#!/usr/bin/env bash
# Spring Session JDBC 本地验证脚本（Git Bash 下运行）
set -euo pipefail

BASE="${BASE:-http://127.0.0.1:8080}"
MYSQL="/c/Program Files/MySQL/MySQL Server 8.0/bin/mysql.exe"
DB="spring_session_demo"
CJAR="$(mktemp)"
trap 'rm -f "$CJAR"' EXIT

echo "===== 1. 首次请求：创建会话 ====="
curl -s -i -c "$CJAR" "$BASE/session/info" | grep -iE '^(HTTP|Set-Cookie|\{)'

echo
echo "===== 2. 写入属性 ====="
curl -s -b "$CJAR" "$BASE/session/set?key=user&value=zhangsan"
echo

echo "===== 3. 计数器连续 +1（验证跨请求保持）====="
curl -s -b "$CJAR" "$BASE/session/incr"
echo
curl -s -b "$CJAR" "$BASE/session/incr"
echo

echo "===== 4. 读取属性 ====="
curl -s -b "$CJAR" "$BASE/session/get?key=user"
echo

echo "===== 5. Cookie ====="
grep -v '^#' "$CJAR" || true

echo
echo "===== 6. 数据库落库情况 ====="
if [ -x "$MYSQL" ]; then
  "$MYSQL" -uroot -proot -D "$DB" -e \
    "SELECT SESSION_ID, FROM_UNIXTIME(CREATION_TIME/1000) AS created, MAX_INACTIVE_INTERVAL FROM spring_session; SELECT SESSION_PRIMARY_ID, ATTRIBUTE_NAME FROM spring_session_attributes;" 2>/dev/null
else
  echo "未找到 mysql 客户端：$MYSQL"
fi

echo
echo "===== 7. 重启应用后验证（手工）====="
echo "停止应用并重启，然后携带上面的 SESSION Cookie 调用 /session/info，"
echo "若 sessionId 与属性保持不变，说明会话已与 JVM 解耦。"
