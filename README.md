# 锤男辅助 · 更新源

一键包从这里拉取最新脚本。

## 下载

| 文件 | 说明 |
|---|---|
| **[MCOC-helper-v3.1.6.apk](https://github.com/vitcdoomer/mcoc-mod/releases/latest)** | 一键包（33.17 MB）：含 frida-inject + hook 脚本 v3.6 + 注入守护 + 激活码 |
| `version.json` | 版本号 + 更新说明（客户端只比对 `version` 整数，当前 36） |
| `mcoc_menu.js` | 注入脚本（Frida，设备端 `/data/local/tmp/mcoc_menu.js`，v3.6） |
| `mcoc_watch.sh` | 注入守护（设备端 `/data/local/tmp/mcoc_watch.sh`） |
| `apk-src/` | 一键包源码（Java + Manifest），可用 `tools/build_apk.ps1` 重打包 |

raw 地址：

```
https://raw.githubusercontent.com/vitcdoomer/mcoc-mod/main/
```

## 安装（v3.0.0 起）

1. 手机已 root（Magisk / KernelSU / APatch 均可，只要 `su` 可用），arm64-v8a，Android 10+
2. 安装 `MCOC-helper-v3.1.6.apk`
3. 打开 App，在输入框填**激活码**，点「激活」
   - 一码一机；有效期 = 首次激活 + N 天（服务端计算）
   - 激活后台与 JJC 共用：`https://d.vitcgpto.dpdns.org/zhuanan/`
   - 管理员后台：`https://d.vitcgpto.dpdns.org/zhuanan/admin`（生成时前缀建议填 `MC`）
4. 点「安装锤男辅助」：自动用 root 授予悬浮窗、加电池白名单、释放依赖、启动守护与悬浮面板
5. 打开游戏，左上角出现 `M` 悬浮球即生效（默认倍率 1.0，点球展开调；自动攻击按钮：关 / 原生 / 触摸）

> 未激活 / 过期 / 被作废时：守护不会启动，倍率强制归 1.0 且 auto=0 —— 面板仍可见但无效果。

## 更新记录

**v3.1.6 — 2026-12-27**

- **修复：关闭自动攻击后仍自动攻击**。根因：旧脚本关闭时只还原 `_debugAutoFightEnabled` 字节，从未关闭游戏自身的 AutoFight 状态。v3.6 在 auto 从 1 切到 0/2 时用同一组参数调用 `ToggleAutoFightActive(modes, mode, false)`，日志输出 `af-off3 ... exc:"0x0"`；实测关闭后敌人受击计数不再增长，角色停止自动攻击
- APK 内置 hook 脚本升级到 **v3.6**（`HOOK_VERSION_INT=36`）；安装时若 `/data/local/tmp` 已有更新版本脚本则保留不覆盖；检查更新成功提示改为「重启游戏后生效」
- 版本号 3.1.6 / versionCode 28
**v3.0.0 — 2026-12-27**

- **激活码**：接入 `License.java`，复用爪男竞技场的激活后台（`/api/activate`、`/api/check`）
  - 一码一机，有效期首次激活后 N 天；token/expires_at 存本地偏好，服务器时间偏移防改时钟
  - 离线时退回本地有效期；被作废/设备不匹配/过期会清 token 并停守护
  - 激活码容错：少输横线、小写也能识别（去掉非字母数字后按 XXXX-XXXX-XXXX 重新分组）
  - 守护与悬浮面板每 30 分钟在线校验一次 token；失效立即倍率归零、停触摸、停守护
- **root 自动配置**：`doInstall` 先用 `cmd appops set … SYSTEM_ALERT_WINDOW allow` 自动授予悬浮窗，失败才跳系统设置页；同时加 `deviceidle` 白名单、`RUN_ANY_IN_BACKGROUND allow`
- **不再依赖 Magisk 模块**：移除旧 `mcoc_auto` 模块，统一走 BootReceiver + 前台服务 + 30 秒巡检（Magisk / KernelSU / APatch 通用，也避免模块绕过激活门禁）
- **启动页自检**：Root / 悬浮窗 / 已安装脚本版本 / 激活状态 / 守护 / 游戏版本 / 机型 ABI 一目了然
- **版本号修正**：安装后写入内置脚本版本 34（原来写死 1，点「检查更新」会误判并把 v3.4 降级成 v2.0）；远端 `version.json` 已同步为 34，`mcoc_menu.js` 已更新为 v3.4
- hook v3.4 实测兼容游戏 **v60.0.0**：`controls` 自动解析为 1480（旧硬编码 1432 已漂移，自愈生效），`params=7` 正常挂钩

**v2.2 — 2026-11-29**

- 覆盖安装后悬浮窗自动恢复：`BootReceiver` 监听 `ACTION_MY_PACKAGE_REPLACED`；打开 App 自动拉起面板
- `FloatService` 改用常驻 su 会话，避免每 30 秒反复弹 Magisk 授权

**v2 — 2026-11-29**

- 偏移自愈（按 `UltimateControls` 类型找字段，实测 `<Controls>k__BackingField`）
- 重复 hook 保护：函数头已是跨模块跳转就放弃，避免双注入 SIGILL 闪退
- 守护单实例 / 注入互斥 / 失败重试；默认倍率改回 1.0

**v1 — 2026-11-27**

- 初始版本：攻击 ×N / 受伤 ÷N

## 设备端布局

```
/data/local/tmp/frida-inject      注入器（arm64，755）
/data/local/tmp/mcoc_menu.js      hook 脚本（v3.4）
/data/local/tmp/mcoc_watch.sh     注入守护（单实例锁）
/data/local/tmp/mcoc_cfg.txt      倍率配置，格式 atk=3.0 def=3.0 auto=0
/data/local/tmp/mcoc_hook.log     hook 运行日志（排查第一入口）
/data/local/tmp/mcoc_inject.log   注入守护日志
/data/local/tmp/mcoc_version      本地脚本版本（34）
```
