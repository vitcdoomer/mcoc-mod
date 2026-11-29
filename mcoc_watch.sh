#!/system/bin/sh
# ============================================================
# mcoc_watch.sh v2.1 —— 单实例注入守护（含锁自愈）
#
# 修复 v1 的三个致命问题：
#  1) 允许多份同时运行 → 对同一进程并发 frida 注入 → 第二个 agent 覆写第一个
#     的 inline hook trampoline → 游戏执行到被 hook 的函数时 SIGILL(信号 4) →
#     启动即闪退 / 黑屏。实测 733 次注入尝试里有单个 pid 被注入 14 次。
#  2) `echo "inject rc=$?"` 取的是上一条 chmod 的返回值，永远 0，失败被掩盖。
#  3) 注入失败也写 pid 标记 → 直到游戏重启才会重试。
#
# v2 行为：
#  - mkdir 原子锁，全局只有一个 watcher 真正工作，其余立即退出
#  - 注入前等进程稳定 2 秒，pid 变了就重来
#  - 捕获注入器输出，识别错误关键字，失败不写标记 + 5 秒后重试
#  - 注入调用本身再加一层 .injecting 锁，防止手工注入撞车
# ============================================================

PKG=com.kabam.marvelbattle
INJECTOR=/data/local/tmp/frida-inject
SCRIPT=/data/local/tmp/mcoc_menu.js
MARK=/data/local/tmp/mcoc_injected_pid
LOCK=/data/local/tmp/mcoc_watch.lock
INJLOCK=/data/local/tmp/.injecting
LOG=/data/local/tmp/mcoc_inject.log
SELF=$$

log() { echo "[$(date)] $*" >> "$LOG"; }

# ---------- 单实例锁 ----------
if ! mkdir "$LOCK" 2>/dev/null; then
  OLD=$(cat "$LOCK/pid" 2>/dev/null)
  if [ -n "$OLD" ] && kill -0 "$OLD" 2>/dev/null; then
    log "duplicate watcher $$ exit (owner=$OLD)"
    exit 0
  fi
  # 锁目录残留但持有者已死 → 接管
  rm -rf "$LOCK"
  if ! mkdir "$LOCK" 2>/dev/null; then
    log "duplicate watcher $$ exit (lock race)"
    exit 0
  fi
fi
echo "$SELF" > "$LOCK/pid"
trap 'rm -rf "$LOCK"' EXIT INT TERM HUP

echo -1000 > /proc/self/oom_score_adj 2>/dev/null
log "watcher start pid=$SELF (v2.1, single-instance)"

while true; do
  PID=$(pidof $PKG)
  if [ -z "$PID" ]; then
    rm -f "$MARK"
    sleep 2
    continue
  fi

  OLD=$(cat "$MARK" 2>/dev/null)
  if [ "$OLD" = "$PID" ]; then
    sleep 2
    continue
  fi

  # 等进程稳定，避免启动瞬间注入
  sleep 2
  PID2=$(pidof $PKG)
  if [ "$PID2" != "$PID" ] || [ -z "$PID2" ]; then
    continue
  fi

  # 注入锁：同一时刻只允许一个注入器
  if ! mkdir "$INJLOCK" 2>/dev/null; then
    sleep 2
    continue
  fi

  OUT=/data/local/tmp/.inject_out.$$
  log "injecting into pid $PID"
  $INJECTOR -p "$PID" -s "$SCRIPT" -e > "$OUT" 2>&1
  RC=$?
  cat "$OUT" >> "$LOG" 2>/dev/null

  FAIL=0
  [ "$RC" -ne 0 ] && FAIL=1
  grep -q "Unable to write remote memory" "$OUT" 2>/dev/null && FAIL=1
  grep -q "Agent connection closed unexpectedly" "$OUT" 2>/dev/null && FAIL=1
  grep -q "Process not found" "$OUT" 2>/dev/null && FAIL=1
  grep -q "unable to find process" "$OUT" 2>/dev/null && FAIL=1
  rm -f "$OUT"
  rmdir "$INJLOCK" 2>/dev/null

  if [ "$FAIL" -eq 0 ]; then
    echo "$PID" > "$MARK"
    chmod 644 "$MARK"
    log "inject ok pid=$PID rc=$RC"
  else
    rm -f "$MARK"
    log "inject FAILED pid=$PID rc=$RC, retry in 5s"
    sleep 5
  fi

  # 锁自愈：锁目录被外部删掉（例如手工 rm -rf）就重新占住，
  # 被别人抢走就主动退出，避免两份 watcher 同时注入
  if [ ! -d "$LOCK" ]; then
    mkdir "$LOCK" 2>/dev/null && echo "$SELF" > "$LOCK/pid" && log "lock re-created pid=$SELF"
  else
    CUR=$(cat "$LOCK/pid" 2>/dev/null)
    if [ -n "$CUR" ] && [ "$CUR" != "$SELF" ] && kill -0 "$CUR" 2>/dev/null; then
      log "lost lock to $CUR, exit pid=$SELF"
      trap - EXIT INT TERM HUP
      exit 0
    fi
  fi

  sleep 2
done
