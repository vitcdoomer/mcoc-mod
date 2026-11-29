# MCOC 辅助 · 更新源

一键包从这里拉取最新 hook 脚本。

| 文件 | 说明 |
|---|---|
| `version.json` | 版本号 + 更新说明（客户端只比对 `version` 整数） |
| `mcoc_menu.js` | 注入脚本（Frida，设备端 `/data/local/tmp/mcoc_menu.js`） |
| `mcoc_watch.sh` | 注入守护（设备端 `/data/local/tmp/mcoc_watch.sh`） |

raw 地址：

```
https://raw.githubusercontent.com/vitcdoomer/mcoc-mod/main/
```

## 更新记录

**v2 — 2026-11-29**

- **偏移自愈**：敌我判据不再硬编码 `Controls @ 1432`，改为运行时枚举 `UltimatePlayerController`
  的字段、按类型 `UltimateControls` 定位，解析不到才回退到 1432。游戏更新导致偏移漂移时不会直接失效。
- **重复 hook 保护**：注入后先检查 `ApplyDamageInternal` 函数头是否已被改成跨模块跳转。
  如果是，说明这个进程已被另一个 agent 挂过，本脚本直接放弃 —— 同一函数被挂两层会互相覆写
  trampoline，游戏执行到该函数时触发 `SIGILL`（信号 4），表现就是启动闪退 / 黑屏。
- **默认倍率改回 1.0**：v1 在配置文件缺失时会静默按 ×3 生效，容易把"没配也有效果"误判成 hook 正常。
- **移除 mod APK 路线死代码**：删掉启动 `com.rea.modmenu.ModMenuService` 的那段（该类在官方版里不存在）。

**v1 — 2026-11-27**

- 初始版本：攻击 ×N / 受伤 ÷N，按 `Controls` 字段区分敌我。

## 设备端布局

```
/data/local/tmp/frida-inject      注入器（arm64，755）
/data/local/tmp/mcoc_menu.js      本仓库的 hook 脚本
/data/local/tmp/mcoc_watch.sh     注入守护（单实例锁）
/data/local/tmp/mcoc_cfg.txt      倍率配置，格式 atk=3.0 def=3.0
/data/local/tmp/mcoc_hook.log     hook 运行日志（排查第一入口）
/data/local/tmp/mcoc_inject.log   注入守护日志
```

## 守护脚本的坑（v2 已修）

`mcoc_watch.sh` 必须**单实例**。同时存在两份以上时，两份会同时对同一个 pid 调
`frida-inject`，第二个 agent 覆写第一个的 inline hook，游戏立刻 `SIGILL`。
v2 用 `mkdir` 原子锁保证全局只有一个 watcher 真正工作，其余立即退出。
