package com.dsh.remote;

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
    /** 服务进程是否还活着（即使 TUN 尚未建立），用于旧系统识别自家 VPN。 */
    private static volatile boolean serviceAlive = false;

    private final android.os.Handler mainHandler =
        new android.os.Handler(android.os.Looper.getMainLooper());
    /** 只拉起引擎做登录时置 true；供主通知显示「登录服务运行中」。 */
    private static volatile boolean foregroundOnly = false;

    public static boolean isTunnelEstablished() {
        return tunnelEstablished;
    }

    public static boolean isForegroundOnly() {
        return foregroundOnly;
    }

    public static boolean isServiceAlive() {
        return serviceAlive;
    }

    /** 隧道状态有变时，让主常驻通知（WatchService）重算「网络环境」一行。 */
    private void refreshMainNotification() {
        try {
            com.dshgo.app.notify.SessionWatcher.INSTANCE.onTunnelChanged();
        } catch (Throwable ignored) {}
    }

    private void refreshMainNotificationLater() {
        mainHandler.post(new Runnable() {
            @Override public void run() {
                refreshMainNotification();
            }
        });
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
        if(change!=0) EventLog.event(this, "net", "vpn network change bits=" + change);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        serviceAlive = true;
        EventLog.event(this, "vpn.service", "create");
        Tunnel.get(this).ensureEngine();
        // 引擎会把 WantRunning 持久化到磁盘。用户已经停用时，进程/服务被系统
        // 重新拉起（null intent）不能继承旧的 WantRunning=true 自己建隧道。
        if (!com.dshgo.app.tunnel.TsTunnel.INSTANCE.wantsTunnel(this)) {
            EventLog.event(this, "vpn.service", "engine want reset (tunnel disabled)");
            try { Tunnel.get(this).setWantRunning(false); } catch (Throwable ignored) {}
        }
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
            foregroundOnly = false;
            refreshMainNotification();
            EventLog.event(this, "vpn.service", "stop command");
            close();
            stopSelf();
            // 引擎的 WantRunning 在队列里复位；即使前面还排着一次启动，它也会
            // 因为 stopped=true 提前退出，随后这条复位保证最终 WantRunning=false。
            commands.execute(() -> {
                try {
                    Tunnel.get(this).setWantRunning(false);
                } catch (Throwable t) {
                    android.util.Log.w("DSHVPN-JAVA", "stop: setWantRunning(false) failed: " + t);
                } finally {
                    close();
                    stopSelf();
                }
            });
            return START_NOT_STICKY;
        }
        if (ACTION_START_FOREGROUND_ONLY.equals(action)) {
            // Keep the engine alive during interactive login without building a
            // tunnel: the control channel stays paused unless a service runs.
            foregroundOnly = true;
            Tunnel.get(this).ensureEngine();
            refreshMainNotification();
            return START_NOT_STICKY;
        }
        foregroundOnly = false;
        refreshMainNotificationLater();
        // 终极闸门：不是用户明确启用（wants=true）就不允许启动/重建。
        // 覆盖 null intent（START_STICKY 系统重启）以及停用瞬间还在路上的 START。
        if (!com.dshgo.app.tunnel.TsTunnel.INSTANCE.wantsTunnel(this)) {
            stopped = true;
            EventLog.event(this, "vpn.service", "start ignored: tunnel disabled by user");
            refreshMainNotificationLater();
            try { close(); } catch (Throwable ignored) {}
            stopSelf();
            return START_NOT_STICKY;
        }
        // 系统只允许一条 VPN：别的 VPN 活跃时拒绝启动，绝不把槽位抢过来。
        if (com.dshgo.app.tunnel.TsTunnel.INSTANCE.otherVpnActive(this)) {
            stopped = true;
            EventLog.event(this, "vpn.service", "start deferred: other VPN active");
            refreshMainNotificationLater();
            stopSelf();
            return START_NOT_STICKY;
        }
        stopped = false;
        EventLog.event(this, "vpn.service", "start command, action=" + action);
        commands.execute(() -> {
            try {
                if (stopped) return;
                if (!com.dshgo.app.tunnel.TsTunnel.INSTANCE.wantsTunnel(this)) {
                    EventLog.event(this, "engine", "start aborted: tunnel disabled by user");
                    runCatchingStop();
                    return;
                }
                // 状态机：上一次可能停在半连接（WantRunning=true 但隧道已断），
                // 直接再置 true 会让引擎认为「已经想连了」，establish 永久不触发。
                // 先强制置 false 让引擎回到 idle，再置 true。
                Tunnel t = Tunnel.get(this);
                EventLog.event(this, "engine", "state before=" + t.backendState());
                t.setWantRunning(false);
                try { Thread.sleep(400); } catch (InterruptedException ignored) {}
                if (stopped) return;
                if (!com.dshgo.app.tunnel.TsTunnel.INSTANCE.wantsTunnel(this)) {
                    EventLog.event(this, "engine", "start aborted after idle: tunnel disabled by user");
                    runCatchingStop();
                    return;
                }
                if (com.dshgo.app.tunnel.TsTunnel.INSTANCE.otherVpnActive(this)) {
                    EventLog.event(this, "engine", "start deferred after idle: other VPN active");
                    runCatchingStop();
                    return;
                }
                t.setWantRunning(true);
                EventLog.event(this, "engine", "wantRunning=true, requesting vpn");
                if (!stopped) libtailscale.Libtailscale.requestVPN(this);
            } catch (Throwable t) {
                // 引擎/授权失败只记事件并停服务，不要让异常冒到进程顶层变成闪退。
                EventLog.event(this, "engine", "start failed: " + t.getClass().getSimpleName()
                    + " " + (t.getMessage() == null ? "" : t.getMessage()));
                runCatchingStop();
            }
        });
        // 不再让系统在进程被杀后用 null intent 复活服务：那样会绕过用户的停用。
        return START_NOT_STICKY;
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
            EventLog.event(this, "vpn", "newBuilder requested");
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
        refreshMainNotificationLater();
        try {
            libtailscale.Libtailscale.serviceDisconnect(this);
        } catch (Exception ignored) {}
    }

    @Override
    public void disconnectVPN() {
        tunnelEstablished = false;
        refreshMainNotificationLater();
        stopSelf();
    }

    @Override
    public void updateVpnStatus(boolean up) {
        // 引擎状态变化（包括外网断开/重连）时立即刷新主通知的网络环境一行。
        refreshMainNotificationLater();
    }

    // ------------------------------------------------ VpnService events

    @Override
    public void onDestroy() {
        stopped = true;
        serviceAlive = false;
        tunnelEstablished = false;
        foregroundOnly = false;
        mainHandler.post(new Runnable() {
            @Override public void run() {
                refreshMainNotification();
            }
        });
        try {
            // 旧版本曾用 42 号发独立的「DSH 隧道」通知；升级后确保它不残留。
            android.app.NotificationManager nm =
                (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(42);
        } catch (Throwable ignored) {}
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
        foregroundOnly = false;
        EventLog.event(this, "vpn.service", "revoked by system");
        // 另一个 VPN 接管槽位：退让，撤销 wants，防止网络回调/看门狗回头再抢。
        try { com.dshgo.app.tunnel.TsTunnel.INSTANCE.onRevoked(this); } catch (Throwable ignored) {}
        refreshMainNotificationLater();
        commands.execute(() -> Tunnel.get(this).setWantRunning(false));
        close();
        stopSelf();
        super.onRevoke();
    }

    // -------------------------------------------------------- plumbing

    /** TsBuilder 是静态内部类，只能通过 Context 回调所属服务实例。 */
    private static void refreshOwnerLater(android.content.Context ctx) {
        if (ctx instanceof TailscaleVpnService) {
            ((TailscaleVpnService) ctx).refreshMainNotificationLater();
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
            // 只允许「用户明确启用」时建隧道。引擎自己重试 establish（WantRunning
            // 持久化为 true、切网重连）也必须过这一关，否则停用后、或别的 VPN
            // 刚接管时，引擎仍会把系统唯一的 VPN 槽位抢走（beck.131）。
            final com.dshgo.app.tunnel.TsTunnel tunnel = com.dshgo.app.tunnel.TsTunnel.INSTANCE;
            if (!tunnel.wantsTunnel(ctx)) {
                android.util.Log.i("DSHVPN-JAVA", "establish blocked: tunnel disabled by user");
                refreshOwnerLater(ctx);
                return null;
            }
            if (tunnel.otherVpnActive(ctx)) {
                android.util.Log.i("DSHVPN-JAVA", "establish deferred: another VPN is active");
                EventLog.event(ctx, "vpn", "establish deferred: other VPN active");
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
            // 隧道刚建立：切网/冷启动时小组件的那次拉取可能早于 TUN 就绪而失败，
            // TUN 一旦可用立刻强制刷新一次，避免“明明能连上，卡片却写着未连接”。
            try {
                com.dshgo.app.notify.WidgetRefresher.INSTANCE.refresh(ctx.getApplicationContext(), true, null);
            } catch (Throwable ignored) {}
            return new libtailscale.ParcelFileDescriptor() {
                @Override public int detach() throws Exception {
                    return fd.detachFd();
                }
            };
        }
    }
}
