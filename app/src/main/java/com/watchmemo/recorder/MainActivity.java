package com.watchmemo.recorder;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    private static final int REQ_RECORD_AUDIO = 100;

    private TextView statusText;
    private ProgressBar levelBar;
    private TextView powerBtn;
    private TextView sleepBtn;
    private TextView vaultBtn;
    private TextView batteryText;

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refreshUi();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        handleConfigIntent(getIntent());
        refreshUi();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleConfigIntent(intent);
        refreshUi();
    }

    private void handleConfigIntent(Intent intent) {
        if (intent == null) return;
        String host = intent.getStringExtra("mac_host");
        if (host != null && !host.trim().isEmpty()) {
            int port = intent.getIntExtra("mac_port", 8765);
            StorageHelper.saveMacEndpoint(this, host.trim(), port);
            Toast.makeText(this, "已保存Mac地址 " + host.trim(), Toast.LENGTH_SHORT).show();
        }
        if (intent.getBooleanExtra("auto_start", false)
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            startMonitorService();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        registerReceiver(stateReceiver, new IntentFilter(MonitorService.ACTION_STATE_CHANGED));
        refreshUi();
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(stateReceiver);
        } catch (Exception ignored) {
        }
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(Color.BLACK);
        root.setPadding(dp(22), dp(20), dp(22), dp(16));

        statusText = new TextView(this);
        statusText.setTextColor(Color.parseColor("#E5E7EB"));
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusText.setTypeface(Typeface.DEFAULT_BOLD);
        statusText.setGravity(Gravity.CENTER);
        root.addView(statusText, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        levelBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        levelBar.setMax(100);
        levelBar.setProgress(0);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(dp(92), dp(4));
        barLp.topMargin = dp(4);
        barLp.bottomMargin = dp(7);
        root.addView(levelBar, barLp);

        powerBtn = new TextView(this);
        powerBtn.setGravity(Gravity.CENTER);
        powerBtn.setTextColor(Color.WHITE);
        powerBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        powerBtn.setTypeface(Typeface.DEFAULT_BOLD);
        powerBtn.setOnClickListener(v -> onTogglePower());
        LinearLayout.LayoutParams powerLp = new LinearLayout.LayoutParams(dp(84), dp(84));
        powerLp.bottomMargin = dp(9);
        root.addView(powerBtn, powerLp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);

        sleepBtn = makePillButton();
        sleepBtn.setOnClickListener(v -> onToggleSleepPause());
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(dp(78), dp(32));
        leftLp.rightMargin = dp(6);
        row.addView(sleepBtn, leftLp);

        vaultBtn = makePillButton();
        vaultBtn.setOnClickListener(v -> startActivity(new Intent(this, VaultActivity.class)));
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(dp(82), dp(32));
        row.addView(vaultBtn, rightLp);

        root.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        batteryText = new TextView(this);
        batteryText.setTextColor(Color.parseColor("#9CA3AF"));
        batteryText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        batteryText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        bLp.topMargin = dp(6);
        root.addView(batteryText, bLp);

        setContentView(root);
    }

    private TextView makePillButton() {
        TextView tv = new TextView(this);
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#1F2937"));
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(1), Color.parseColor("#374151"));
        tv.setBackground(bg);
        return tv;
    }

    private void onTogglePower() {
        if (MonitorService.isRunning) {
            Intent stopIntent = new Intent(this, MonitorService.class);
            stopIntent.setAction(MonitorService.ACTION_STOP);
            startService(stopIntent);
        } else {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{
                        Manifest.permission.RECORD_AUDIO,
                        Manifest.permission.ACTIVITY_RECOGNITION
                }, REQ_RECORD_AUDIO);
                return;
            }
            startMonitorService();
        }
    }

    private void startMonitorService() {
        Intent startIntent = new Intent(this, MonitorService.class);
        startIntent.setAction(MonitorService.ACTION_START);
        startForegroundService(startIntent);
    }

    private void onToggleSleepPause() {
        boolean next = !StorageHelper.isSleepPauseEnabled(this);
        StorageHelper.setSleepPauseEnabled(this, next);
        Toast.makeText(this, next ? "夜间睡眠自动暂停: 开" : "夜间睡眠自动暂停: 关", Toast.LENGTH_SHORT).show();
        refreshUi();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_RECORD_AUDIO) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startMonitorService();
            } else {
                Toast.makeText(this, "需要麦克风权限才能监听", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void refreshUi() {
        int st = MonitorService.state;
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);

        if (!MonitorService.isRunning || st == MonitorService.STATE_STOPPED) {
            statusText.setText("声记 · 已关闭");
            statusText.setTextColor(Color.parseColor("#9CA3AF"));
            powerBtn.setText("开启");
            circle.setColor(Color.parseColor("#1F2937"));
            circle.setStroke(dp(2), Color.parseColor("#4B5563"));
            levelBar.setVisibility(View.INVISIBLE);
        } else if (st == MonitorService.STATE_RECORDING) {
            int sec = MonitorService.currentRecordSec;
            statusText.setText(String.format("录音中 %02d:%02d", sec / 60, sec % 60));
            statusText.setTextColor(Color.parseColor("#F87171"));
            powerBtn.setText("停止");
            circle.setColor(Color.parseColor("#DC2626"));
            circle.setStroke(dp(3), Color.parseColor("#FCA5A5"));
            levelBar.setVisibility(View.VISIBLE);
            levelBar.setProgress(MonitorService.currentAudioLevel);
        } else if (st == MonitorService.STATE_SLEEP_PAUSED) {
            statusText.setText("睡眠暂停中");
            statusText.setTextColor(Color.parseColor("#818CF8"));
            powerBtn.setText("停止");
            circle.setColor(Color.parseColor("#312E81"));
            circle.setStroke(dp(3), Color.parseColor("#818CF8"));
            levelBar.setVisibility(View.INVISIBLE);
        } else if (st == MonitorService.STATE_SNIFFING) {
            statusText.setText("嗅探 · " + MonitorService.getTierProgressLabel());
            statusText.setTextColor(Color.parseColor("#2DD4BF"));
            powerBtn.setText("停止");
            circle.setColor(Color.parseColor("#0F766E"));
            circle.setStroke(dp(3), Color.parseColor("#5EEAD4"));
            levelBar.setVisibility(View.VISIBLE);
            levelBar.setProgress(MonitorService.currentAudioLevel);
        } else {
            statusText.setText("监听 · " + MonitorService.getTierProgressLabel());
            statusText.setTextColor(Color.parseColor("#34D399"));
            powerBtn.setText("停止");
            circle.setColor(Color.parseColor("#065F46"));
            circle.setStroke(dp(3), Color.parseColor("#34D399"));
            levelBar.setVisibility(View.INVISIBLE);
        }
        powerBtn.setBackground(circle);

        boolean sleepOn = StorageHelper.isSleepPauseEnabled(this);
        sleepBtn.setText(sleepOn ? "睡眠停:开" : "睡眠停:关");

        int total = StorageHelper.getRecordingCount(this);
        int unsynced = StorageHelper.getUnsyncedCount(this);
        vaultBtn.setText(unsynced > 0 ? ("仓库(" + total + "·" + unsynced + "未)") : ("仓库(" + total + ")"));

        batteryText.setText(MonitorService.formatBatterySummary());
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }
}
