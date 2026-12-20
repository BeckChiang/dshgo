package com.dsh.remote;

/**
 * 隧道状态的统一文案（并入主常驻通知的网络环境一行，不再单独发通知）。
 *
 * 只有本应用的 TUN 真正建立、且 Tailscale 后端处于 Running 时，才允许显示
 * 「已连接」。服务在前台运行、登录保活、或后端自报旧状态，都不能当成隧道已通，
 * 否则用户会看到「专用隧道运行中」但外网其实根本连不上。
 * 抽成纯 Java 方法便于单测。
 */
public final class TunnelNotice {
    public static final String TITLE_CONNECTED = "DSHgo 专用隧道已连接";
    public static final String TITLE_CONNECTING = "DSHgo 专用隧道连接中";
    public static final String TITLE_DISCONNECTED = "DSHgo 专用隧道未连接";
    public static final String TITLE_LOGIN_SERVICE = "DSHgo 登录服务运行中";

    public final String title;
    public final String text;

    private TunnelNotice(String title, String text) {
        this.title = title;
        this.text = text;
    }

    public static TunnelNotice forState(boolean tunUp, String backendState, boolean foregroundOnly) {
        if (foregroundOnly) {
            return new TunnelNotice(TITLE_LOGIN_SERVICE, "隧道尚未连接，完成登录后自动连接");
        }
        String state = backendState == null ? "" : backendState.trim();
        if (tunUp) {
            if ("Running".equals(state)) {
                return new TunnelNotice(TITLE_CONNECTED, "仅 DSHgo 使用隧道，连接正常");
            }
            if ("Starting".equals(state)) {
                return new TunnelNotice(TITLE_CONNECTING, "隧道已建立，正在连接后端…");
            }
            return new TunnelNotice(TITLE_DISCONNECTED, "隧道通道已建立，但后端尚未连接，点此查看");
        }
        if ("Starting".equals(state)) {
            return new TunnelNotice(TITLE_CONNECTING, "正在建立隧道…");
        }
        if ("Running".equals(state)) {
            // 后端缓存还停在 Running，但本应用的 TUN 已经不在了：不能算已连接。
            return new TunnelNotice(TITLE_DISCONNECTED, "隧道尚未建立，点此查看状态");
        }
        if ("NeedsLogin".equals(state)) {
            return new TunnelNotice(TITLE_DISCONNECTED, "需要登录 Tailscale，点此查看");
        }
        if ("NeedsMachineAuth".equals(state)) {
            return new TunnelNotice(TITLE_DISCONNECTED, "等待设备授权，点此查看状态");
        }
        return new TunnelNotice(TITLE_DISCONNECTED, "隧道尚未建立，点此查看状态");
    }

    /** 去掉品牌前缀后的短文案，用于主通知「网络环境」一行。 */
    public String shortTitle() {
        return title.startsWith("DSHgo ") ? title.substring("DSHgo ".length()) : title;
    }
}
