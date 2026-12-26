package com.rea.mcocmod;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * MCOC 辅助 · 一键安装 + 在线更新 + 激活码
 *
 * v3.0 改动：
 *   1. 激活码：接入「爪男竞技场」那套激活后台（License.java），一码一机、有效期首次激活后 N 天
 *   2. root 自动配置：appops 自动授予悬浮窗、deviceidle 白名单、后台运行 allow
 *   3. 不再依赖 Magisk 模块（移除旧模块），通用路径 = BootReceiver + FloatService 前台服务
 *   4. 启动页环境自检：root / 悬浮窗 / 已安装 / 激活 / 守护 / 游戏版本 / 机型 ABI
 *   5. 版本号修正：安装后写入内置脚本版本（34），不再写死 1 导致「检查更新」降级
 */
public class MainActivity extends Activity {

    private static final String TMP = "/data/local/tmp";
    private static final String MODDIR = "/data/adb/modules/mcoc_auto";
    private static final String WATCH_LOCK_PID = TMP + "/mcoc_watch.lock/pid";
    private static final String UPDATE_EP = "aHR0cHM6Ly9yYXcuZ2l0aHVidXNlcmNvbnRlbnQuY29tL3ZpdGNkb29tZXIvbWNvYy1tb2QvbWFpbg==";
    private static final String VERSION_FILE = TMP + "/mcoc_version";

    /** 与远端 version.json 的 "version" 对齐（3.4 → 34） */
    private static final int HOOK_VERSION_INT = 34;
    private static final String APP_VERSION = "3.0.0";

    private TextView status, verView, licView;
    private EditText codeInput;
    private Button installBtn, updateBtn, reinjectBtn, activateBtn;
    private TextView logView;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean busy = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        // 用户主动打开 App = 重新启用悬浮面板（清除上次关闭时留下的标记）
        try {
            getSharedPreferences("mcoc_prefs", MODE_PRIVATE).edit().putBoolean("closed_by_user", false).apply();
        } catch (Exception ignored) {}

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(40, 70, 40, 30);
        root.setBackgroundColor(0xFF0F0A28);

        TextView title = new TextView(this);
        title.setText("MCOC辅助");
        title.setTextSize(24);
        title.setTextColor(0xFFF4C430);
        title.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("一键安装 · 在线更新 · 悬浮倍率面板 · 激活码");
        sub.setTextSize(12);
        sub.setTextColor(0xFF8A86A8);
        sub.setGravity(Gravity.CENTER_HORIZONTAL);
        sub.setPadding(0, 6, 0, 20);
        root.addView(sub);

        status = new TextView(this);
        status.setTextSize(12);
        status.setTextColor(0xFFFFFFFF);
        status.setLineSpacing(2f, 1f);
        root.addView(status);

        verView = new TextView(this);
        verView.setTextSize(11);
        verView.setTextColor(0xFF8A86A8);
        verView.setPadding(0, 6, 0, 10);
        root.addView(verView);

        licView = new TextView(this);
        licView.setTextSize(12);
        licView.setTextColor(0xFFF4C430);
        licView.setPadding(0, 4, 0, 4);
        root.addView(licView);

        codeInput = new EditText(this);
        codeInput.setHint("输入激活码，如 MC-XXXX-XXXX-XXXX");
        codeInput.setHintTextColor(0xFF6A6A8A);
        codeInput.setTextColor(0xFFFFFFFF);
        codeInput.setTextSize(14);
        codeInput.setSingleLine(true);
        codeInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        codeInput.setPadding(16, 14, 16, 14);
        codeInput.setBackgroundColor(0xFF1E1A3A);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, 4, 0, 0);
        root.addView(codeInput, clp);

        activateBtn = mkBtn("激活", new View.OnClickListener() {
            public void onClick(View v) { if (!busy) doActivate(); }
        });
        activateBtn.setTextSize(14);
        root.addView(activateBtn);

        installBtn = mkBtn("一键安装（自动配置）", new View.OnClickListener() {
            public void onClick(View v) { if (!busy) doInstall(); }
        });
        root.addView(installBtn);

        updateBtn = mkBtn("检查更新", new View.OnClickListener() {
            public void onClick(View v) { if (!busy) checkUpdate(); }
        });
        root.addView(updateBtn);

        reinjectBtn = mkBtn("重新注入", new View.OnClickListener() {
            public void onClick(View v) { if (!busy) reinject(); }
        });
        root.addView(reinjectBtn);

        logView = new TextView(this);
        logView.setTextSize(11);
        logView.setTextColor(0xFFB0B0C0);
        logView.setPadding(0, 12, 0, 0);
        ScrollView sc = new ScrollView(this);
        sc.addView(logView);
        root.addView(sc, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);

        try { codeInput.setText(License.savedCode(this)); } catch (Exception ignored) {}
        refreshStatus();
        autoStartOverlay();
        refreshLicenseOnline();
    }

    /**
     * 依赖已就位、已激活、悬浮窗已授权时，打开 App 就把悬浮面板拉起来。
     * 覆盖安装会杀掉进程（exit reason=16 PACKAGE UPDATED），前台服务跟着没，
     * 浮窗就消失了 —— 这条保证用户点一下图标就能把它找回来。
     */
    private void autoStartOverlay() {
        try {
            if (!License.localValid(this)) return;
            boolean installed = new File(TMP + "/frida-inject").exists();
            if (installed && Settings.canDrawOverlays(this)) {
                startForegroundService(new Intent(this, FloatService.class));
            }
        } catch (Exception ignored) {
        }
    }

    /** 后台向服务器校验一次 token，刷新界面状态（网络错误时保留本地有效期） */
    private void refreshLicenseOnline() {
        if (!License.hasToken(this)) return;
        new Thread(new Runnable() {
            public void run() {
                final License.Result r = License.check(getApplicationContext());
                ui.post(new Runnable() {
                    public void run() {
                        if (!r.ok && !r.network) log(r.message);
                        refreshStatus();
                    }
                });
            }
        }).start();
    }

    private Button mkBtn(String text, View.OnClickListener l) {
        Button btn = new Button(this);
        btn.setText(text);
        btn.setTextSize(15);
        btn.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 8, 0, 0);
        btn.setLayoutParams(lp);
        return btn;
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    /* ---------------- 激活码 ---------------- */

    private void doActivate() {
        if (busy) return;
        final String code = codeInput.getText().toString().trim();
        if (code.isEmpty()) { log("请输入激活码"); return; }
        busy = true;
        activateBtn.setEnabled(false);
        log("正在激活…");
        new Thread(new Runnable() {
            public void run() {
                final License.Result r = License.activate(getApplicationContext(), code);
                log(r.message);
                ui.post(new Runnable() {
                    public void run() {
                        busy = false;
                        activateBtn.setEnabled(true);
                        refreshStatus();
                        if (r.ok) {
                            try {
                                if (new File(TMP + "/frida-inject").exists() && Settings.canDrawOverlays(MainActivity.this)) {
                                    startForegroundService(new Intent(MainActivity.this, FloatService.class));
                                }
                            } catch (Exception ignored) {}
                        }
                    }
                });
            }
        }).start();
    }

    /* ---------------- 状态 ---------------- */

    private void refreshStatus() {
        new Thread(new Runnable() {
            public void run() {
                String id = sh("id");
                boolean hasRoot = id.contains("uid=0");
                boolean installed = new File(TMP + "/frida-inject").exists();
                int localVer = readLocalVersion();
                boolean overlay = Settings.canDrawOverlays(MainActivity.this);
                boolean licensed = License.localValid(MainActivity.this);
                String lic = License.statusText(MainActivity.this);
                boolean watcherAlive = sh("test -f " + WATCH_LOCK_PID + " && kill -0 $(cat " + WATCH_LOCK_PID + ") 2>/dev/null && echo ALIVE || echo DEAD").contains("ALIVE");

                String gameStr = "未安装";
                try {
                    PackageInfo pi = getPackageManager().getPackageInfo("com.kabam.marvelbattle", 0);
                    gameStr = "v" + pi.versionName;
                } catch (Exception ignored) {}

                String abi = "?";
                try { if (Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0) abi = Build.SUPPORTED_ABIS[0]; } catch (Exception ignored) {}

                final StringBuilder sb = new StringBuilder();
                sb.append(hasRoot ? "✅ Root：已获取" : "❌ Root：未获取（必须 root）").append("\n");
                sb.append(overlay ? "✅ 悬浮窗：已授权" : "⚠️ 悬浮窗：未授权（安装时自动申请）").append("\n");
                sb.append(installed ? "✅ 已安装（脚本 v" + localVer + "）" : "⚪ 尚未安装").append("\n");
                sb.append(lic).append("\n");
                sb.append(watcherAlive ? "✅ 注入守护：运行中" : "⚪ 注入守护：未运行").append("\n");
                sb.append("🎮 游戏：" + gameStr + "\n");
                sb.append("📱 " + Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE + " · " + abi);
                final String st = sb.toString();
                final String ver = "App v" + APP_VERSION + " · 内置脚本 v3.4 (" + HOOK_VERSION_INT + ")";
                final boolean ok = hasRoot && licensed;

                ui.post(new Runnable() {
                    public void run() {
                        status.setText(st);
                        verView.setText(ver);
                        licView.setText(License.statusText(MainActivity.this));
                        installBtn.setText(installed ? "一键修复 / 重新安装" : "一键安装（自动配置）");
                        installBtn.setEnabled(ok);
                        updateBtn.setEnabled(installed && licensed);
                        reinjectBtn.setEnabled(installed && licensed && hasRoot);
                    }
                });
            }
        }).start();
    }

    /* ---------------- 一键安装 ---------------- */

    /**
     * 用 root 自动授予悬浮窗。appops 失败（部分 ROM 拦截）就返回 false，
     * 调用方再跳系统设置页让用户手动开一次。
     */
    private boolean ensureOverlayPermission() {
        if (Settings.canDrawOverlays(this)) return true;
        try {
            sh("cmd appops set " + getPackageName() + " SYSTEM_ALERT_WINDOW allow 2>/dev/null; appops set " + getPackageName() + " SYSTEM_ALERT_WINDOW allow 2>/dev/null; true");
        } catch (Exception ignored) {}
        for (int i = 0; i < 12; i++) {
            if (Settings.canDrawOverlays(this)) return true;
            try { Thread.sleep(150); } catch (InterruptedException ignored) {}
        }
        return Settings.canDrawOverlays(this);
    }

    /** 只杀 watcher 本体（按锁里的 pid），避免 pkill -f 匹配到自己的 su 命令行 */
    private void stopWatcher() {
        sh("WP=$(cat " + WATCH_LOCK_PID + " 2>/dev/null); [ -n \"$WP\" ] && kill -9 \"$WP\" 2>/dev/null; rm -rf /data/local/tmp/mcoc_watch.lock; rm -f /data/local/tmp/mcoc_injected_pid");
    }

    private void doInstall() {
        if (!License.localValid(this)) { log("请先输入激活码并点「激活」"); return; }
        if (busy) return;
        busy = true; installBtn.setEnabled(false); logView.setText("");
        log("开始一键安装…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    log("① 申请悬浮窗权限…");
                    if (!ensureOverlayPermission()) {
                        log("自动授权未成功，请在弹出的系统设置页打开「显示悬浮窗」后回来再点一次");
                        ui.post(new Runnable() {
                            public void run() {
                                try {
                                    startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:" + getPackageName())));
                                } catch (Exception ignored) {}
                                busy = false; installBtn.setEnabled(true); refreshStatus();
                            }
                        });
                        return;
                    }
                    log("   悬浮窗权限 OK");

                    log("② 释放依赖到 /data/local/tmp …");
                    File inj = extract("frida_inject.bin", "frida-inject");
                    File js = extract("mcoc_menu.js", "mcoc_menu.js");
                    File watch = extract("mcoc_watch.sh", "mcoc_watch.sh");
                    File sync = extract("sync_cfg.sh", "sync_cfg.sh");

                    sh("cp " + inj.getAbsolutePath() + " " + TMP + "/frida-inject");
                    sh("cp " + js.getAbsolutePath() + " " + TMP + "/mcoc_menu.js");
                    sh("cp " + watch.getAbsolutePath() + " " + TMP + "/mcoc_watch.sh");
                    sh("cp " + sync.getAbsolutePath() + " " + TMP + "/sync_cfg.sh");
                    sh("chmod 755 " + TMP + "/frida-inject " + TMP + "/mcoc_watch.sh " + TMP + "/sync_cfg.sh");
                    sh("chmod 644 " + TMP + "/mcoc_menu.js");
                    sh("touch " + TMP + "/mcoc_hook.log; chmod 666 " + TMP + "/mcoc_hook.log");

                    log("③ 申请电池优化白名单 / 允许后台运行…");
                    String pkg = getPackageName();
                    sh("dumpsys deviceidle whitelist +" + pkg + " >/dev/null 2>&1; true");
                    sh("cmd appops set " + pkg + " RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1; true");
                    sh("cmd appops set " + pkg + " RUN_IN_BACKGROUND allow >/dev/null 2>&1; true");

                    log("④ 移除旧版 Magisk 模块（改走通用守护，激活门禁才可靠）…");
                    sh("rm -rf " + MODDIR + " 2>/dev/null; mv /data/adb/service.d/mcoc_sync.sh /data/adb/service.d/mcoc_sync.sh.disabled 2>/dev/null; true");
                    stopWatcher();

                    writeLocalVersion(HOOK_VERSION_INT);

                    log("⑤ 启动注入守护…");
                    sh("nohup sh " + TMP + "/mcoc_watch.sh >/dev/null 2>&1 &");
                    Thread.sleep(1800);
                    String alive = sh("test -f " + WATCH_LOCK_PID + " && kill -0 $(cat " + WATCH_LOCK_PID + ") 2>/dev/null && echo ALIVE || echo DEAD");
                    log(alive.contains("ALIVE") ? "   守护已启动" : "   守护启动失败（检查 root 授权）");

                    Thread.sleep(600);
                    Intent i = new Intent(MainActivity.this, FloatService.class);
                    startForegroundService(i);
                    log("悬浮面板已启动");

                    log("\n安装完成 ✅\n开游戏即可生效；重启手机后由前台服务自动接管。");
                    ui.post(new Runnable() {
                        public void run() {
                            busy = false; installBtn.setEnabled(true);
                            refreshStatus();
                        }
                    });
                } catch (Exception e) {
                    log("安装失败：" + e.getMessage());
                    ui.post(new Runnable() { public void run() { busy = false; installBtn.setEnabled(true); } });
                }
            }
        }).start();
    }

    /* ---------------- 在线更新 ---------------- */

    private void checkUpdate() {
        if (!License.localValid(this)) { log("请先激活"); return; }
        busy = true; updateBtn.setEnabled(false);
        log("检查更新…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    String base = resolveBase();
                    String vjson = httpGet(base + "/version.json");
                    if (vjson == null) { log("检查更新失败（网络不可达）"); return; }
                    int remote = parseVersion(vjson);
                    int local = readLocalVersion();
                    log("本地 v" + local + "  远程 v" + remote);
                    if (remote <= local) { log("已是最新版本"); return; }

                    log("发现新版本，下载脚本…");
                    String script = httpGet(base + "/mcoc_menu.js");
                    if (script == null || script.length() < 200) { log("更新包下载失败"); return; }

                    File f = new File(getCacheDir(), "mcoc_menu.js");
                    FileOutputStream fos = new FileOutputStream(f);
                    fos.write(script.getBytes("UTF-8"));
                    fos.close();
                    sh("cp " + f.getAbsolutePath() + " " + TMP + "/mcoc_menu.js");
                    sh("chmod 644 " + TMP + "/mcoc_menu.js");
                    writeLocalVersion(remote);
                    log("已更新到 v" + remote);
                    log("点「重新注入」让它立刻生效");
                } catch (Exception e) {
                    log("更新失败（网络或校验错误）");
                } finally {
                    ui.post(new Runnable() {
                        public void run() { busy = false; updateBtn.setEnabled(true); refreshStatus(); }
                    });
                }
            }
        }).start();
    }

    /** 主源不通时退到 GitHub 代理 */
    private static String decode(String b64) {
        try {
            return new String(android.util.Base64.decode(b64, android.util.Base64.NO_WRAP), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private static String endpoint() {
        try {
            return new String(android.util.Base64.decode(UPDATE_EP, android.util.Base64.NO_WRAP), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private String resolveBase() {
        String base = endpoint();
        if (base.isEmpty()) return "";
        String[] bases = { base, decode("aHR0cHM6Ly9naGZhc3QudG9wLw==") + base, decode("aHR0cHM6Ly9naC1wcm94eS5jb20v") + base };
        for (String b : bases) {
            String v = httpGet(b + "/version.json");
            if (v != null && v.contains("version")) return b;
        }
        return base;
    }

    /* ---------------- 重新注入 ---------------- */

    private void reinject() {
        if (!License.localValid(this)) { log("请先激活"); return; }
        busy = true; reinjectBtn.setEnabled(false);
        log("重新注入…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    stopWatcher();
                    Thread.sleep(300);
                    sh("nohup sh " + TMP + "/mcoc_watch.sh >/dev/null 2>&1 &");
                    Thread.sleep(2500);
                    String pid = sh("pidof com.kabam.marvelbattle").trim();
                    if (pid.isEmpty()) {
                        log("游戏未运行 —— 启动游戏后会自动注入");
                    } else {
                        log("已重新注入 pid " + pid);
                    }
                    log("如果游戏里没反应，退出游戏重进一次");
                } catch (Exception e) {
                    log("注入失败（权限或进程错误）");
                } finally {
                    busy = false;
                    ui.post(new Runnable() { public void run() { reinjectBtn.setEnabled(true); } });
                }
            }
        }).start();
    }

    /* ---------------- 网络 ---------------- */

    private String httpGet(String urlStr) {
        HttpURLConnection c = null;
        try {
            URL u = new URL(urlStr);
            c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", "MCOC-helper");
            c.setInstanceFollowRedirects(true);
            int code = c.getResponseCode();
            if (code != 200) return null;
            InputStream is = c.getInputStream();
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            is.close();
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /* ---------------- 版本 ---------------- */

    private int parseVersion(String json) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"version\"\\s*:\\s*(\\d+)").matcher(json);
        return m.find() ? Integer.parseInt(m.group(1)) : 0;
    }

    private int readLocalVersion() {
        try {
            String s = sh("cat " + VERSION_FILE + " 2>/dev/null").trim();
            return s.isEmpty() ? 0 : Integer.parseInt(s.replaceAll("[^0-9]", ""));
        } catch (Exception e) {
            return 0;
        }
    }

    private void writeLocalVersion(int v) {
        sh("echo " + v + " > " + VERSION_FILE + " && chmod 644 " + VERSION_FILE);
    }

    /* ---------------- 工具 ---------------- */

    private File extract(String assetName, String outName) throws Exception {
        File f = new File(getCacheDir(), outName);
        InputStream is = getAssets().open(assetName);
        OutputStream os = new FileOutputStream(f);
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
        os.close(); is.close();
        return f;
    }

    private String sh(String cmd) {
        StringBuilder sb = new StringBuilder();
        try {
            Process p = Runtime.getRuntime().exec(new String[] { "su", "-c", cmd });
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            r.close();
            p.waitFor();
        } catch (Exception e) {
            sb.append("ERR ").append(String.valueOf(e));
        }
        return sb.toString();
    }

    private void log(final String s) {
        ui.post(new Runnable() { public void run() { logView.append(s + "\n"); } });
    }
}
