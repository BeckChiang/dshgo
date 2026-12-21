package com.dshgo.app;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 配置存储：入口地址、布局模式、屏幕常亮。
 *
 * <p>用 commit() 而不是 apply()：地址这类值需要立刻落盘——用户改完地址马上被杀进程也不能丢。
 */
public final class Prefs {

    private static final String FILE = "dsh_remote";
    private static final String KEY_ENTRY = "entry_url";
    private static final String KEY_LAYOUT = "layout_mode";
    private static final String KEY_THEME = "theme_mode";
    private static final String KEY_AWAKE = "keep_awake";
    private static final String KEY_SCALE = "ui_scale";
    private static final String KEY_NOTIFY = "notify_enabled";
    private static final String KEY_UPDATE_AT = "update_checked_at";
    private static final String KEY_UPDATE_LATEST = "update_latest";
    private static final String KEY_KNOWN_URLS = "known_urls";
    private static final String KEY_LAST_SESSION = "last_session";

    /** 小组件固定关注的电脑 id；空串表示跟随当前激活的连接。 */
    private static final String KEY_WIDGET_DEVICE = "widget_device_id";

    /** 按电脑保存的「左侧栏未固定面板」显示名列表（换行分隔）。 */
    private static final String KEY_SIDEBAR_UNPINNED_PREFIX = "sidebar_unpinned_";
    private static final java.util.regex.Pattern SIDEBAR_DEVICE_ID =
            java.util.regex.Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final int SIDEBAR_MAX_ITEMS = 100;
    private static final int SIDEBAR_MAX_LABEL = 80;

    /** 界面缩放的取值范围与默认值。 */
    public static final float SCALE_MIN = 0.75f;
    public static final float SCALE_MAX = 1.60f;
    public static final float SCALE_DEFAULT = 1.0f;

    /**
     * 首次启动预填的地址：dsh-pocket 的默认端口是 3081。
     * 这里预填的是当前这台 Mac 的 Tailscale 地址（pocket settings 里的 lanIpOverride），
     * 换网络也能通；同 WiFi 场景改成局域网 IP（如 http://192.168.1.100:3081）延迟更低。
     */
    /**
     * 默认入口地址：**留空**。
     *
     * 这里绝不能放一个具体地址 —— 那是开发者的机器，别人装上必然连不上，
     * 而且等于把私人地址随 APK 发出去。地址由用户在「连接你的 Mac」页填，
     * 或者在 DSH 的「设置 → 局域网访问」页一键复制。
     */
    public static final String DEFAULT_URL = "";

    /** 布局模式取值：让 dsh-pocket 自己按屏幕宽度判定 / 强制手机布局 / 强制电脑布局。 */
    public static final String LAYOUT_AUTO = "auto";
    public static final String LAYOUT_MOBILE = "mobile";
    public static final String LAYOUT_DESKTOP = "desktop";

    /** 深浅色：跟随系统 / 固定浅色 / 固定深色。 */
    public static final String THEME_SYSTEM = "system";
    public static final String THEME_LIGHT = "light";
    public static final String THEME_DARK = "dark";

    private final SharedPreferences sp;

    public Prefs(Context ctx) {
        sp = ctx.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public String entryUrl() {
        return sp.getString(KEY_ENTRY, "");
    }

    public boolean hasEntryUrl() {
        return !entryUrl().isEmpty();
    }

    public void setEntryUrl(String v) {
        sp.edit().putString(KEY_ENTRY, normalize(v)).commit();
    }

    public String themeMode() {
        String v = sp.getString(KEY_THEME, THEME_SYSTEM);
        if (THEME_LIGHT.equals(v) || THEME_DARK.equals(v)) return v;
        return THEME_SYSTEM;
    }

    public void setThemeMode(String v) {
        String mode = THEME_LIGHT.equals(v) || THEME_DARK.equals(v) ? v : THEME_SYSTEM;
        sp.edit().putString(KEY_THEME, mode).commit();
    }

    /**
     * 小组件固定看哪台电脑（Connection 的 id）。空串 = 跟随 App 当前激活的那台。
     *
     * 为什么要有它：小组件在后台刷新，没有 UI 可点；多台电脑时只能靠这一条
     * 设置决定「这一块图标看谁的会话」。
     */
    public String widgetDeviceId() {
        return sp.getString(KEY_WIDGET_DEVICE, "");
    }

    public void setWidgetDeviceId(String id) {
        sp.edit().putString(KEY_WIDGET_DEVICE, id == null ? "" : id).commit();
    }

    /**
     * 规范化 JS 桥传来的设备标识；不合法时返回空串（不落盘、不读取）。
     *
     * 空串也用于「没有稳定的 deviceId、退回用 host 当 key」时的兜底 —— 桥那头会先把
     * host 的非字母数字换成下划线，所以正常不会走到这里。
     */
    public static String sanitizeSidebarDeviceId(String raw) {
        if (raw == null) return "";
        String id = raw.trim();
        if (id.length() > 64) id = id.substring(0, 64);
        if (!SIDEBAR_DEVICE_ID.matcher(id).matches()) return "";
        return id;
    }

    /**
     * 规范化侧边栏未固定面板的显示名列表。
     *
     * 行分隔、去空、去重、单个最多 80 字、最多 100 项。纯静态方法，方便 JVM 单测。
     */
    public static String sanitizeSidebarLabels(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        for (String part : raw.split("\n")) {
            String v = part.replace("\r", "").trim();
            if (v.isEmpty()) continue;
            if (v.length() > SIDEBAR_MAX_LABEL) v = v.substring(0, SIDEBAR_MAX_LABEL);
            out.add(v);
            if (out.size() >= SIDEBAR_MAX_ITEMS) break;
        }
        return String.join("\n", out);
    }

    public String sidebarUnpinned(String deviceId) {
        String id = sanitizeSidebarDeviceId(deviceId);
        if (id.isEmpty()) return "";
        return sanitizeSidebarLabels(sp.getString(KEY_SIDEBAR_UNPINNED_PREFIX + id, ""));
    }

    public void saveSidebarUnpinned(String deviceId, String labels) {
        String id = sanitizeSidebarDeviceId(deviceId);
        if (id.isEmpty()) return;
        String clean = sanitizeSidebarLabels(labels);
        if (clean.isEmpty()) {
            sp.edit().remove(KEY_SIDEBAR_UNPINNED_PREFIX + id).commit();
        } else {
            sp.edit().putString(KEY_SIDEBAR_UNPINNED_PREFIX + id, clean).commit();
        }
    }

    public String layout() {
        return sp.getString(KEY_LAYOUT, LAYOUT_AUTO);
    }

    public void setLayout(String v) {
        sp.edit().putString(KEY_LAYOUT, v).commit();
    }

    /**
     * 会话完成通知。默认关 —— 发通知要运行时授权，且会打扰人，让用户自己开。
     * 关着的时候铃铛面板里会给一个「开启通知」入口。
     */
    public boolean notifyEnabled() {
        return sp.getBoolean(KEY_NOTIFY, false);
    }

    public void setNotifyEnabled(boolean v) {
        sp.edit().putBoolean(KEY_NOTIFY, v).commit();
    }

    /** 会话内 DSH 界面的整体缩放（1.0 = 100%）。 */
    public float scale() {
        float v = sp.getFloat(KEY_SCALE, SCALE_DEFAULT);
        // 老版本/异常值兜底，避免算出 0 或者离谱的缩放把界面搞没
        if (v < SCALE_MIN || v > SCALE_MAX) return SCALE_DEFAULT;
        return v;
    }

    public void setScale(float v) {
        float clamped = Math.max(SCALE_MIN, Math.min(SCALE_MAX, v));
        sp.edit().putFloat(KEY_SCALE, clamped).commit();
    }

    public boolean keepAwake() {
        return sp.getBoolean(KEY_AWAKE, false);
    }

    public void setKeepAwake(boolean v) {
        sp.edit().putBoolean(KEY_AWAKE, v).commit();
    }

    /**
     * 规范化用户输入 / 分享进来的文本成可用入口地址。
     *
     * <p>规则：补 http:// 前缀、只取第一个空白前的部分、去掉结尾斜杠。
     * 保留 path 与 query——pocket 的分享链接可能带 {@code ?token=<PIN>}，带上可免输密码。
     *
     * @return 规范化后的地址；无法识别时返回空串。
     */
    public static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return "";
        }
        int ws = s.indexOf(' ');
        if (ws > 0) {
            s = s.substring(0, ws);
        }
        ws = s.indexOf('\n');
        if (ws > 0) {
            s = s.substring(0, ws);
        }
        if (!s.startsWith("http://") && !s.startsWith("https://")) {
            if (s.contains("://")) {
                return ""; // 其它 scheme（ftp:// 之类）不接受
            }
            s = "http://" + s;
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    // ------------------------------------------------------------------
    // 检查更新（UpdateCheck 用）
    // ------------------------------------------------------------------

    /** 上次检查更新的时间戳，0 = 从没查过。 */
    public long lastUpdateCheckAt() {
        return sp.getLong(KEY_UPDATE_AT, 0L);
    }

    public void setLastUpdateCheckAt(long v) {
        sp.edit().putLong(KEY_UPDATE_AT, v).commit();
    }

    /** 上次查到的远端版本号；null = 还不知道。 */
    public String lastKnownLatest() {
        return sp.getString(KEY_UPDATE_LATEST, null);
    }

    public void setLastKnownLatest(String v) {
        sp.edit().putString(KEY_UPDATE_LATEST, v).commit();
    }

    // ------------------------------------------------------------------
    // 已知地址（多地址自动选路用）
    // ------------------------------------------------------------------

    /**
     * 所有用过的入口地址，最近用的在前。
     *
     * 保留全部而不是只留一个：同一台电脑在不同网络下地址不同（家里局域网、
     * 出门 Tailscale），两个都得记着才谈得上自动选路。
     */
    public java.util.List<String> knownUrls() {
        String raw = sp.getString(KEY_KNOWN_URLS, "");
        java.util.List<String> out = new java.util.ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String part : raw.split("\n")) {
            String v = part.trim();
            if (!v.isEmpty() && !out.contains(v)) out.add(v);
        }
        return out;
    }

    /** 记住一个地址（去重、置顶、最多留 8 个）。 */
    public void rememberUrl(String url) {
        String v = normalize(url);
        if (v.isEmpty()) return;
        java.util.List<String> list = knownUrls();
        list.remove(v);
        list.add(0, v);
        while (list.size() > 8) list.remove(list.size() - 1);
        sp.edit().putString(KEY_KNOWN_URLS, String.join("\n", list)).commit();
    }

    /** 忘掉一个地址（用户删掉某条时用）。 */
    public void forgetUrl(String url) {
        java.util.List<String> list = knownUrls();
        list.remove(normalize(url));
        sp.edit().putString(KEY_KNOWN_URLS, String.join("\n", list)).commit();
    }

    /**
     * 最近打开过的会话 id。
     *
     * 只用于「继续最近」这个快捷方式 —— 不参与任何判断逻辑，所以允许过期
     * （会话被删了、跳到不存在的 id，DSH 自己会处理）。
     */
    public String lastSessionId() {
        return sp.getString(KEY_LAST_SESSION, null);
    }

    public void setLastSessionId(String v) {
        if (v == null || v.isEmpty()) return;
        sp.edit().putString(KEY_LAST_SESSION, v).commit();
    }
}
