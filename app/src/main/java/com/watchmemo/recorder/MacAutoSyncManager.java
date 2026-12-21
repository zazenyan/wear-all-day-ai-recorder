package com.watchmemo.recorder;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.json.JSONObject;

/**
 * Wi-Fi-only automatic sync to Mac Hub via mDNS (_watchmemo._tcp.) + saved IP fallback.
 * Never uses eSIM/cellular data, never deletes local watch recordings (double backup),
 * and posts a local watch notification if unsynced recordings exceed 10 days.
 */
public final class MacAutoSyncManager {

    private static final String TAG = "WatchMemoSync";
    private static final String SERVICE_TYPE = "_watchmemo._tcp.";
    private static final String OVERDUE_CHANNEL_ID = "watch_memo_overdue";
    private static final int OVERDUE_NOTIF_ID = 2002;
    private static final long TEN_DAYS_MS = 10L * 24L * 60L * 60L * 1000L;
    private static final long ONE_DAY_MS = 24L * 60L * 60L * 1000L;

    private static final AtomicBoolean syncing = new AtomicBoolean(false);
    public static volatile String lastSyncMessage = "";

    public interface SyncCallback {
        void onResult(boolean success, String message, int uploadedCount);
    }

    private MacAutoSyncManager() {}

    public static boolean isSyncing() {
        return syncing.get();
    }

    public static Network getWifiNetwork(Context context) {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return null;
        Network[] all = cm.getAllNetworks();
        for (Network net : all) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(net);
            if (caps != null
                    && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                return net;
            }
        }
        return null;
    }

    public static void syncPendingAsync(Context context, SyncCallback callback) {
        final Context appCtx = context.getApplicationContext();
        if (!syncing.compareAndSet(false, true)) {
            if (callback != null) callback.onResult(false, "正在同步中...", 0);
            return;
        }
        new Thread(() -> {
            int uploaded = 0;
            try {
                List<File> pending = StorageHelper.listUnsyncedRecordings(appCtx);
                if (pending.isEmpty()) {
                    lastSyncMessage = "全部已同步";
                    if (callback != null) callback.onResult(true, "全部已同步", 0);
                    return;
                }

                Network wifiNet = getWifiNetwork(appCtx);
                if (wifiNet == null) {
                    lastSyncMessage = "未连Wi-Fi，跳过上传";
                    if (callback != null) callback.onResult(false, "请连接Wi-Fi后同步", 0);
                    return;
                }

                Endpoint ep = findMacEndpoint(appCtx, wifiNet);
                if (ep == null) {
                    lastSyncMessage = "同Wi-Fi未发现Mac";
                    if (callback != null) callback.onResult(false, "未找到Mac接收端", 0);
                    return;
                }

                StorageHelper.saveMacEndpoint(appCtx, ep.host, ep.port);

                for (File f : pending) {
                    if (!f.exists() || f.length() == 0) continue;
                    // Re-verify Wi-Fi before each file so it NEVER falls back to eSIM
                    Network currentWifi = getWifiNetwork(appCtx);
                    if (currentWifi == null) break;
                    boolean ok = uploadSingleFile(currentWifi, ep.host, ep.port, f);
                    if (ok) {
                        StorageHelper.markSynced(appCtx, f.getName());
                        uploaded++;
                    } else {
                        break;
                    }
                }

                if (uploaded > 0) {
                    lastSyncMessage = "已同步 " + uploaded + " 条到Mac";
                    if (callback != null) callback.onResult(true, lastSyncMessage, uploaded);
                } else {
                    lastSyncMessage = "上传未完成，稍后重试";
                    if (callback != null) callback.onResult(false, lastSyncMessage, 0);
                }
            } catch (Exception e) {
                Log.w(TAG, "Sync failed", e);
                lastSyncMessage = "同步异常: " + e.getClass().getSimpleName();
                if (callback != null) callback.onResult(false, lastSyncMessage, uploaded);
            } finally {
                syncing.set(false);
                broadcastRefresh(appCtx);
            }
        }, "WatchMemoWifiSync").start();
    }

    public static void checkTenDayOverdueReminder(Context context) {
        Context appCtx = context.getApplicationContext();
        int unsynced = StorageHelper.getUnsyncedCount(appCtx);
        if (unsynced <= 0) return;

        long now = System.currentTimeMillis();
        long lastRemind = StorageHelper.getLastOverdueRemindMs(appCtx);
        if (now - lastRemind < ONE_DAY_MS) return;

        long oldestUnsynced = StorageHelper.getOldestUnsyncedMs(appCtx);
        long lastSync = StorageHelper.getLastSyncSuccessMs(appCtx);
        long reference = (lastSync > 0) ? Math.max(lastSync, oldestUnsynced) : oldestUnsynced;
        if (reference <= 0) return;

        if (now - reference >= TEN_DAYS_MS) {
            StorageHelper.setLastOverdueRemindMs(appCtx, now);
            postOverdueNotification(appCtx, unsynced);
        }
    }

    private static void postOverdueNotification(Context context, int unsyncedCount) {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;

        NotificationChannel ch = new NotificationChannel(
                OVERDUE_CHANNEL_ID,
                "同步超时提醒",
                NotificationManager.IMPORTANCE_HIGH
        );
        ch.enableVibration(true);
        nm.createNotificationChannel(ch);

        Intent openVault = new Intent(context, VaultActivity.class);
        PendingIntent pi = PendingIntent.getActivity(context, 2, openVault, PendingIntent.FLAG_UPDATE_CURRENT);

        Notification notif = new Notification.Builder(context, OVERDUE_CHANNEL_ID)
                .setContentTitle("声记：超过10天未同步")
                .setContentText("还有 " + unsyncedCount + " 条录音未同步到Mac，请连接同一Wi-Fi")
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        nm.notify(OVERDUE_NOTIF_ID, notif);
    }

    private static Endpoint findMacEndpoint(Context context, Network wifiNet) {
        // 1. Fast path: test previously saved Mac IP first (~150ms on LAN)
        String savedHost = StorageHelper.getSavedMacHost(context);
        int savedPort = StorageHelper.getSavedMacPort(context);
        if (savedHost != null && !savedHost.isEmpty()) {
            if (pingHealth(wifiNet, savedHost, savedPort)) {
                return new Endpoint(savedHost, savedPort);
            }
        }

        // 2. Discover via mDNS (_watchmemo._tcp.)
        return discoverViaMdns(context, wifiNet);
    }

    private static Endpoint discoverViaMdns(Context context, Network wifiNet) {
        NsdManager nsd = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
        if (nsd == null) return null;

        WifiManager.MulticastLock mLock = null;
        try {
            WifiManager wm = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                mLock = wm.createMulticastLock("WatchMemoMdns");
                mLock.setReferenceCounted(false);
                mLock.acquire();
            }
        } catch (Exception ignored) {
        }

        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Endpoint> found = new AtomicReference<>(null);
        AtomicBoolean resolving = new AtomicBoolean(false);

        NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override
            public void onStartDiscoveryFailed(String serviceType, int errorCode) {
                latch.countDown();
            }

            @Override
            public void onStopDiscoveryFailed(String serviceType, int errorCode) {}

            @Override
            public void onDiscoveryStarted(String regType) {}

            @Override
            public void onDiscoveryStopped(String serviceType) {}

            @Override
            public void onServiceFound(NsdServiceInfo serviceInfo) {
                if (found.get() != null) return;
                if (!resolving.compareAndSet(false, true)) return;
                nsd.resolveService(serviceInfo, new NsdManager.ResolveListener() {
                    @Override
                    public void onResolveFailed(NsdServiceInfo info, int errorCode) {
                        resolving.set(false);
                    }

                    @Override
                    public void onServiceResolved(NsdServiceInfo info) {
                        InetAddress host = info.getHost();
                        int port = info.getPort();
                        // Prefer IPv4 addresses on LAN (ignore link-local IPv6 fe80:: which breaks plain URLs)
                        if (host instanceof Inet4Address && port > 0) {
                            String ip = host.getHostAddress();
                            if (ip != null && pingHealth(wifiNet, ip, port)) {
                                found.set(new Endpoint(ip, port));
                                latch.countDown();
                                return;
                            }
                        }
                        resolving.set(false);
                    }
                });
            }

            @Override
            public void onServiceLost(NsdServiceInfo serviceInfo) {}
        };

        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
            latch.await(4500, TimeUnit.MILLISECONDS);
        } catch (Exception e) {
            Log.w(TAG, "mDNS discovery error", e);
        } finally {
            try {
                nsd.stopServiceDiscovery(listener);
            } catch (Exception ignored) {
            }
            if (mLock != null && mLock.isHeld()) {
                try {
                    mLock.release();
                } catch (Exception ignored) {
                }
            }
        }
        return found.get();
    }

    private static boolean pingHealth(Network wifiNet, String host, int port) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://" + host + ":" + port + "/health");
            conn = (HttpURLConnection) wifiNet.openConnection(url);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(1500);
            conn.setReadTimeout(1500);
            int code = conn.getResponseCode();
            return code == 200;
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static boolean uploadSingleFile(Network wifiNet, String host, int port, File file) {
        HttpURLConnection conn = null;
        try {
            String encodedName = URLEncoder.encode(file.getName(), "UTF-8");
            URL url = new URL("http://" + host + ":" + port + "/upload?filename=" + encodedName);
            conn = (HttpURLConnection) wifiNet.openConnection(url);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(30000);
            conn.setFixedLengthStreamingMode(file.length());
            conn.setRequestProperty("Content-Type", "audio/mp4");
            conn.setRequestProperty("X-File-Size", String.valueOf(file.length()));
            conn.setRequestProperty("X-File-Modified", String.valueOf(file.lastModified()));

            byte[] buf = new byte[16384];
            try (BufferedInputStream in = new BufferedInputStream(new FileInputStream(file));
                 OutputStream out = conn.getOutputStream()) {
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                out.flush();
            }

            int code = conn.getResponseCode();
            if (code == 200) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = br.readLine()) != null) {
                        sb.append(line);
                    }
                    String resp = sb.toString().trim();
                    if (resp.isEmpty()) return false;
                    JSONObject obj = new JSONObject(resp);
                    return obj.optBoolean("ok", false);
                }
            }
            return false;
        } catch (Exception e) {
            Log.w(TAG, "Upload failed for " + file.getName(), e);
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static void broadcastRefresh(Context context) {
        Intent intent = new Intent(MonitorService.ACTION_STATE_CHANGED);
        intent.setPackage(context.getPackageName());
        context.sendBroadcast(intent);
    }

    private static final class Endpoint {
        final String host;
        final int port;

        Endpoint(String host, int port) {
            this.host = host;
            this.port = port;
        }
    }
}
