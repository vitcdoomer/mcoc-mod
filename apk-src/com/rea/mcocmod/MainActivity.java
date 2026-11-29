package com.rea.mcocmod;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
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
 * MCOC 辅助 · 一键安装 + 在线更新
 *
 * 安装：把 frida-inject / hook 脚本 / 守护脚本从 assets 释放到设备并建 Magisk 模块
 * 更新：从更新源拉取最新脚本，覆盖后点「重新注入」即可生效
 */
public class MainActivity extends Activity {

    private static final String TMP = "/data/local/tmp";
    private static final String MODDIR = "/data/adb/modules/mcoc_auto";
    private static final String UPDATE_EP = "aHR0cHM6Ly9yYXcuZ2l0aHVidXNlcmNvbnRlbnQuY29tL3ZpdGNkb29tZXIvbWNvYy1tb2QvbWFpbg==";
    private static final String VERSION_FILE = TMP + "/mcoc_version";

    private TextView status, verView;
    private Button installBtn, updateBtn, reinjectBtn;
    private TextView logView;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean busy = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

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
        sub.setText("一键安装 · 在线更新 · 悬浮倍率面板");
        sub.setTextSize(12);
        sub.setTextColor(0xFF8A86A8);
        sub.setGravity(Gravity.CENTER_HORIZONTAL);
        sub.setPadding(0, 6, 0, 20);
        root.addView(sub);

        status = new TextView(this);
        status.setTextSize(13);
        status.setTextColor(0xFFFFFFFF);
        root.addView(status);

        verView = new TextView(this);
        verView.setTextSize(12);
        verView.setTextColor(0xFF8A86A8);
        verView.setPadding(0, 6, 0, 16);
        root.addView(verView);

        installBtn = mkBtn("开始安装 / 修复", new View.OnClickListener() {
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
        logView.setPadding(0, 16, 0, 0);
        ScrollView sc = new ScrollView(this);
        sc.addView(logView);
        root.addView(sc, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        refreshStatus();
        autoStartOverlay();
    }

    /**
     * 依赖已就位且悬浮窗已授权时，打开 App 就把悬浮面板拉起来。
     * 覆盖安装会杀掉进程（exit reason=16 PACKAGE UPDATED），前台服务跟着没，
     * 浮窗就消失了 —— 这条保证用户点一下图标就能把它找回来。
     */
    private void autoStartOverlay() {
        try {
            boolean installed = new File(TMP + "/frida-inject").exists();
            if (installed && Settings.canDrawOverlays(this)) {
                startForegroundService(new Intent(this, FloatService.class));
            }
        } catch (Exception ignored) {
        }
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

    /* ---------------- 状态 ---------------- */

    private void refreshStatus() {
        new Thread(new Runnable() {
            public void run() {
                String id = sh("id");
                boolean hasRoot = id.contains("uid=0");
                boolean installed = sh("ls " + TMP + "/frida-inject 2>/dev/null").contains("frida-inject");
                int localVer = readLocalVersion();
                boolean overlay = Settings.canDrawOverlays(MainActivity.this);

                final StringBuilder sb = new StringBuilder();
                sb.append(hasRoot ? "✅ Root：已获取" : "❌ Root：未获取（必须 root）").append("\n");
                sb.append(overlay ? "✅ 悬浮窗：已授权" : "⚠️ 悬浮窗：未授权").append("\n");
                sb.append(installed ? "✅ 已安装" : "⚪ 尚未安装").append("\n");
                final String st = sb.toString();
                final String ver = installed ? ("当前脚本版本：v" + localVer) : "当前脚本版本：未安装";
                final boolean ok = hasRoot;

                ui.post(new Runnable() {
                    public void run() {
                        status.setText(st);
                        verView.setText(ver);
                        installBtn.setText(installed ? "重新安装 / 修复" : "开始安装");
                        installBtn.setEnabled(ok);
                        updateBtn.setEnabled(installed);
                        reinjectBtn.setEnabled(installed);
                    }
                });
            }
        }).start();
    }

    /* ---------------- 安装 ---------------- */

    private void doInstall() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
            return;
        }
        busy = true; installBtn.setEnabled(false); logView.setText("");
        log("开始安装…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    File inj = extract("frida_inject.bin", "frida-inject");
                    File js = extract("mcoc_menu.js", "mcoc_menu.js");
                    File watch = extract("mcoc_watch.sh", "mcoc_watch.sh");
                    File sync = extract("sync_cfg.sh", "sync_cfg.sh");
                    log("已从 APK 释放依赖");

                    sh("cp " + inj.getAbsolutePath() + " " + TMP + "/frida-inject");
                    sh("cp " + js.getAbsolutePath() + " " + TMP + "/mcoc_menu.js");
                    sh("cp " + watch.getAbsolutePath() + " " + TMP + "/mcoc_watch.sh");
                    sh("cp " + sync.getAbsolutePath() + " " + TMP + "/sync_cfg.sh");
                    sh("chmod 755 " + TMP + "/frida-inject " + TMP + "/mcoc_watch.sh " + TMP + "/sync_cfg.sh");
                    sh("chmod 644 " + TMP + "/mcoc_menu.js");
                    sh("touch " + TMP + "/mcoc_hook.log; chmod 666 " + TMP + "/mcoc_hook.log");
                    log("依赖已部署");

                    sh("mkdir -p " + MODDIR);
                    writeModuleProp();
                    writeServiceSh();
                    sh("chmod 755 " + MODDIR + "/service.sh; chmod 644 " + MODDIR + "/module.prop");
                    sh("cp " + sync.getAbsolutePath() + " " + MODDIR + "/sync_cfg.sh; chmod 755 " + MODDIR + "/sync_cfg.sh");
                    log("Magisk 模块已创建");

                    writeLocalVersion(1);

                    sh("pkill -f mcoc_watch");
                    sh("nohup sh " + TMP + "/mcoc_watch.sh >/dev/null 2>&1 &");
                    log("注入守护已启动");

                    Thread.sleep(2500);
                    Intent i = new Intent(MainActivity.this, FloatService.class);
                    startForegroundService(i);
                    log("悬浮面板已启动");

                    log("\n安装完成 ✅\n开游戏即可生效；重启手机后也会自动工作。");
                    ui.post(new Runnable() {
                        public void run() {
                            busy = false; installBtn.setEnabled(true);
                            refreshStatus();
                        }
                    });
                } catch (Exception e) {
                    log("安装失败（权限或文件错误）");
                    ui.post(new Runnable() { public void run() { busy = false; installBtn.setEnabled(true); } });
                }
            }
        }).start();
    }

    /* ---------------- 在线更新 ---------------- */

    private void checkUpdate() {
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
        busy = true; reinjectBtn.setEnabled(false);
        log("重新注入…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    sh("pkill -f mcoc_watch");
                    Thread.sleep(400);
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
        sh("echo " + v + " > " + VERSION_FILE);
    }

    /* ---------------- 模块文件 ---------------- */

    private void writeModuleProp() throws Exception {
        String p = "id=mcoc_auto\nname=MCOC Auto Inject\nversion=1.0\nversionCode=1\n"
                + "author=REA\ndescription=MCOC 辅助：开机自动注入倍率面板（无需电脑）\n";
        writeAndCopy("module.prop", p, MODDIR + "/module.prop");
    }

    private void writeServiceSh() throws Exception {
        String s = "#!/system/bin/sh\n"
                + "setsid sh -c 'echo -1000 > /proc/self/oom_score_adj 2>/dev/null; exec sh " + MODDIR + "/sync_cfg.sh' >/dev/null 2>&1 &\n"
                + "setsid sh -c 'echo -1000 > /proc/self/oom_score_adj 2>/dev/null; exec sh " + TMP + "/mcoc_watch.sh' >/dev/null 2>&1 &\n"
                + "(\n  echo -1000 > /proc/self/oom_score_adj 2>/dev/null\n  while true; do\n"
                + "    if [ -z \"$(ps -A | grep mcoc_watch | grep -v grep)\" ]; then\n"
                + "      setsid sh -c 'echo -1000 > /proc/self/oom_score_adj 2>/dev/null; exec sh " + TMP + "/mcoc_watch.sh' >/dev/null 2>&1 &\n"
                + "    fi\n    sleep 10\n  done\n) &\n";
        writeAndCopy("service.sh", s, MODDIR + "/service.sh");
    }

    private void writeAndCopy(String name, String content, String dest) throws Exception {
        File f = new File(getCacheDir(), name);
        FileOutputStream os = new FileOutputStream(f);
        os.write(content.getBytes("UTF-8"));
        os.close();
        sh("cp " + f.getAbsolutePath() + " " + dest);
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
