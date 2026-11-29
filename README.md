# MCOC 辅助 · 更新源

一键包从这里拉取最新脚本。

## 下载

| 文件 | 说明 |
|---|---|
| **[MCOC-helper-v2.2.apk](https://github.com/vitcdoomer/mcoc-mod/releases/latest)** | 一键包（33.09 MB），含 frida-inject + hook 脚本 + 注入守护 |
| `version.json` | 版本号 + 更新说明（客户端只比对 `version` 整数） |
| `mcoc_menu.js` | 注入脚本（Frida，设备端 `/data/local/tmp/mcoc_menu.js`） |
| `mcoc_watch.sh` | 注入守护（设备端 `/data/local/tmp/mcoc_watch.sh`） |
| `apk-src/` | 一键包源码（Java + Manifest），可用 `tools/build_apk.ps1` 重打包 |

raw 地址：

```
https://raw.githubusercontent.com/vitcdoomer/mcoc-mod/main/
```

## 安装

1. 手机已 root（Magisk / KernelSU / APatch 均可），arm64-v8a，Android 10+
2. 安装 `MCOC-helper-v2.2.apk` → 授权悬浮窗 → 点「开始安装」
3. 打开游戏，左上角出现 `M` 悬浮球即生效；点球展开倍率面板（0.1 步进）

## 更新记录

**v2.2 — 2026-11-29**

- **悬浮窗自动恢复**：覆盖安装会杀掉进程（`exit-info` 里 `reason=16 (PACKAGE UPDATED)`），
  前台服务跟着没了、悬浮球消失。现在 `BootReceiver` 同时监听
  `ACTION_MY_PACKAGE_REPLACED`，装完包自己把服务拉起来；打开 App 也会自动拉起（`autoStartOverlay`）。
- **App 侧改用常驻 su 会话**：之前每 30 秒起一个 `su -c`，Magisk 会反复弹授权提示；
  现在只开一个 `su` 管道，每 30 秒往里写一条幂等命令，授权只弹一次。
**v2.1 — 2026-11-29**

- `mcoc_watch.sh` 增加**锁自愈**：锁目录被外部删除时自动重建；锁被其他实例持有时主动退出。
- 一键包重新打包（v2.1 assets + FloatService 存活巡检），签名不变，可直接覆盖安装。

**v2 — 2026-11-29**

- **偏移自愈**：敌我判据不再硬编码 `Controls @ 1432`，改为运行时枚举
  `UltimatePlayerController` 的字段、按类型 `UltimateControls` 定位
  （实测该字段是 `<Controls>k__BackingField`），解析不到才回退 1432。
- **重复 hook 保护**：注入后先检查 `ApplyDamageInternal` 函数头是否已被改成跨模块跳转，
  是则放弃。同一函数被挂两层 trampoline 会互相覆写，游戏执行到该函数时触发
  `SIGILL`（信号 4）——表现就是启动闪退 / 黑屏。
- **守护单实例**：`mkdir` 原子锁 + 注入互斥锁 + 真实 `rc`/错误关键字判定 + 失败重试。
- **App 侧巡检**：`FloatService` 每 30 秒幂等拉一次守护，废弃 `ps -A | grep mcoc_watch`
  这种判断（shell 看不到 root 进程，且会匹配到自己的命令行）。
- 默认倍率改回 1.0（v1 配置缺失时会静默 ×3）；移除 mod APK 路线的死代码。

**v1 — 2026-11-27**

- 初始版本：攻击 ×N / 受伤 ÷N，按 `Controls` 字段区分敌我。

## 设备端布局

```
/data/local/tmp/frida-inject      注入器（arm64，755）
/data/local/tmp/mcoc_menu.js      hook 脚本
/data/local/tmp/mcoc_watch.sh     注入守护（单实例锁）
/data/local/tmp/mcoc_cfg.txt      倍率配置，格式 atk=3.0 def=3.0
/data/local/tmp/mcoc_hook.log     hook 运行日志（排查第一入口）
/data/local/tmp/mcoc_inject.log   注入守护日志
```

## 为什么守护必须单实例

两份以上 `mcoc_watch.sh` 同时运行时，会同时对同一个 pid 调 `frida-inject`；
第二个 agent 覆写第一个的 inline hook，游戏执行到被 hook 的函数直接 `SIGILL`。
2026-11-28 晚上连续闪退 7 次、11-29 中午再一次，全是这个原因（`dumpsys activity
exit-info` 里 `reason=2 (SIGNALED) status=4`）。
v2 起用 `mkdir` 原子锁保证全局只有一个 watcher 真正工作，其余立即退出。
