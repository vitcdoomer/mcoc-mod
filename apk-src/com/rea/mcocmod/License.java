package com.rea.mcocmod;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 激活码客户端 —— 复用「爪男竞技场」那套激活后台（/zhuanan/api/*）
 *
 * 协议（与 JJC/activation/server.py 一致）：
 *   POST {base}api/activate  {"code":"MC-xxxx-xxxx-xxxx","device_id":"...","device_info":"..."}
 *        -> {"ok":true,"token":"...","expires_at":...,"activated_at":...,"days":N,"server_time":...}
 *        -> {"ok":false,"reason":"INVALID_CODE|DEVICE_BOUND|EXPIRED|REVOKED|BAD_REQUEST"}
 *   POST {base}api/check     {"token":"...","device_id":"..."}
 *        -> {"valid":true,"expires_at":...,"server_time":...}
 *        -> {"valid":false,"reason":"INVALID_TOKEN|REVOKED|DEVICE_MISMATCH|EXPIRED|BAD_REQUEST"}
 *
 * 一码一机：有效期 = 首次激活时刻 + N 天（服务端算）。客户端只存 token / expires_at。
 * 设备号用 Settings.Secure.ANDROID_ID（Android 8+ 按应用签名隔离，覆盖安装保持稳定）。
 */
public final class License {

    /** 线上激活后台（与 JJC 共用同一服务；d. 是当前实际提供 /zhuanan/ 的域名） */
    public static final String API_BASE = "https://d.vitcgpto.dpdns.org/zhuanan/";

    private static final String PREFS = "mcoc_license";
    private static final String K_CODE = "code";
    private static final String K_TOKEN = "token";
    private static final String K_EXP = "expires_at";
    private static final String K_OFFSET = "srv_offset";

    private License() {}

    public static class Result {
        public boolean ok = false;
        public boolean network = false;
        public String message = "";
        public long expiresAt = 0;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String deviceId(Context c) {
        String id = null;
        try {
            id = Settings.Secure.getString(c.getContentResolver(), Settings.Secure.ANDROID_ID);
        } catch (Exception ignored) {}
        if (id == null || id.isEmpty()) {
            id = "fallback-" + Integer.toHexString(Build.FINGERPRINT.hashCode());
        }
        if (id.length() > 120) id = id.substring(0, 120);
        return id;
    }

    public static String deviceInfo() {
        String m = Build.MANUFACTURER == null ? "?" : Build.MANUFACTURER;
        String mo = Build.MODEL == null ? "?" : Build.MODEL;
        return (m + " " + mo + " / Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")").trim();
    }

    public static String savedCode(Context c) { return prefs(c).getString(K_CODE, ""); }

    /** 服务器时间基准 = 本地时间 + 上次与服务器对时得到的偏移，防止用户改系统时钟 */
    private static long nowSrv(Context c) {
        return System.currentTimeMillis() / 1000L + prefs(c).getLong(K_OFFSET, 0);
    }

    public static long expiresAt(Context c) { return prefs(c).getLong(K_EXP, 0); }

    public static boolean hasToken(Context c) {
        String t = prefs(c).getString(K_TOKEN, "");
        return t != null && !t.isEmpty();
    }

    /** 本地判断：有 token 且未过期（不联网） */
    public static boolean localValid(Context c) {
        return hasToken(c) && expiresAt(c) > nowSrv(c);
    }

    public static String statusText(Context c) {
        if (localValid(c)) return "✅ 已激活 · 有效期至 " + fmt(expiresAt(c));
        if (hasToken(c)) return "⚠️ 激活已过期，请重新输入激活码";
        return "⚠️ 未激活 · 请输入激活码";
    }

    public static String fmt(long epochSec) {
        if (epochSec <= 0) return "-";
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA);
        sdf.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
        return sdf.format(new Date(epochSec * 1000L));
    }

    private static String reasonText(String reason) {
        if (reason == null) return "未知错误";
        if (reason.equals("INVALID_CODE")) return "激活码不存在";
        if (reason.equals("DEVICE_BOUND")) return "该激活码已绑定其他设备";
        if (reason.equals("EXPIRED")) return "激活码已过期";
        if (reason.equals("REVOKED")) return "激活码已作废";
        if (reason.equals("INVALID_TOKEN")) return "激活凭证无效，请重新输入激活码";
        if (reason.equals("DEVICE_MISMATCH")) return "设备不匹配（激活码绑定了其他设备）";
        if (reason.equals("BAD_REQUEST")) return "请求参数无效";
        return "失败（" + reason + "）";
    }

    private static String postJson(String urlStr, JSONObject body) {
        HttpURLConnection conn = null;
        try {
            byte[] data = body.toString().getBytes("UTF-8");
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("User-Agent", "mcoc-helper/3.0");
            conn.setRequestProperty("Accept", "application/json");
            conn.setFixedLengthStreamingMode(data.length);
            OutputStream os = conn.getOutputStream();
            os.write(data);
            os.flush();
            os.close();
            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            if (is == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
            is.close();
            if (code < 200 || code >= 300) return null;
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** 容错：去掉空格/横线后按 XXXX-XXXX-XXXX 重新分组（前缀保持原样），用户少输横线也能激活 */
    private static String normalizeCode(String raw) {
        String s = raw == null ? "" : raw.trim().toUpperCase(Locale.US).replaceAll("[^A-Z0-9]", "");
        if (s.length() > 12) {
            String prefix = s.substring(0, s.length() - 12);
            String body = s.substring(s.length() - 12);
            return prefix + "-" + body.substring(0, 4) + "-" + body.substring(4, 8) + "-" + body.substring(8, 12);
        }
        return s;
    }
    public static Result activate(Context c, String rawCode) {
        Result r = new Result();
        String code = normalizeCode(rawCode);
        if (code.isEmpty()) { r.message = "请输入激活码"; return r; }
        try {
            JSONObject req = new JSONObject();
            req.put("code", code);
            req.put("device_id", deviceId(c));
            req.put("device_info", deviceInfo());
            String resp = postJson(API_BASE + "api/activate", req);
            if (resp == null) {
                r.network = true;
                r.message = "激活失败：网络不可达，请检查网络后重试";
                return r;
            }
            JSONObject j = new JSONObject(resp);
            if (j.optBoolean("ok", false)) {
                long exp = j.optLong("expires_at", 0);
                long srv = j.optLong("server_time", System.currentTimeMillis() / 1000L);
                long offset = srv - System.currentTimeMillis() / 1000L;
                prefs(c).edit()
                        .putString(K_CODE, code)
                        .putString(K_TOKEN, j.optString("token", ""))
                        .putLong(K_EXP, exp)
                        .putLong(K_OFFSET, offset)
                        .apply();
                r.ok = true;
                r.expiresAt = exp;
                r.message = "激活成功，有效期至 " + fmt(exp) + "（" + j.optLong("days", 0) + " 天）";
            } else {
                r.message = "激活失败：" + reasonText(j.optString("reason", ""));
            }
        } catch (Exception e) {
            r.message = "激活失败：" + e.getMessage();
        }
        return r;
    }

    /**
     * 在线校验。返回值三态：
     *   ok=true              → 有效
     *   ok=false, network=true  → 连不上服务器，且本地已过期/无凭证
     *   ok=false, network=false → 服务端明确判定无效（并已在需要时清除本地 token）
     */
    public static Result check(Context c) {
        Result r = new Result();
        String token = prefs(c).getString(K_TOKEN, "");
        if (token.isEmpty()) { r.message = "未激活"; return r; }
        try {
            JSONObject req = new JSONObject();
            req.put("token", token);
            req.put("device_id", deviceId(c));
            String resp = postJson(API_BASE + "api/check", req);
            if (resp == null) {
                r.network = true;
                r.ok = localValid(c);
                r.message = r.ok ? "离线校验通过（本地有效期至 " + fmt(expiresAt(c)) + "）" : "离线且激活已过期";
                return r;
            }
            JSONObject j = new JSONObject(resp);
            if (j.optBoolean("valid", false)) {
                long exp = j.optLong("expires_at", expiresAt(c));
                long srv = j.optLong("server_time", System.currentTimeMillis() / 1000L);
                prefs(c).edit().putLong(K_EXP, exp)
                        .putLong(K_OFFSET, srv - System.currentTimeMillis() / 1000L).apply();
                r.ok = true;
                r.expiresAt = exp;
                r.message = "校验通过，有效期至 " + fmt(exp);
            } else {
                String reason = j.optString("reason", "");
                if (reason.equals("EXPIRED")) {
                    long exp = j.optLong("expires_at", 0);
                    if (exp > 0) prefs(c).edit().putLong(K_EXP, exp).apply();
                } else if (reason.equals("REVOKED") || reason.equals("INVALID_TOKEN") || reason.equals("DEVICE_MISMATCH")) {
                    prefs(c).edit().remove(K_TOKEN).apply();
                }
                r.ok = false;
                r.message = "激活校验失败：" + reasonText(reason);
            }
        } catch (Exception e) {
            r.network = true;
            r.ok = localValid(c);
            r.message = r.ok ? "网络异常，使用本地有效期" : "网络异常，且本地激活已过期";
        }
        return r;
    }
}
