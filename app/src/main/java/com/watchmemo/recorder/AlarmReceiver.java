package com.watchmemo.recorder;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

/**
 * Receives exact backoff wake-up alarms from AlarmManager so Snapdragon W5 can sleep between sniffs.
 * Checks persisted monitor_enabled flag so process restarts never silently break the alarm chain.
 */
public class AlarmReceiver extends BroadcastReceiver {

    public static final String ACTION_SNIFF_ALARM = "com.watchmemo.recorder.SNIFF_ALARM";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!MonitorService.isRunning && !StorageHelper.isMonitorEnabled(context)) {
            return;
        }

        // Briefly hold a handoff wake lock until MonitorService acquires its own
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        if (pm != null) {
            PowerManager.WakeLock handoff = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WatchMemo::AlarmHandoff");
            handoff.acquire(5000);
        }

        Intent svc = new Intent(context, MonitorService.class);
        svc.setAction(MonitorService.ACTION_ALARM_WAKE);
        context.startForegroundService(svc);
    }
}
