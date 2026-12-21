package com.watchmemo.recorder;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public final class StorageHelper {

    private static final String PREFS = "watch_memo_prefs";
    private static final String KEY_SYNCED_PREFIX = "synced_";
    private static final String KEY_LAST_SYNC_MS = "last_sync_success_ms";
    private static final String KEY_LAST_REMIND_MS = "last_overdue_remind_ms";
    private static final String KEY_MAC_HOST = "mac_host";
    private static final String KEY_MAC_PORT = "mac_port";
    private static final String KEY_SLEEP_PAUSE_ENABLED = "sleep_pause_enabled";
    private static final String KEY_MONITOR_ENABLED = "monitor_enabled";

    private StorageHelper() {}

    public static File getRecordingsDir(Context context) {
        File base = context.getExternalFilesDir("recordings");
        if (base == null) {
            base = new File(context.getFilesDir(), "recordings");
        }
        if (!base.exists()) {
            base.mkdirs();
        }
        return base;
    }

    public static File createTempFile(Context context, long startTimeMs) {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US);
        String name = fmt.format(new Date(startTimeMs)) + "_tmp.mp4";
        return new File(getRecordingsDir(context), name);
    }

    public static File finalizeFile(File tempFile, long startTimeMs, int durationSec) {
        if (tempFile == null || !tempFile.exists()) {
            return null;
        }
        SimpleDateFormat fmt = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US);
        String finalName = fmt.format(new Date(startTimeMs)) + "_" + Math.max(1, durationSec) + "s.mp4";
        File target = new File(tempFile.getParentFile(), finalName);
        if (tempFile.renameTo(target)) {
            return target;
        }
        return tempFile;
    }

    public static List<File> listRecordings(Context context) {
        File dir = getRecordingsDir(context);
        File[] files = dir.listFiles((d, name) -> name.endsWith(".mp4") && !name.contains("_tmp.mp4"));
        List<File> list = new ArrayList<>();
        if (files != null) {
            Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
            list.addAll(Arrays.asList(files));
        }
        return list;
    }

    public static int getRecordingCount(Context context) {
        return listRecordings(context).size();
    }

    public static List<File> listUnsyncedRecordings(Context context) {
        List<File> all = listRecordings(context);
        List<File> pending = new ArrayList<>();
        for (File f : all) {
            if (!isSynced(context, f.getName())) {
                pending.add(f);
            }
        }
        return pending;
    }

    public static int getUnsyncedCount(Context context) {
        return listUnsyncedRecordings(context).size();
    }

    public static boolean isSynced(Context context, String fileName) {
        SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return sp.getBoolean(KEY_SYNCED_PREFIX + fileName, false);
    }

    public static void markSynced(Context context, String fileName) {
        SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        sp.edit()
                .putBoolean(KEY_SYNCED_PREFIX + fileName, true)
                .putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis())
                .apply();
    }

    public static void clearSyncMark(Context context, String fileName) {
        SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        sp.edit().remove(KEY_SYNCED_PREFIX + fileName).apply();
    }

    public static long getLastSyncSuccessMs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_SYNC_MS, 0L);
    }

    public static long getOldestUnsyncedMs(Context context) {
        List<File> pending = listUnsyncedRecordings(context);
        long oldest = Long.MAX_VALUE;
        for (File f : pending) {
            if (f.lastModified() > 0 && f.lastModified() < oldest) {
                oldest = f.lastModified();
            }
        }
        return oldest == Long.MAX_VALUE ? 0L : oldest;
    }

    public static long getLastOverdueRemindMs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_LAST_REMIND_MS, 0L);
    }

    public static void setLastOverdueRemindMs(Context context, long ms) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong(KEY_LAST_REMIND_MS, ms).apply();
    }

    public static void saveMacEndpoint(Context context, String host, int port) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_MAC_HOST, host)
                .putInt(KEY_MAC_PORT, port)
                .apply();
    }

    public static String getSavedMacHost(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_MAC_HOST, null);
    }

    public static int getSavedMacPort(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_MAC_PORT, 8765);
    }

    public static boolean isSleepPauseEnabled(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_SLEEP_PAUSE_ENABLED, true);
    }

    public static void setSleepPauseEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_SLEEP_PAUSE_ENABLED, enabled)
                .apply();
    }

    public static boolean isMonitorEnabled(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_MONITOR_ENABLED, false);
    }

    public static void setMonitorEnabled(Context context, boolean enabled) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_MONITOR_ENABLED, enabled)
                .apply();
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + "B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1fKB", bytes / 1024.0);
        return String.format(Locale.US, "%.2fMB", bytes / (1024.0 * 1024.0));
    }

    public static String formatDisplayName(String fileName) {
        // Supports both v0.2 (yyyyMMdd_HHmmss_42s.mp4) and v0.1 (yyyyMMdd_HHmmss_M1_42s.mp4)
        try {
            String base = fileName.replace(".mp4", "");
            String[] parts = base.split("_");
            if (parts.length >= 3 && parts[0].length() == 8 && parts[1].length() == 6) {
                String date = parts[0].substring(4, 6) + "-" + parts[0].substring(6, 8);
                String time = parts[1].substring(0, 2) + ":" + parts[1].substring(2, 4);
                String dur = parts[parts.length - 1];
                return date + " " + time + " (" + dur + ")";
            }
        } catch (Exception ignored) {
        }
        return fileName;
    }
}
