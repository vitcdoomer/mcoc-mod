package com.rea.mcocmod;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 开机自启：系统启动完成后把悬浮菜单的前台服务拉起来，
 * 这样重启手机后不用手动点图标。
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        String a = intent == null ? null : intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a)
                && !"android.intent.action.QUICKBOOT_POWERON".equals(a)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) return;
        try {
            // 用户关闭面板后写下的标记：不再被开机广播/覆盖安装自动拉起
            if (ctx.getSharedPreferences("mcoc_prefs", Context.MODE_PRIVATE).getBoolean("closed_by_user", false)) return;
            Intent i = new Intent(ctx, FloatService.class);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Exception ignored) {
        }
    }
}
