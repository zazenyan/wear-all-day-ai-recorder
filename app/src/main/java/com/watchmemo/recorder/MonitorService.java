package com.watchmemo.recorder;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Calendar;
import java.util.Locale;

/**
 * Low-power all-day voice monitoring service (v0.2.2):
 *  - Four-level adaptive backoff ladder (10s -> 30s -> 1m -> 5m) with true WakeLock release between sniffs
 *  - Guaranteed single-exit AlarmClock scheduling + Handler self-healing watchdog (eliminates 0/12 stall bug)
 *  - Persisted monitor_enabled state so process restarts never break the alarm chain
 *  - 8kHz 1.5s voice-band FFT sniff (300-3400Hz) to reject white noise / typing / page flips
 *  - 16kHz hardware AAC .mp4 recording: min 10s, returns to L1 (10s) after 10s continuous silence; discards <2.5s speech
 *  - Discarded short false alarms do NOT reset backoff tier
 *  - Hardware Step Counter boost: ONLY boosts L2/L3/L4 back to L1 when user actually walks >= 15 steps
 *  - Runs while worn, off-body, and charging (charging locks L1); pauses ONLY during detected nighttime sleep
 *  - 0-IPC when screen is off; exact system battery % drain tracking; Wi-Fi-only auto-sync to Mac + 10-day reminder
 */
public class MonitorService extends Service {

    private static final String TAG = "WatchMemoMonitor";
    private static final String CHANNEL_ID = "watch_memo_monitor";
    private static final int NOTIFICATION_ID = 1001;

    public static final String ACTION_START = "com.watchmemo.recorder.ACTION_START";
    public static final String ACTION_STOP = "com.watchmemo.recorder.ACTION_STOP";
    public static final String ACTION_ALARM_WAKE = "com.watchmemo.recorder.ACTION_ALARM_WAKE";
    public static final String ACTION_SYNC_NOW = "com.watchmemo.recorder.ACTION_SYNC_NOW";
    public static final String ACTION_STATE_CHANGED = "com.watchmemo.recorder.STATE_CHANGED";

    public static final int STATE_STOPPED = 0;
    public static final int STATE_LISTENING = 1;
    public static final int STATE_SNIFFING = 2;
    public static final int STATE_RECORDING = 3;
    public static final int STATE_SLEEP_PAUSED = 4;

    // Backoff tiers: L1=10s (12x), L2=30s (4x), L3=60s (5x), L4=300s (valley)
    private static final int[] TIER_INTERVAL_SEC = {10, 30, 60, 300};
    private static final int[] TIER_QUIET_LIMIT = {12, 4, 5, Integer.MAX_VALUE};
    private static final String[] TIER_LABELS = {"10s档", "30s档", "1m档", "5m档"};

    // Sniff & record constants
    private static final int SNIFF_RATE = 8000;
    private static final int SNIFF_FRAME_SAMPLES = 256; // 32ms at 8kHz
    private static final int SNIFF_WARMUP_FRAMES = 7;   // ~224ms hardware warm-up discard
    private static final int SNIFF_ACTIVE_FRAMES = 47;  // ~1.50s effective sniff window
    private static final int SNIFF_TRIGGER_FRAMES = 7;  // ~224ms sustained voice band

    private static final int REC_RATE = Mp4AudioWriter.SAMPLE_RATE; // 16000 Hz
    private static final int REC_FRAME_SAMPLES = 512; // 32ms at 16kHz
    private static final int REC_FRAME_BYTES = REC_FRAME_SAMPLES * 2;
    private static final long MIN_RECORD_MS = 10_000L;
    private static final long SILENCE_STOP_MS = 10_000L;
    private static final long MIN_SPEECH_KEEP_MS = 2_500L;
    private static final long MAX_SEGMENT_MS = 30L * 60L * 1000L;

    private static final int WALK_BOOST_STEPS = 15;
    private static final long STILL_FOR_SLEEP_MS = 30L * 60L * 1000L;
    private static final float DARK_LUX_THRESHOLD = 6.0f;

    // Live volatile state read by MainActivity
    public static volatile boolean isRunning = false;
    public static volatile int state = STATE_STOPPED;
    public static volatile int currentTierIndex = 0; // 0..3
    public static volatile int quietCountInTier = 0;
    public static volatile int currentRecordSec = 0;
    public static volatile int currentAudioLevel = 0;
    public static volatile String lastStatusNote = "";

    // Battery % drain stats (exact system battery percentage scale)
    public static volatile long monitorStartMs = 0L;
    public static volatile int cumulativeBatteryDrainPct = 0;
    public static volatile boolean isChargingNow = false;
    private int lastBatteryPct = -1;

    private PowerManager powerManager;
    private PowerManager.WakeLock activeWakeLock;
    private SensorManager sensorManager;
    private Sensor stepCounterSensor;
    private Sensor lightSensor;
    private boolean stepListenerRegistered = false;
    private float baselineSteps = -1f;
    private float latestSteps = -1f;

    private volatile float lastAmbientLux = 100f;
    private volatile long lastWalkOrScreenMs = 0L;
    private volatile boolean stopRequested = false;
    private volatile boolean workerBusy = false;
    private volatile boolean pendingBoostToL1 = false;
    private Thread workerThread;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable timerRunnable = () -> {
        if (isRunning && !stopRequested && !workerBusy) {
            triggerSniffCycle();
        }
    };

    private ConnectivityManager connectivityManager;
    private ConnectivityManager.NetworkCallback wifiCallback;

    private final BroadcastReceiver systemReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String act = intent.getAction();
            if (Intent.ACTION_BATTERY_CHANGED.equals(act)) {
                handleBatteryUpdate(intent);
            } else if (Intent.ACTION_SCREEN_ON.equals(act)) {
                lastWalkOrScreenMs = System.currentTimeMillis();
                if (isRunning && state == STATE_SLEEP_PAUSED) {
                    Log.i(TAG, "Screen on woke up from sleep pause");
                    boostToTier1AndWake("亮屏恢复监听");
                }
            }
        }
    };

    private final SensorEventListener stepListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (event.values == null || event.values.length == 0) return;
            float steps = event.values[0];
            latestSteps = steps;
            if (baselineSteps < 0f) {
                baselineSteps = steps;
                return;
            }
            float delta = steps - baselineSteps;
            if (delta >= WALK_BOOST_STEPS) {
                baselineSteps = steps;
                lastWalkOrScreenMs = System.currentTimeMillis();
                if (!isRunning) return;
                if (state == STATE_SLEEP_PAUSED) {
                    Log.i(TAG, "Walking (" + (int) delta + " steps) woke service from sleep pause");
                    boostToTier1AndWake("走动恢复监听");
                } else if (state == STATE_LISTENING && currentTierIndex > 0) {
                    Log.i(TAG, "Walking (" + (int) delta + " steps) boosted tier " + currentTierIndex + " -> L1");
                    boostToTier1AndWake("走动提档→10s");
                }
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {}
    };

    private final SensorEventListener lightListener = new SensorEventListener() {
        @Override
        public void onSensorChanged(SensorEvent event) {
            if (event.values != null && event.values.length > 0) {
                lastAmbientLux = event.values[0];
            }
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {}
    };

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        powerManager = (PowerManager) getSystemService(Context.POWER_SERVICE);
        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager != null) {
            stepCounterSensor = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER);
            lightSensor = sensorManager.getDefaultSensor(Sensor.TYPE_LIGHT);
        }
        connectivityManager = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = (intent != null) ? intent.getAction() : null;
        if (ACTION_STOP.equals(action)) {
            StorageHelper.setMonitorEnabled(this, false);
            stopMonitoring();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_SYNC_NOW.equals(action)) {
            MacAutoSyncManager.syncPendingAsync(this, null);
            return isRunning ? START_STICKY : START_NOT_STICKY;
        }
        if (ACTION_ALARM_WAKE.equals(action)) {
            if (!isRunning) {
                if (StorageHelper.isMonitorEnabled(this)) {
                    Log.i(TAG, "Alarm wake recovered MonitorService after process restart");
                    startMonitoring();
                } else {
                    stopSelf();
                    return START_NOT_STICKY;
                }
            } else {
                triggerSniffCycle();
            }
            return START_STICKY;
        }
        // Explicit ACTION_START or OS START_STICKY restart (intent == null)
        if (action == null && !StorageHelper.isMonitorEnabled(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        StorageHelper.setMonitorEnabled(this, true);
        startMonitoring();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopMonitoring();
        super.onDestroy();
    }

    private void startMonitoring() {
        if (isRunning) {
            if (!workerBusy) {
                // Ensure alarm chain is alive when user/OS re-enters startMonitoring
                triggerSniffCycle();
            }
            notifyUiIfInteractive();
            return;
        }
        createNotificationChannel();
        startForeground(NOTIFICATION_ID, buildNotification("全天候低功耗监听中"));

        stopRequested = false;
        pendingBoostToL1 = false;
        isRunning = true;
        state = STATE_LISTENING;
        currentTierIndex = 0;
        quietCountInTier = 0;
        currentRecordSec = 0;
        currentAudioLevel = 0;
        monitorStartMs = System.currentTimeMillis();
        lastWalkOrScreenMs = monitorStartMs;
        cumulativeBatteryDrainPct = 0;
        lastBatteryPct = readCurrentBatteryPct();
        isChargingNow = readIsChargingNow();
        baselineSteps = -1f;
        latestSteps = -1f;
        lastStatusNote = "监听已启动 · 10s档";

        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(systemReceiver, filter);

        registerWifiAutoSyncCallback();
        MacAutoSyncManager.checkTenDayOverdueReminder(this);
        MacAutoSyncManager.syncPendingAsync(this, null);

        notifyUiIfInteractive();
        triggerSniffCycle();
    }

    private void stopMonitoring() {
        stopRequested = true;
        mainHandler.removeCallbacks(timerRunnable);
        cancelScheduledAlarm();
        unregisterStepBoostListener();
        try {
            unregisterReceiver(systemReceiver);
        } catch (Exception ignored) {
        }
        unregisterWifiCallback();
        if (workerThread != null) {
            try {
                workerThread.join(1500);
            } catch (InterruptedException ignored) {
            }
            workerThread = null;
        }
        workerBusy = false;
        releaseActiveWakeLock();
        isRunning = false;
        state = STATE_STOPPED;
        currentRecordSec = 0;
        currentAudioLevel = 0;
        stopForeground(true);
        notifyUiForce();
    }

    private void boostToTier1AndWake(String note) {
        unregisterStepBoostListener();
        currentTierIndex = 0;
        quietCountInTier = 0;
        lastStatusNote = note;
        if (workerBusy) {
            // Never cancel alarm while worker is active; let worker's single-exit finally reschedule L1
            pendingBoostToL1 = true;
            return;
        }
        mainHandler.removeCallbacks(timerRunnable);
        cancelScheduledAlarm();
        state = STATE_LISTENING;
        notifyUiIfInteractive();
        triggerSniffCycle();
    }

    private void triggerSniffCycle() {
        if (!isRunning || stopRequested || workerBusy) return;
        workerBusy = true;
        mainHandler.removeCallbacks(timerRunnable);
        acquireActiveWakeLock(60_000L);

        workerThread = new Thread(() -> {
            int nextDelaySec = TIER_INTERVAL_SEC[0];
            try {
                MacAutoSyncManager.checkTenDayOverdueReminder(this);

                if (shouldEnterSleepPause()) {
                    state = STATE_SLEEP_PAUSED;
                    lastStatusNote = "夜间睡眠已暂停";
                    registerStepBoostListener();
                    nextDelaySec = computeSecondsUntilMorningWake();
                } else {
                    state = STATE_SNIFFING;
                    notifyUiIfInteractive();
                    boolean speechDetected = runOneSniff8kHz();

                    if (!stopRequested) {
                        boolean savedRealClip = false;
                        if (speechDetected) {
                            savedRealClip = runRecordingSession16kHz();
                        }

                        if (!stopRequested) {
                            if (savedRealClip) {
                                // Saved recording -> reset to L1 (10s) and trigger Wi-Fi sync
                                unregisterStepBoostListener();
                                currentTierIndex = 0;
                                quietCountInTier = 0;
                                state = STATE_LISTENING;
                                nextDelaySec = TIER_INTERVAL_SEC[0];
                                MacAutoSyncManager.syncPendingAsync(this, null);
                            } else {
                                // Quiet sniff OR discarded short false alarm -> descend backoff ladder
                                if (isChargingNow) {
                                    unregisterStepBoostListener();
                                    currentTierIndex = 0;
                                    quietCountInTier = 0;
                                    lastStatusNote = "充电锁 · 10s档";
                                } else {
                                    quietCountInTier++;
                                    if (currentTierIndex < TIER_INTERVAL_SEC.length - 1
                                            && quietCountInTier >= TIER_QUIET_LIMIT[currentTierIndex]) {
                                        currentTierIndex++;
                                        quietCountInTier = 0;
                                        Log.i(TAG, "Backoff descended to " + TIER_LABELS[currentTierIndex]);
                                    }
                                    if (!speechDetected) {
                                        lastStatusNote = "安静 · " + getTierProgressLabel();
                                    }
                                }
                                state = STATE_LISTENING;
                                currentAudioLevel = 0;
                                if (currentTierIndex > 0) {
                                    registerStepBoostListener();
                                }
                                nextDelaySec = TIER_INTERVAL_SEC[currentTierIndex];
                            }
                        }
                    }
                }

                if (pendingBoostToL1 && !stopRequested) {
                    pendingBoostToL1 = false;
                    unregisterStepBoostListener();
                    currentTierIndex = 0;
                    quietCountInTier = 0;
                    state = STATE_LISTENING;
                    nextDelaySec = TIER_INTERVAL_SEC[0];
                }
            } catch (Throwable t) {
                Log.e(TAG, "Worker cycle error", t);
                state = STATE_LISTENING;
                int safeIdx = Math.max(0, Math.min(currentTierIndex, TIER_INTERVAL_SEC.length - 1));
                nextDelaySec = TIER_INTERVAL_SEC[safeIdx];
            } finally {
                // Single guaranteed exit: ALWAYS clear workerBusy and schedule next cycle
                workerBusy = false;
                if (isRunning && !stopRequested) {
                    scheduleNextCycle(nextDelaySec);
                }
                notifyUiIfInteractive();
                releaseActiveWakeLock();
            }
        }, "WatchMemoWorker");
        workerThread.start();
    }

    private boolean runOneSniff8kHz() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
        int minBuf = AudioRecord.getMinBufferSize(
                SNIFF_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        int bufSize = Math.max(minBuf * 2, SNIFF_FRAME_SAMPLES * 8);

        AudioRecord recorder = createAudioRecord(SNIFF_RATE, bufSize);
        if (recorder == null) {
            lastStatusNote = "麦克风打开失败";
            return false;
        }

        VoiceBandVad vad = new VoiceBandVad(SNIFF_RATE);
        short[] pcm = new short[SNIFF_FRAME_SAMPLES];
        int voiceFrames = 0;
        int totalFrames = SNIFF_WARMUP_FRAMES + SNIFF_ACTIVE_FRAMES;

        try {
            recorder.startRecording();
            for (int f = 0; f < totalFrames && !stopRequested; f++) {
                int read = recorder.read(pcm, 0, SNIFF_FRAME_SAMPLES);
                if (read <= 0) continue;
                if (f < SNIFF_WARMUP_FRAMES) {
                    vad.isHumanVoice(pcm, read);
                    continue;
                }
                boolean isVoice = vad.isHumanVoice(pcm, read);
                currentAudioLevel = vad.getLastLevel();
                if (isVoice) {
                    voiceFrames++;
                    if (voiceFrames >= SNIFF_TRIGGER_FRAMES) {
                        return true;
                    }
                }
            }
            return false;
        } catch (Exception e) {
            Log.e(TAG, "Sniff error", e);
            return false;
        } finally {
            try {
                recorder.stop();
            } catch (Exception ignored) {
            }
            try {
                recorder.release();
            } catch (Exception ignored) {
            }
        }
    }

    /** Returns true if a real clip (>= 2.5s speech) was saved; false if discarded as short noise. */
    private boolean runRecordingSession16kHz() {
        acquireActiveWakeLock(MAX_SEGMENT_MS + 60_000L);
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);

        int minBuf = AudioRecord.getMinBufferSize(
                REC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        int bufSize = Math.max(minBuf * 2, REC_FRAME_BYTES * 8);

        AudioRecord recorder = createAudioRecord(REC_RATE, bufSize);
        if (recorder == null) {
            lastStatusNote = "录音启动失败";
            return false;
        }

        long startMs = System.currentTimeMillis();
        File tempFile = StorageHelper.createTempFile(this, startMs);
        Mp4AudioWriter writer = null;
        VoiceBandVad vad = new VoiceBandVad(REC_RATE);

        short[] pcmShorts = new short[REC_FRAME_SAMPLES];
        byte[] pcmBytes = new byte[REC_FRAME_BYTES];
        ByteBuffer leBuf = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN);

        long speechAccumMs = 220L;
        long silenceAccumMs = 0L;
        long lastUiMs = 0L;

        try {
            writer = new Mp4AudioWriter(tempFile);
            recorder.startRecording();

            state = STATE_RECORDING;
            currentRecordSec = 1;
            lastStatusNote = "正在录音...";
            notifyUiIfInteractive();

            while (!stopRequested) {
                int read = recorder.read(pcmShorts, 0, REC_FRAME_SAMPLES);
                if (read <= 0) continue;

                leBuf.clear();
                for (int i = 0; i < read; i++) {
                    leBuf.putShort(pcmShorts[i]);
                }
                writer.writePcm(pcmBytes, read * 2);

                boolean voice = vad.isHumanVoice(pcmShorts, read);
                currentAudioLevel = vad.getLastLevel();
                long frameMs = (read * 1000L) / REC_RATE;

                if (voice) {
                    speechAccumMs += frameMs;
                    silenceAccumMs = 0L;
                } else {
                    silenceAccumMs += frameMs;
                }

                long elapsedMs = System.currentTimeMillis() - startMs;
                currentRecordSec = (int) Math.max(1, elapsedMs / 1000L);

                if (elapsedMs >= MIN_RECORD_MS && silenceAccumMs >= SILENCE_STOP_MS) {
                    break;
                }
                if (elapsedMs >= MAX_SEGMENT_MS) {
                    break;
                }

                long now = System.currentTimeMillis();
                if (now - lastUiMs >= 450L) {
                    lastUiMs = now;
                    notifyUiIfInteractive();
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "Recording error", e);
        } finally {
            try {
                recorder.stop();
            } catch (Exception ignored) {
            }
            try {
                recorder.release();
            } catch (Exception ignored) {
            }
            if (writer != null) {
                try {
                    writer.close();
                } catch (Exception ignored) {
                }
            }
            currentRecordSec = 0;
        }

        int totalSec = (int) Math.max(1, (System.currentTimeMillis() - startMs) / 1000L);
        if (speechAccumMs >= MIN_SPEECH_KEEP_MS && tempFile.exists() && tempFile.length() > 100) {
            File saved = StorageHelper.finalizeFile(tempFile, startMs, totalSec);
            lastStatusNote = "已存 " + totalSec + "s · 待同步";
            Log.i(TAG, "Saved MP4: " + (saved != null ? saved.getName() : "null") + " speechMs=" + speechAccumMs);
            return true;
        } else {
            if (tempFile.exists()) tempFile.delete();
            lastStatusNote = "杂音已忽略(" + getCurrentTierLabel() + ")";
            Log.i(TAG, "Discarded short clip (keeping tier): totalSec=" + totalSec + " speechMs=" + speechAccumMs);
            return false;
        }
    }

    private AudioRecord createAudioRecord(int sampleRate, int bufSize) {
        try {
            AudioRecord r = new AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize
            );
            if (r.getState() == AudioRecord.STATE_INITIALIZED) return r;
            r.release();
            r = new AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize
            );
            if (r.getState() == AudioRecord.STATE_INITIALIZED) return r;
            r.release();
        } catch (SecurityException se) {
            Log.e(TAG, "Missing RECORD_AUDIO permission", se);
        } catch (Exception e) {
            Log.e(TAG, "AudioRecord init error", e);
        }
        return null;
    }

    private boolean shouldEnterSleepPause() {
        if (!StorageHelper.isSleepPauseEnabled(this)) return false;
        Calendar cal = Calendar.getInstance();
        int mins = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE);
        boolean inNightWindow = (mins >= 23 * 60 + 30) || (mins < 7 * 60 + 30);
        if (!inNightWindow) return false;

        long stillDuration = System.currentTimeMillis() - lastWalkOrScreenMs;
        if (stillDuration < STILL_FOR_SLEEP_MS) return false;

        float lux = sampleAmbientLuxOnce();
        return lux <= DARK_LUX_THRESHOLD;
    }

    private float sampleAmbientLuxOnce() {
        if (sensorManager == null || lightSensor == null) return 0f;
        lastAmbientLux = 0f;
        try {
            sensorManager.registerListener(lightListener, lightSensor, SensorManager.SENSOR_DELAY_NORMAL);
            Thread.sleep(250);
            sensorManager.unregisterListener(lightListener);
        } catch (Exception ignored) {
        }
        return lastAmbientLux;
    }

    private int computeSecondsUntilMorningWake() {
        Calendar now = Calendar.getInstance();
        Calendar wake = (Calendar) now.clone();
        wake.set(Calendar.HOUR_OF_DAY, 7);
        wake.set(Calendar.MINUTE, 30);
        wake.set(Calendar.SECOND, 0);
        if (!wake.after(now)) {
            wake.add(Calendar.DAY_OF_MONTH, 1);
        }
        long diffSec = (wake.getTimeInMillis() - now.getTimeInMillis()) / 1000L;
        return (int) Math.max(60, Math.min(diffSec, 8 * 3600));
    }

    private void registerStepBoostListener() {
        if (stepListenerRegistered || sensorManager == null || stepCounterSensor == null) return;
        try {
            baselineSteps = latestSteps;
            boolean ok = sensorManager.registerListener(
                    stepListener, stepCounterSensor, SensorManager.SENSOR_DELAY_NORMAL, 10_000_000);
            stepListenerRegistered = ok;
        } catch (SecurityException se) {
            Log.w(TAG, "No ACTIVITY_RECOGNITION permission for step boost");
        } catch (Exception e) {
            Log.w(TAG, "Step counter register failed", e);
        }
    }

    private void unregisterStepBoostListener() {
        if (!stepListenerRegistered || sensorManager == null) return;
        try {
            sensorManager.unregisterListener(stepListener);
        } catch (Exception ignored) {
        }
        stepListenerRegistered = false;
    }

    private void scheduleNextCycle(int delaySeconds) {
        if (!isRunning || stopRequested) return;
        // 1. Primary exact in-process timer (works reliably even when ColorOS BmPowerManager blocks wakeup alarms)
        mainHandler.removeCallbacks(timerRunnable);
        mainHandler.postDelayed(timerRunnable, delaySeconds * 1000L);

        // 2. Non-wakeup AlarmManager backup (not blocked by BmPowerManager's wakeup-alarm filter; fires on any CPU wake)
        AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
        if (am != null) {
            PendingIntent op = buildAlarmPendingIntent();
            long triggerAt = SystemClock.elapsedRealtime() + delaySeconds * 1000L;
            try {
                boolean screenOn = (powerManager != null && powerManager.isInteractive());
                int type = screenOn ? AlarmManager.ELAPSED_REALTIME_WAKEUP : AlarmManager.ELAPSED_REALTIME;
                am.setExactAndAllowWhileIdle(type, triggerAt, op);
            } catch (Exception e) {
                Log.w(TAG, "AlarmManager schedule failed", e);
            }
        }
        Log.i(TAG, "Scheduled next cycle in " + delaySeconds + "s (" + getTierProgressLabel() + ")");
    }

    private void cancelScheduledAlarm() {
        AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
        if (am != null) {
            am.cancel(buildAlarmPendingIntent());
        }
    }

    private PendingIntent buildAlarmPendingIntent() {
        Intent i = new Intent(this, AlarmReceiver.class);
        i.setAction(AlarmReceiver.ACTION_SNIFF_ALARM);
        return PendingIntent.getBroadcast(this, 101, i, PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void acquireActiveWakeLock(long timeoutMs) {
        if (powerManager == null) return;
        if (activeWakeLock == null) {
            activeWakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WatchMemo::ActiveWork");
            activeWakeLock.setReferenceCounted(false);
        }
        if (!activeWakeLock.isHeld()) {
            activeWakeLock.acquire(timeoutMs);
        }
    }

    private void releaseActiveWakeLock() {
        if (activeWakeLock != null && activeWakeLock.isHeld()) {
            try {
                activeWakeLock.release();
            } catch (Exception ignored) {
            }
        }
    }

    private void handleBatteryUpdate(Intent intent) {
        int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        int plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        boolean charging = plugged != 0;
        boolean wasCharging = isChargingNow;
        isChargingNow = charging;

        if (level >= 0 && scale > 0) {
            int pct = Math.round((level * 100f) / scale);
            if (lastBatteryPct >= 0 && !charging && pct < lastBatteryPct) {
                cumulativeBatteryDrainPct += (lastBatteryPct - pct);
            }
            lastBatteryPct = pct;
        }

        if (charging && !wasCharging && isRunning && state == STATE_LISTENING && currentTierIndex > 0) {
            boostToTier1AndWake("充电锁 · 10s档");
        } else if (charging != wasCharging) {
            notifyUiIfInteractive();
        }
    }

    private int readCurrentBatteryPct() {
        try {
            BatteryManager bm = (BatteryManager) getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                return bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            }
        } catch (Exception ignored) {
        }
        return -1;
    }

    private boolean readIsChargingNow() {
        try {
            Intent sticky = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (sticky != null) {
                return sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    public static String formatBatterySummary() {
        if (!isRunning || monitorStartMs <= 0) {
            return "耗电统计: 待开启";
        }
        long elapsedMin = Math.max(1, (System.currentTimeMillis() - monitorStartMs) / 60000L);
        double hours = elapsedMin / 60.0;
        if (elapsedMin < 60) {
            return String.format(Locale.US, "运行%dm · 耗电%d%%", elapsedMin, cumulativeBatteryDrainPct);
        }
        double ratePerHour = cumulativeBatteryDrainPct / Math.max(0.1, hours);
        return String.format(Locale.US, "运行%.1fh · 耗电%d%% (%.1f%%/h)", hours, cumulativeBatteryDrainPct, ratePerHour);
    }

    public static String getCurrentTierLabel() {
        int idx = Math.max(0, Math.min(currentTierIndex, TIER_LABELS.length - 1));
        return TIER_LABELS[idx];
    }

    public static String getTierProgressLabel() {
        if (isChargingNow) {
            return "充电锁·10s档";
        }
        int idx = Math.max(0, Math.min(currentTierIndex, TIER_LABELS.length - 1));
        if (idx >= TIER_LABELS.length - 1) {
            return TIER_LABELS[idx] + "(谷底)";
        }
        return TIER_LABELS[idx] + " (" + quietCountInTier + "/" + TIER_QUIET_LIMIT[idx] + ")";
    }

    private void registerWifiAutoSyncCallback() {
        if (connectivityManager == null) return;
        try {
            NetworkRequest req = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .build();
            wifiCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    Log.i(TAG, "Wi-Fi available -> checking pending Mac sync");
                    MacAutoSyncManager.syncPendingAsync(MonitorService.this, null);
                }
            };
            connectivityManager.registerNetworkCallback(req, wifiCallback);
        } catch (Exception e) {
            Log.w(TAG, "Failed to register Wi-Fi callback", e);
        }
    }

    private void unregisterWifiCallback() {
        if (connectivityManager != null && wifiCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(wifiCallback);
            } catch (Exception ignored) {
            }
            wifiCallback = null;
        }
    }

    private void notifyUiIfInteractive() {
        if (powerManager != null && !powerManager.isInteractive()) {
            return;
        }
        notifyUiForce();
    }

    private void notifyUiForce() {
        Intent intent = new Intent(ACTION_STATE_CHANGED);
        intent.setPackage(getPackageName());
        sendBroadcast(intent);
    }

    private void createNotificationChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "声记后台监听",
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setSound(null, null);
            channel.enableVibration(false);
            nm.createNotificationChannel(channel);
        }
    }

    private Notification buildNotification(String text) {
        Intent openIntent = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("声记")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }
}
