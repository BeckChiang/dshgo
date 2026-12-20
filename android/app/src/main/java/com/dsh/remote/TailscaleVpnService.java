package com.dsh.remote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import com.dshgo.app.MainActivity;
import android.app.PendingIntent;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.system.OsConstants;

import com.dshgo.app.data.EventLog;

import java.util.UUID;

/**
 * The in-app VPN service. This is the deep-integration piece: the Tailscale
 * engine runs in our process and establishes the tunnel through this service,
 * so there is never a second VPN app or a foreign UI.
 */
public class TailscaleVpnService extends VpnService implements libtailscale.IPNService {

    public static final String ACTION_START = "com.dsh.remote.START_TUNNEL";
    public static final String ACTION_STOP = "com.dsh.remote.STOP_TUNNEL";
    public static final String ACTION_START_FOREGROUND_ONLY = "com.dsh.remote.START_FOREGROUND_ONLY";
    private static final String CHANNEL = "dsh_tunnel";
    private static final int NOTIFICATION_ID = 42;
    /** 常驻通知刷新间隔：足够跟上隧道建立/断开，又不会让状态轮询变得吵闹。 */
    private static final long NOTICE_REFRESH_MS = 2000L;

    private final String randomID = UUID.randomUUID().toString();
    private static final java.util.concurrent.ExecutorService commands =
        java.util.concurrent.Executors.newSingleThreadExecutor();
    private volatile boolean stopped;
    /**
     * 本应用自己的 VpnService 是否真的通过 establish() 拿到了 TUN fd。
     * 不能用「系统里有没有 tun* 接口」判断 —— Clash 等其它 VPN 也会留下 tun 接口，
     * 那样会把别的 VPN 误判成「我们的隧道已建立」（beck.67）。
     */
    private static volatile boolean tunnelEstablished = false;

    private final android.os.Handler noticeHandler =
        new android.os.Handler(android.os.Looper.getMainLooper());
    private volatile boolean noticeTickerRunning = false;
    private volatile boolean foregroundOnly = false;
    private volatile boolean foregroundShown = false;
    /** 只在主线程读写；用来跳过文案没变化的重复 notify。 */
    private String lastNoticeTitle = "";
    private String lastNoticeText = "";

    /**
     * 周期刷新通知文案。后端状态可能滞后于 TUN，网络切换时也可能先掉后端再掉 TUN，
     * 因此不能只在 onStartCommand 里写死一次「运行中」。每拍顺手触发引擎状态刷新
     * （Tunnel.status 自带 4 秒缓存与后台线程），再按真实状态重写通知。
     */
    private final Runnable noticeTicker = new Runnable() {
        @Override public void run() {
            if (!noticeTickerRunning) return;
            refreshNotification();
            if (noticeTickerRunning) {
                noticeHandler.postDelayed(this, NOTICE_REFRESH_MS);
            }
        }
    };

    public static boolean isTunnelEstablished() {
        return tunnelEstablished;
    }

    private android.net.ConnectivityManager.NetworkCallback underlyingCb;
    private final java.util.LinkedHashSet<android.net.Network> physicalNetworks =
        new java.util.LinkedHashSet<>();

    private final NetworkChangePolicy pathPolicy=new NetworkChangePolicy();

    private void updateUnderlyingNetworks() {
        // null delegates selection to Android when no physical network is known.
        // An empty array explicitly tells Android the VPN has NO connectivity.
        android.net.ConnectivityManager cm = (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        android.net.Network preferred = SecureStore.physicalNetwork(cm);
        android.net.LinkProperties lp=preferred==null?null:cm.getLinkProperties(preferred);
        android.net.NetworkCapabilities caps=preferred==null?null:cm.getNetworkCapabilities(preferred);
        String dns=lp==null?"":lp.getInterfaceName()+"|"+lp.getDnsServers()+"|"+lp.getDomains();
        int change=pathPolicy.update(preferred==null?0:preferred.getNetworkHandle(),
            caps!=null&&caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED),dns);
        if((change&(NetworkChangePolicy.INITIAL|NetworkChangePolicy.PATH))!=0)
            setUnderlyingNetworks(preferred==null?null:new android.net.Network[]{preferred});
        if((change&(NetworkChangePolicy.INITIAL|NetworkChangePolicy.PATH|NetworkChangePolicy.DNS))!=0)
            libtailscale.Libtailscale.onDNSConfigChanged(lp==null?"":lp.getInterfaceName());
        if(change!=0)Diagnostics.event(this,15,change,0);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        EventLog.event(this, "vpn.service", "create");
        Tunnel.get(this).ensureEngine();
        EventLog.event(this, "vpn.service", "engine ready");
        watchUnderlyingNetwork();
    }

    /** Keep the tunnel bound to the active network (WiFi <-> cellular handover). */
    private void watchUnderlyingNetwork() {
        try {
            android.net.ConnectivityManager cm =
                (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            underlyingCb = new android.net.ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(android.net.Network n) {
                    physicalNetworks.add(n);
                    updateUnderlyingNetworks();
                }

                @Override public void onLost(android.net.Network n) {
                    physicalNetworks.remove(n);
                    updateUnderlyingNetworks();
                }

                @Override public void onCapabilitiesChanged(android.net.Network n, android.net.NetworkCapabilities c) {
                    updateUnderlyingNetworks();
                }

                @Override public void onLinkPropertiesChanged(android.net.Network n, android.net.LinkProperties p) {
                    updateUnderlyingNetworks();
                }
            };
            cm.registerNetworkCallback(
                new android.net.NetworkRequest.Builder()
                    .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .build(), underlyingCb);
        } catch (Exception ignored) {}
    }

    /** 启动失败时收尾：停掉自己，别让异常冒到进程顶层。 */
    private void runCatchingStop() {
        try {
            stopped = true;
            close();
            stopSelf();
        } catch (Throwable ignored) {}
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            stopped = true;
            tunnelEstablished = false;
            cancelNotification();
            commands.execute(() -> Tunnel.get(this).setWantRunning(false));
            close();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_START_FOREGROUND_ONLY.equals(action)) {
            // Keep the engine alive during interactive login without building a
            // tunnel: the control channel stays paused unless a service runs.
            foregroundOnly = true;
            Tunnel.get(this).ensureEngine();
            showNotification();
            startNoticeTicker();
            return START_NOT_STICKY;
        }
        foregroundOnly = false;
        showNotification();
        startNoticeTicker();
        stopped = false;
        EventLog.event(this, "vpn.service", "start command, action=" + action);
        commands.execute(() -> {
            try {
                if (stopped) return;
                // 状态机：上一次可能停在半连接（WantRunning=true 但隧道已断），
                // 直接再置 true 会让引擎认为「已经想连了」，establish 永久不触发。
                // 先强制置 false 让引擎回到 idle，再置 true。
                Tunnel t = Tunnel.get(this);
                EventLog.event(this, "engine", "state before=" + t.backendState());
                t.setWantRunning(false);
                try { Thread.sleep(400); } catch (InterruptedException ignored) {}
                if (stopped) return;
                t.setWantRunning(true);
                EventLog.event(this, "engine", "wantRunning=true, requesting vpn");
                if (!stopped) libtailscale.Libtailscale.requestVPN(this);
            } catch (Throwable t) {
                // 引擎/授权失败只记事件并停服务，不要让异常冒到进程顶层变成闪退。
                EventLog.event(this, "engine", "start failed: " + t.getClass().getSimpleName()
                    + " " + (t.getMessage() == null ? "" : t.getMessage()));
                Diagnostics.event(this, 10, 0, 0);
                runCatchingStop();
            }
        });
        return START_STICKY;
    }

    // -------------------------------------------- libtailscale.IPNService

    @Override
    public String id() {
        return randomID;
    }

    @Override
    public boolean protect(int fd) {
        return super.protect(fd);
    }

    // Strong refs so neither the android Builder nor the Go-facing adapter can
    // be collected while the engine still holds a refnum to them.
    private static volatile Object keepAndroidBuilder;
    private static volatile Object keepGoBuilder;
    /** 包名查不到时置 true：宁可 establish 返回 null（隧道起不来），
     *  也不要建一条没有任何 allowedApplication 限制的全局 VPN。 */
    private static volatile boolean blockEstablish;

    @Override
    public libtailscale.VPNServiceBuilder newBuilder() {
        Builder builder = null;
        try {
            Diagnostics.event(this,8,1,0);
            builder = new Builder()
                .setConfigureIntent(PendingIntent.getActivity(this, 0,
                    new Intent(this, MainActivity.class),
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE))
                .allowFamily(OsConstants.AF_INET)
                .allowFamily(OsConstants.AF_INET6)
                .addDnsServer("100.100.100.100");
            // 整个 tailnet 网段都要走隧道：只加 100.100.100.100/32 时，
            // 去 100.x 对端设备的流量会绕开隧道走运营商网络，外网就永远连不上。
            // 注意 addRoute(String,int) 的第一个参数必须是纯数字地址，掩码单独传：
            // 传 "100.64.0.0/10" 会抛 IllegalArgumentException: Not a numeric address，
            // 而 Java 异常跨 gomobile 边界后 Go 侧拿到的是 null builder，
            // net.go 里 builder.SetMTU 直接 nil 解引用 → 整个进程 SIGABRT（beck.19/20 的闪退）。
            try {
                builder.addRoute("100.64.0.0", 10);
            } catch (Throwable t) {
                // 网段路由是增强项：失败只降级成「只有 MagicDNS /32」，不抛给 Go。
                android.util.Log.w("DSHVPN-JAVA", "newBuilder: route 100.64.0.0/10 skipped", t);
            }
            try {
                builder.addRoute("100.100.100.100", 32);
            } catch (Throwable t) {
                android.util.Log.w("DSHVPN-JAVA", "newBuilder: route 100.100.100.100/32 skipped", t);
            }
            try {
                // Fail closed if the package cannot be selected: never establish
                // an unrestricted VPN that changes other applications' routing.
                // 查不到自己的包名时不抛（抛了就是上面那条闪退路径），改成禁止 establish。
                builder.addAllowedApplication(getPackageName());
            } catch (android.content.pm.PackageManager.NameNotFoundException e) {
                blockEstablish = true;
                EventLog.event(this, "vpn", "allowed app lookup failed; establish blocked");
                android.util.Log.e("DSHVPN-JAVA", "newBuilder: allowed app missing, establish blocked", e);
            }
            TsBuilder ts = new TsBuilder(builder, this);
            keepAndroidBuilder = builder;
            keepGoBuilder = ts;
            return ts;
        } catch (Throwable t) {
            // 永远不抛：Java 异常跨 gomobile 边界会让 Go 拿到 nil builder 并崩进程。
            // 这里降级返回一个能用的 builder，让引擎至少拿到 TUN 并自行决定链路状态。
            android.util.Log.e("DSHVPN-JAVA", "newBuilder degraded: " + t, t);
            EventLog.event(this, "vpn", "newBuilder degraded: " + t.getClass().getSimpleName());
            Builder fallback = builder != null ? builder
                : new Builder().addDnsServer("100.100.100.100");
            TsBuilder ts = new TsBuilder(fallback, this);
            keepAndroidBuilder = fallback;
            keepGoBuilder = ts;
            return ts;
        }
    }

    @Override
    public void close() {
        tunnelEstablished = false;
        refreshNotificationLater();
        try {
            libtailscale.Libtailscale.serviceDisconnect(this);
        } catch (Exception ignored) {}
    }

    @Override
    public void disconnectVPN() {
        tunnelEstablished = false;
        refreshNotificationLater();
        stopSelf();
    }

    @Override
    public void updateVpnStatus(boolean up) {
        // 引擎状态变化（包括外网断开/重连）时立即刷新常驻通知，不等下一拍。
        refreshNotificationLater();
    }

    // ------------------------------------------------ VpnService events

    @Override
    public void onDestroy() {
        stopped = true;
        tunnelEstablished = false;
        cancelNotification();
        if (underlyingCb != null) {
            try {
                ((android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE))
                    .unregisterNetworkCallback(underlyingCb);
            } catch (Exception ignored) {}
            underlyingCb = null;
        }
        close();
        super.onDestroy();
    }

    @Override
    public void onRevoke() {
        stopped = true;
        tunnelEstablished = false;
        cancelNotification();
        commands.execute(() -> Tunnel.get(this).setWantRunning(false));
        close();
        stopSelf();
        super.onRevoke();
    }

    // -------------------------------------------------------- plumbing

    private Notification buildNotification(TunnelNotice notice, PendingIntent pi) {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
            ? new Notification.Builder(this, CHANNEL)
            : new Notification.Builder(this);
        b.setSmallIcon(com.dshgo.app.R.drawable.ic_notify_f)
            .setContentTitle(notice.title)
            .setContentText(notice.text)
            .setContentIntent(pi)
            .setOngoing(true);
        return b.build();
    }

    private PendingIntent contentIntent() {
        return PendingIntent.getActivity(this, 0,
            new Intent(this, MainActivity.class),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private String currentBackendState() {
        try {
            return Tunnel.get(this).backendState();
        } catch (Throwable t) {
            return "";
        }
    }

    private TunnelNotice currentNotice() {
        return TunnelNotice.forState(
            tunnelEstablished, currentBackendState(), foregroundOnly);
    }

    private void startNoticeTicker() {
        noticeTickerRunning = true;
        noticeHandler.removeCallbacks(noticeTicker);
        noticeHandler.postDelayed(noticeTicker, NOTICE_REFRESH_MS);
    }

    private void refreshNotificationLater() {
        if (!noticeTickerRunning) return;
        noticeHandler.post(new Runnable() {
            @Override public void run() {
                if (noticeTickerRunning) refreshNotification();
            }
        });
    }

    /** TsBuilder 是静态内部类，只能通过 Context 回调所属服务实例。 */
    private static void refreshOwnerLater(android.content.Context ctx) {
        if (ctx instanceof TailscaleVpnService) {
            ((TailscaleVpnService) ctx).refreshNotificationLater();
        }
    }

    /** 按真实状态更新已展示的前台通知；文案没变就不打扰系统。 */
    private void refreshNotification() {
        if (!foregroundShown) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        TunnelNotice notice = currentNotice();
        if (notice.title.equals(lastNoticeTitle) && notice.text.equals(lastNoticeText)) return;
        lastNoticeTitle = notice.title;
        lastNoticeText = notice.text;
        try {
            nm.notify(NOTIFICATION_ID, buildNotification(notice, contentIntent()));
            EventLog.event(this, "vpn.fgs", "notice: " + notice.title);
        } catch (Throwable t) {
            EventLog.event(this, "vpn.fgs", "notice update failed: " + t.getClass().getSimpleName());
        }
    }

    private void cancelNotification() {
        noticeTickerRunning = false;
        noticeHandler.removeCallbacks(noticeTicker);
        foregroundShown = false;
        lastNoticeTitle = "";
        lastNoticeText = "";
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIFICATION_ID);
        } catch (Throwable ignored) {}
    }

    private void showNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "DSH 隧道",
                NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        PendingIntent pi = contentIntent();
        TunnelNotice notice = currentNotice();
        Notification notification = buildNotification(notice, pi);
        try {
            // Android 14+ 起 startForeground 必须带类型，否则抛 MissingForegroundServiceTypeException。
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification,
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIFICATION_ID, notification);
            }
            foregroundShown = true;
            lastNoticeTitle = notice.title;
            lastNoticeText = notice.text;
            EventLog.event(this, "vpn.fgs", "ok type=specialUse");
        } catch (Throwable t) {
            // 前台通知失败不该让整个 App 崩：隧道即使没有常驻通知也能继续跑一会儿，
            // 真正的问题留给 UI 的「隧道状态」去显示。
            EventLog.event(this, "vpn.fgs", "specialUse failed: " + t.getClass().getSimpleName());
            Diagnostics.event(this, 9, 0, 0);
            // 有些 ROM 对 specialUse 有额外策略，退一步用两参重载（系统按清单里的类型推导）。
            try {
                startForeground(NOTIFICATION_ID, notification);
                foregroundShown = true;
                lastNoticeTitle = notice.title;
                lastNoticeText = notice.text;
                EventLog.event(this, "vpn.fgs", "fallback 2-arg ok");
            } catch (Throwable ignored) {
                EventLog.event(this, "vpn.fgs", "fallback 2-arg failed: "
                    + ignored.getClass().getSimpleName());
            }
        }
    }

    /** Wraps android's VpnService.Builder for the Go engine. */
    public static final String TS_ERROR = "ts_error";

    static final class TsBuilder implements libtailscale.VPNServiceBuilder {
        private final VpnService.Builder b;
        private final android.content.Context ctx;

        TsBuilder(VpnService.Builder b, android.content.Context ctx) {
            this.b = b;
            this.ctx = ctx;
        }

        @Override public void setMTU(int mtu) { b.setMtu(mtu); }
        @Override public void addDNSServer(String s) { b.addDnsServer(s); }
        @Override public void addSearchDomain(String s) { b.addSearchDomain(s); }
        @Override public void addRoute(String addr, int p) { b.addRoute(addr, p); }
        @Override public void excludeRoute(String addr, int p) {
            if (Build.VERSION.SDK_INT >= 33) {
                try {
                    java.net.InetAddress in = java.net.InetAddress.getByName(addr);
                    b.excludeRoute(new android.net.IpPrefix(in, p));
                } catch (Exception ignored) {}
            }
        }
        @Override public void addAddress(String addr, int p) { b.addAddress(addr, p); }
        @Override public libtailscale.ParcelFileDescriptor establish() throws Exception {
            if (blockEstablish) {
                android.util.Log.e("DSHVPN-JAVA", "establish blocked: no allowed application");
                Prefs.get(ctx).edit().putString(TS_ERROR, "建立失败：没有可用的应用名单").apply();
                refreshOwnerLater(ctx);
                return null;
            }
            final ParcelFileDescriptor fd = b.establish();
            if (fd == null) {
                // establish() 返回 null 的两个常见原因：用户还没同意 VpnService.prepare()，
                // 或者**已经有一个系统 VPN 在跑**（Android 同一时间只允许一条 VPN）。
                // 后者是用户反馈「开了 VPN 就建不起隧道」的根因，日志里写清楚便于排查。
                android.util.Log.e("DSHVPN-JAVA",
                        "establish returned null: another VPN may be active (Android allows only one)");
                Prefs.get(ctx).edit().putString(TS_ERROR,
                        "隧道建不起来：手机已有别的 VPN 在跑（系统只允许同时一条），或授权被撤销").apply();
                refreshOwnerLater(ctx);
                return null;
            }
            Prefs.get(ctx).edit().remove(TS_ERROR).apply();
            tunnelEstablished = true;
            refreshOwnerLater(ctx);
            return new libtailscale.ParcelFileDescriptor() {
                @Override public int detach() throws Exception {
                    return fd.detachFd();
                }
            };
        }
    }
}
