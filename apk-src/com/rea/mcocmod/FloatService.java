package com.rea.mcocmod;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.IBinder;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Locale;

/**
 * 悬浮菜单：只对玩家生效的倍率面板。
 * 写入本应用外部私有目录，由 root 同步守护转发给游戏进程内的 Frida 脚本。
 */
public class FloatService extends Service {

    public static final String CFG_REL_PATH = "/sdcard/Android/data/com.rea.mcocmod/files/mcoc_cfg.txt";
    public static final String TMP_CFG = "/data/local/tmp/mcoc_cfg.txt";

    private WindowManager wm;
    private LinearLayout root, panel;
    private TextView ball, atkLabel, defLabel;
    private SeekBar atkBar, defBar;
    private WindowManager.LayoutParams lp;

    private float atkMult = 1.0f;
    private float defMult = 1.0f;
    /** 0=关闭 1=原生自动战斗(Frida) 2=触摸模拟(本服务执行) */
    private int autoMode = 0;
    private TextView autoBtn;
    private static final String TOUCH_SCRIPT = "/data/local/tmp/mcoc_touch.sh";
    private static final String TOUCH_STOP = "/data/local/tmp/mcoc_touch.stop";
    private static final String TOUCH_PID = "/data/local/tmp/mcoc_touch.pid";
    private boolean shuttingDown = false;

    /** 加减按钮步长：0.1，可精确到 1.1 / 2.3 这类小数 */
    private static final float STEP = 0.1f;
    private final android.os.Handler repeatHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // 默认的 START_STICKY 会让系统在进程被清掉后自动重建服务（面板二次被拉起）。
        // 明确用 START_NOT_STICKY：退出后就退出，只有用户再次打开 App 才会重新启动。
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        try { shutdownAndExit(); } catch (Exception ignored) {}
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        startForegroundNotice();
        startInjectWatcher();     // 由本 App 的常驻 su 会话拉起注入守护
        watchHandler.postDelayed(licTick, 3000);   // 启动 3 秒后向激活后台校验一次
        loadCfg();                // 恢复上次设置，重启 App 不用重调
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        buildUi();

        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 20;
        lp.y = 180;

        try { wm.addView(root, lp); } catch (Exception e) {
            Toast.makeText(this, "悬浮窗失败: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
        writeCfg();
        syncTouch();
    }

    private static final String TMP_WATCH = "/data/local/tmp/mcoc_watch.sh";
    private static final long WATCH_INTERVAL_MS = 30000L;

    private final android.os.Handler watchHandler =
            new android.os.Handler(android.os.Looper.getMainLooper());

    /** 激活失效后只做一次「停守护 + 倍率归零」 */
    private boolean unlicensedHandled = false;
    private static final long LICENSE_CHECK_MS = 30 * 60 * 1000L;

    private final Runnable watchTick = new Runnable() {
        public void run() {
            if (License.localValid(FloatService.this)) {
                unlicensedHandled = false;
                ensureWatcher();
            } else {
                enforceUnlicensedOnce();
            }
            watchHandler.postDelayed(this, WATCH_INTERVAL_MS);
        }
    };

    /** 每 30 分钟向激活后台校验一次 token（离线时退回本地有效期） */
    private final Runnable licTick = new Runnable() {
        public void run() {
            new Thread(new Runnable() {
                public void run() {
                    License.check(getApplicationContext());
                    watchHandler.post(new Runnable() {
                        public void run() {
                            if (!License.localValid(FloatService.this)) enforceUnlicensedOnce();
                            else unlicensedHandled = false;
                        }
                    });
                }
            }).start();
            watchHandler.postDelayed(this, LICENSE_CHECK_MS);
        }
    };

    /** 未激活 / 已过期 / 被作废：倍率归零、停触摸、停守护、关掉模块自启 */
    private void enforceUnlicensedOnce() {
        if (unlicensedHandled) return;
        unlicensedHandled = true;
        try {
            atkMult = 1.0f;
            defMult = 1.0f;
            autoMode = 0;
            persistCfgSync("atk=1.0 def=1.0 auto=0");
            stopTouch();
            stopAllDaemons();
            refreshLabels();
            syncBars();
        } catch (Exception ignored) {}
    }

    /**
     * 启动后再每 30 秒幂等地拉一次注入守护。
     *
     * 判定"有没有在跑"的任务交给脚本自己：mcoc_watch.sh 用 mkdir 原子锁保证
     * 全局只有一个实例，多拉一次就是多一个立刻退出的进程，无害。
     *
     * 这里坚决不能用 `ps -A | grep mcoc_watch` 判断：
     *   1) shell 视角看不到 magisk 域的 root 进程，永远显示"没在跑"；
     *   2) 那条 su 命令行本身就含 "mcoc_watch"，会匹配到自己。
     * 结果是该拉的时候不拉、不该拉的时候重复拉。而两份 watcher 同时给同一个
     * 进程注入，会让第二个 frida agent 覆写第一个的 inline hook trampoline，
     * 游戏执行到被 hook 的函数时直接 SIGILL(信号 4) —— 表现为启动闪退/黑屏。
     */
    private void startInjectWatcher() {
        watchHandler.removeCallbacks(watchTick);
        watchHandler.post(watchTick);
    }

    private Process suProc;
    private java.io.OutputStream suOut;
    private boolean suToastShown = false;

    private void ensureWatcher() {
        try {
            if (suOut == null) {
                suProc = Runtime.getRuntime().exec("su");
                suOut = suProc.getOutputStream();
            }
            // 幂等：脚本自己用 mkdir 锁保证只有一个实例，多写几次无害
            suOut.write(("nohup sh " + TMP_WATCH + " >/dev/null 2>&1 &\n").getBytes("UTF-8"));
            suOut.flush();
        } catch (Exception e) {
            // 会话死了就丢掉，下一轮重开（重开会触发一次 Magisk 授权，属正常）
            closeSu();
            if (!suToastShown) {
                suToastShown = true;
                Toast.makeText(this, "注入守护需要 root：" + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        }
    }

    private void closeSu() {
        try { if (suOut != null) suOut.close(); } catch (Exception ignored) {}
        try { if (suProc != null) suProc.destroy(); } catch (Exception ignored) {}
        suOut = null;
        suProc = null;
    }

    /** 启动时把上次保存的倍率读回来，避免每次重启 App 都掉回 1.0 */
    private void loadCfg() {
        try {
            File f = new File(CFG_REL_PATH);
            if (!f.exists() || f.length() <= 0 || f.length() > 4096) return;
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream fis = new java.io.FileInputStream(f);
            int n = fis.read(b);
            fis.close();
            String s = new String(b, 0, Math.max(n, 0), "UTF-8");
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("atk=([0-9.]+)\\s+def=([0-9.]+)").matcher(s);
            if (m.find()) {
                atkMult = clamp(Float.parseFloat(m.group(1)));
                defMult = clamp(Float.parseFloat(m.group(2)));
            }
            java.util.regex.Matcher ma = java.util.regex.Pattern
                    .compile("auto=(\\d+)").matcher(s);
            if (ma.find()) {
                autoMode = Integer.parseInt(ma.group(1));
                if (autoMode < 0 || autoMode > 2) autoMode = 0;
            }
        } catch (Exception e) {
            // 读不到就用默认 1.0
        }
    }

    private void buildUi() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);

        ball = new TextView(this);
        ball.setText("M");
        ball.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        ball.setTextColor(Color.WHITE);
        ball.setTypeface(Typeface.DEFAULT_BOLD);
        ball.setGravity(Gravity.CENTER);
        GradientDrawable bgBall = new GradientDrawable();
        bgBall.setShape(GradientDrawable.OVAL);
        bgBall.setColor(0xCC1B1464);
        bgBall.setStroke(3, 0xFFF4C430);
        ball.setBackground(bgBall);
        int d = dp(34);
        root.addView(ball, new LinearLayout.LayoutParams(d, d));

        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(0xF0121230);
        bg.setStroke(2, 0xFFF4C430);
        panel.setBackground(bg);
        panel.setPadding(dp(8), dp(6), dp(8), dp(8));
        panel.setVisibility(View.VISIBLE);

        TextView title = new TextView(this);
        title.setText("漫威超级争霸 倍率");
        title.setTextColor(0xFFF4C430);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        title.setTypeface(Typeface.DEFAULT_BOLD);

        // 标题行：[标题] .......... [×]
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(title, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView close = new TextView(this);
        close.setText("×");
        close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        close.setTextColor(0xFFFF6B6B);
        close.setGravity(Gravity.CENTER);
        GradientDrawable gc = new GradientDrawable();
        gc.setCornerRadius(dp(6));
        gc.setColor(0xFF3A1A1A);
        gc.setStroke(1, 0xFFFF6B6B);
        close.setBackground(gc);
        close.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                // 关闭面板 = 真正退出：倍率归 1.0、关自动战斗、停触摸/守护/模块自启
                shutdownAndExit();
            }
        });
        titleRow.addView(close, new LinearLayout.LayoutParams(dp(26), dp(26)));
        panel.addView(titleRow);

        atkLabel = label();
        panel.addView(atkLabel);
        panel.addView(row(true));

        defLabel = label();
        panel.addView(defLabel);
        panel.addView(row(false));

        autoBtn = new TextView(this);
        autoBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        autoBtn.setTextColor(0xFFF4C430);
        autoBtn.setGravity(Gravity.CENTER);
        autoBtn.setPadding(dp(6), dp(6), dp(6), dp(6));
        GradientDrawable ga = new GradientDrawable();
        ga.setCornerRadius(dp(6));
        ga.setColor(0xFF2A2A4A);
        ga.setStroke(1, 0xFFF4C430);
        autoBtn.setBackground(ga);
        autoBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!License.localValid(FloatService.this)) { enforceUnlicensedOnce(); return; }
                autoMode = (autoMode + 1) % 3;
                refreshAutoLabel();
                writeCfg();
                syncTouch();
            }
        });
        panel.addView(autoBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView hint = new TextView(this);
        hint.setText("只对自己生效，改完立刻生效；自动攻击点按钮切换");
        hint.setTextColor(0xFF9E9E9E);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
        panel.addView(hint);

        refreshLabels();

        root.addView(panel, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        ball.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY; int startX, startY; boolean moved;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = e.getRawX(); downY = e.getRawY();
                        startX = lp.x; startY = lp.y; moved = false; return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = (int) (e.getRawX() - downX);
                        int dy = (int) (e.getRawY() - downY);
                        if (Math.abs(dx) > dp(5) || Math.abs(dy) > dp(5)) moved = true;
                        lp.x = startX + dx; lp.y = startY + dy;
                        try { wm.updateViewLayout(root, lp); } catch (Exception ex) {}
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) {
                            panel.setVisibility(panel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                            try { wm.updateViewLayout(root, lp); } catch (Exception ex) {}
                        }
                        return true;
                }
                return false;
            }
        });
    }

    private TextView label() {
        TextView t = new TextView(this);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        return t;
    }

    private LinearLayout row(final boolean isAtk) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);

        r.addView(smallBtn("-", isAtk, -STEP), new LinearLayout.LayoutParams(dp(30), dp(28)));

        SeekBar bar = new SeekBar(this);
        bar.setMax(90);
        bar.setProgress(Math.round(((isAtk ? atkMult : defMult) - 1.0f) * 10f));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (!fromUser) return;
                if (isAtk) atkMult = 1.0f + p / 10.0f; else defMult = 1.0f + p / 10.0f;
                refreshLabels(); writeCfg();
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) { writeCfg(); }
        });
        r.addView(bar, new LinearLayout.LayoutParams(dp(130), dp(34)));
        if (isAtk) atkBar = bar; else defBar = bar;

        r.addView(smallBtn("+", isAtk, STEP), new LinearLayout.LayoutParams(dp(30), dp(28)));

        return r;
    }

    /** 步长 0.1；长按连续加减，方便从 1.0 快速拉到 10.0 */
    private TextView smallBtn(String text, final boolean isAtk, final float dv) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setTextColor(0xFFF4C430);
        b.setGravity(Gravity.CENTER);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(6));
        g.setColor(0xFF2A2A4A);
        g.setStroke(1, 0xFFF4C430);
        b.setBackground(g);

        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                bump(isAtk, dv);
            }
        });
        return b;
    }

    private void bump(boolean isAtk, float dv) {
        if (!License.localValid(FloatService.this)) { enforceUnlicensedOnce(); return; }
        if (isAtk) atkMult = clamp(atkMult + dv);
        else defMult = clamp(defMult + dv);
        refreshLabels();
        syncBars();   // 按钮改值后把滑块位置也跟着挪过去
        writeCfg();
    }

    /** 把滑块 thumb 同步到当前倍率（setProgress 回调里 fromUser=false，不会递归） */
    private void syncBars() {
        if (atkBar != null) atkBar.setProgress(Math.round((atkMult - 1.0f) * 10f));
        if (defBar != null) defBar.setProgress(Math.round((defMult - 1.0f) * 10f));
    }

    private static float clamp(float v) {
        if (v < 1.0f) return 1.0f;
        if (v > 10.0f) return 10.0f;
        return Math.round(v * 10f) / 10f;
    }

    private void refreshLabels() {
        atkLabel.setText("攻击倍率  x" + fmt(atkMult));
        defLabel.setText("防御倍率  x" + fmt(defMult));
        refreshAutoLabel();
    }

    private void refreshAutoLabel() {
        if (autoBtn == null) return;
        String s;
        if (autoMode == 0) s = "关";
        else if (autoMode == 1) s = "原生";
        else s = "触摸";
        autoBtn.setText("自动攻击：" + s);
    }

    private void suCmd(String cmd) {
        try {
            Runtime.getRuntime().exec(new String[] { "su", "-c", cmd });
        } catch (Exception e) {
        }
    }

    private void suRun(String cmd) {
        try {
            Process p = Runtime.getRuntime().exec(new String[] { "su", "-c", cmd });
            p.waitFor();
        } catch (Exception e) {
        }
    }

    private void syncTouch() {
        try {
            if (autoMode == 2) {
                ensureTouchScript();
                // 先停旧实例，再清标记拉起新实例
                suCmd("touch " + TOUCH_STOP + "; [ -f " + TOUCH_PID + " ] && kill $(cat " + TOUCH_PID + ") 2>/dev/null; "
                        + "sleep 0.25; rm -f " + TOUCH_STOP + " " + TOUCH_PID + "; "
                        + "nohup setsid sh " + TOUCH_SCRIPT + " >/dev/null 2>&1 &");
            } else {
                suCmd("touch " + TOUCH_STOP + "; [ -f " + TOUCH_PID + " ] && kill $(cat " + TOUCH_PID + ") 2>/dev/null");
            }
        } catch (Exception e) {
        }
    }

    private void stopTouch() {
        suCmd("touch " + TOUCH_STOP + "; [ -f " + TOUCH_PID + " ] && kill $(cat " + TOUCH_PID + ") 2>/dev/null");
    }

    /**
     * 关闭面板 / 从最近任务划掉 App 时的完整退出流程。
     * 1) 倍率归 1.0/1.0、auto=0（Frida hook 即使还驻留在游戏进程里也变成无操作）
     * 2) 停掉触摸脚本
     * 3) 杀掉 mcoc_watch.sh、Magisk 模块的看门狗 service.sh 和两个 sync 守护
     * 4) 写 module disable 标记，并停用 service.d 的同步脚本，重启后不再自动拉起
     * 5) 移除浮窗、stopSelf（配合 START_NOT_STICKY 不会被系统二次拉起）
     */
    private void shutdownAndExit() {
        if (shuttingDown) return;
        shuttingDown = true;
        try {
            getSharedPreferences("mcoc_prefs", MODE_PRIVATE).edit().putBoolean("closed_by_user", true).apply();
        } catch (Exception e) {}
        try { watchHandler.removeCallbacks(watchTick); } catch (Exception e) {}
        atkMult = 1.0f;
        defMult = 1.0f;
        autoMode = 0;
        persistCfgSync("atk=1.0 def=1.0 auto=0");
        stopTouch();
        stopAllDaemons();
        try { if (root != null) wm.removeView(root); } catch (Exception e) {}
        try { stopForeground(true); } catch (Exception e) {}
        try { stopSelf(); } catch (Exception e) {}
    }

    private void persistCfgSync(String body) {
        try {
            suRun("echo '" + body + "' > " + TMP_CFG + " && chmod 666 " + TMP_CFG);
        } catch (Exception e) {
        }
        try {
            File dir = getExternalFilesDir(null);
            if (dir != null) {
                if (!dir.exists()) dir.mkdirs();
                File f = new File(dir, "mcoc_cfg.txt");
                FileOutputStream fos = new FileOutputStream(f, false);
                fos.write(body.getBytes("UTF-8"));
                fos.flush();
                fos.close();
            }
        } catch (Exception e) {
        }
    }

    private void stopAllDaemons() {
        try {
            String body = "#!/system/bin/sh\n"
                    + "mkdir -p /data/adb/modules/mcoc_auto\n"
                    + "touch /data/adb/modules/mcoc_auto/disable\n"
                    + "pkill -9 -f 'mcoc_auto/service.sh' 2>/dev/null\n"
                    + "sleep 0.2\n"
                    + "WP=$(cat /data/local/tmp/mcoc_watch.lock/pid 2>/dev/null)\n"
                    + "[ -n \"$WP\" ] && kill -9 \"$WP\" 2>/dev/null\n"
                    + "pkill -9 -f '/data/local/tmp/mcoc_watch.sh' 2>/dev/null\n"
                    + "pkill -9 -f 'sync_cfg.sh' 2>/dev/null\n"
                    + "pkill -9 -f 'mcoc_sync.sh' 2>/dev/null\n"
                    + "rm -rf /data/local/tmp/mcoc_watch.lock\n"
                    + "if [ -f /data/adb/service.d/mcoc_sync.sh ]; then mv /data/adb/service.d/mcoc_sync.sh /data/adb/service.d/mcoc_sync.sh.disabled 2>/dev/null; fi\n";
            File f = new File(getCacheDir(), "mcoc_stop.sh");
            FileOutputStream fos = new FileOutputStream(f, false);
            fos.write(body.getBytes("UTF-8"));
            fos.flush();
            fos.close();
            suRun("sh '" + f.getAbsolutePath() + "'");
        } catch (Exception e) {
        }
    }

    private void ensureTouchScript() {
        try {
            String body = "#!/system/bin/sh\n"
                    + "STOP=/data/local/tmp/mcoc_touch.stop\n"
                    + "echo $$ > /data/local/tmp/mcoc_touch.pid\n"
                    + "A1=1173; AY=659; A2=1955; SMS=110\n"
                    + "S1=1173; SY=659; S2=1356; SMS2=120\n"
                    + "GAP=0.12; HITS=18; STEP_EVERY=6\n"
                    + "SP1X=310; SP1Y=1029; SP2X=310; SP2Y=946; SP3X=310; SP3Y=863; SP_IN=1\n"
                    + "while [ ! -f \"$STOP\" ]; do\n"
                    + "  k=0\n"
                    + "  while [ $k -lt $HITS ]; do\n"
                    + "    [ -f \"$STOP\" ] && exit 0\n"
                    + "    input swipe $A1 $AY $A2 $AY $SMS >/dev/null 2>&1\n"
                    + "    k=$((k+1))\n"
                    + "    if [ $STEP_EVERY -gt 0 ] && [ $((k % STEP_EVERY)) -eq 0 ]; then input swipe $S1 $SY $S2 $SY $SMS2 >/dev/null 2>&1; fi\n"
                    + "    sleep $GAP\n"
                    + "  done\n"
                    + "  [ -f \"$STOP\" ] && exit 0\n"
                    + "  if [ \"$SP_IN\" = \"1\" ]; then\n"
                    + "    input tap $SP3X $SP3Y >/dev/null 2>&1; sleep 0.05\n"
                    + "    input tap $SP2X $SP2Y >/dev/null 2>&1; sleep 0.05\n"
                    + "  fi\n"
                    + "done\n";
            File f = new File(getCacheDir(), "mcoc_touch.sh");
            FileOutputStream fos = new FileOutputStream(f, false);
            fos.write(body.getBytes("UTF-8"));
            fos.flush();
            fos.close();
            suRun("cp '" + f.getAbsolutePath() + "' " + TOUCH_SCRIPT + "; chmod 755 " + TOUCH_SCRIPT);
        } catch (Exception e) {
        }
    }

    private void writeCfg() {
        boolean licensed = License.localValid(FloatService.this);
        if (!licensed) {
            atkMult = 1.0f; defMult = 1.0f; autoMode = 0;
            refreshLabels(); syncBars();
        }
        String body = licensed ? ("atk=" + fmt(atkMult) + " def=" + fmt(defMult) + " auto=" + autoMode)
                : "atk=1.0 def=1.0 auto=0";
        try {
            String cmd = "echo '" + body + "' > " + TMP_CFG + " && chmod 666 " + TMP_CFG;
            Runtime.getRuntime().exec(new String[] { "su", "-c", cmd });
        } catch (Exception e) {
            // no root; the sync daemon mirrors the file below instead
        }
        try {
            // must use the framework-provided dir: a literal path cannot mkdir under scoped storage
            File dir = getExternalFilesDir(null);
            if (dir != null) {
                if (!dir.exists()) dir.mkdirs();
                File f = new File(dir, "mcoc_cfg.txt");
                FileOutputStream fos = new FileOutputStream(f, false);
                fos.write(body.getBytes("UTF-8"));
                fos.flush();
                fos.close();
            }
        } catch (Exception e) {
            // keep previous values on the Frida side
        }
    }

    private static String fmt(float v) { return String.format(Locale.US, "%.1f", v); }
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private void startForegroundNotice() {
        String ch = "rea";
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            NotificationChannel c = new NotificationChannel(ch, "倍率菜单", NotificationManager.IMPORTANCE_MIN);
            c.setShowBadge(false);
            nm.createNotificationChannel(c);
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, ch)
                : new Notification.Builder(this);
        b.setContentTitle("倍率菜单运行中").setContentText("点悬浮球打开面板")
                .setSmallIcon(android.R.drawable.btn_star).setOngoing(true);
        startForeground(1001, b.build());
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        try { watchHandler.removeCallbacks(watchTick); watchHandler.removeCallbacks(licTick); } catch (Exception e) {}
        stopTouch();
        if (!shuttingDown) stopAllDaemons();
        closeSu();
        try { if (root != null) wm.removeView(root); } catch (Exception e) {}
    }
}
