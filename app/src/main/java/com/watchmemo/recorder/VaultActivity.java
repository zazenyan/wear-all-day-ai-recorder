package com.watchmemo.recorder;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.List;

/**
 * Vault screen:
 *  - Tap any recording to play/stop audio directly on watch
 *  - Clearly displays per-file sync badge (● 已同步Mac / ○ 待同步), never auto-deletes (double backup)
 *  - Long-press to manually delete
 *  - One-tap Wi-Fi sync button to push pending recordings to Mac immediately
 */
public class VaultActivity extends Activity {

    private LinearLayout listContainer;
    private TextView titleText;
    private TextView syncBtn;
    private TextView syncStatusText;

    private MediaPlayer mediaPlayer;
    private String playingPath = null;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            refreshList();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        refreshList();
    }

    @Override
    protected void onResume() {
        super.onResume();
        registerReceiver(stateReceiver, new IntentFilter(MonitorService.ACTION_STATE_CHANGED));
        refreshList();
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(stateReceiver);
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onDestroy() {
        stopPlayback();
        super.onDestroy();
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.BLACK);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(36));

        titleText = new TextView(this);
        titleText.setTextColor(Color.WHITE);
        titleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        titleText.setTypeface(Typeface.DEFAULT_BOLD);
        titleText.setGravity(Gravity.CENTER);
        root.addView(titleText);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        actLp.topMargin = dp(8);
        actLp.bottomMargin = dp(6);

        TextView backBtn = makeSmallButton("返回", "#374151");
        backBtn.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(dp(56), dp(30));
        bLp.rightMargin = dp(6);
        actions.addView(backBtn, bLp);

        syncBtn = makeSmallButton("同步Mac", "#0284C7");
        syncBtn.setOnClickListener(v -> onSyncNow());
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(dp(84), dp(30));
        actions.addView(syncBtn, sLp);

        root.addView(actions, actLp);

        syncStatusText = new TextView(this);
        syncStatusText.setTextColor(Color.parseColor("#9CA3AF"));
        syncStatusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        syncStatusText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        stLp.bottomMargin = dp(8);
        root.addView(syncStatusText, stLp);

        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(listContainer, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        scroll.addView(root);
        setContentView(scroll);
    }

    private TextView makeSmallButton(String text, String colorHex) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(colorHex));
        bg.setCornerRadius(dp(15));
        tv.setBackground(bg);
        return tv;
    }

    private void onSyncNow() {
        syncBtn.setText("同步中...");
        syncStatusText.setText("仅Wi-Fi寻找Mac接收端...");
        syncStatusText.setTextColor(Color.parseColor("#38BDF8"));

        MacAutoSyncManager.syncPendingAsync(this, (success, message, uploadedCount) ->
                mainHandler.post(() -> {
                    syncBtn.setText("同步Mac");
                    syncStatusText.setText(message);
                    syncStatusText.setTextColor(Color.parseColor(success ? "#34D399" : "#FBBF24"));
                    refreshList();
                }));
    }

    private void refreshList() {
        listContainer.removeAllViews();
        List<File> files = StorageHelper.listRecordings(this);
        int unsynced = StorageHelper.getUnsyncedCount(this);
        titleText.setText("录音仓库 (" + files.size() + ")");

        if (MacAutoSyncManager.isSyncing()) {
            syncStatusText.setText("正在通过Wi-Fi同步到Mac...");
            syncStatusText.setTextColor(Color.parseColor("#38BDF8"));
        } else if (unsynced == 0 && !files.isEmpty()) {
            syncStatusText.setText("✓ 全部已同步Mac (双重备份)");
            syncStatusText.setTextColor(Color.parseColor("#34D399"));
        } else if (!MacAutoSyncManager.lastSyncMessage.isEmpty()) {
            syncStatusText.setText(MacAutoSyncManager.lastSyncMessage);
            syncStatusText.setTextColor(Color.parseColor("#9CA3AF"));
        } else {
            syncStatusText.setText("连同Wi-Fi自动传Mac · 双重备份不删");
            syncStatusText.setTextColor(Color.parseColor("#9CA3AF"));
        }

        if (files.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("暂无录音\n开启监听后检测到人声自动录MP4");
            empty.setTextColor(Color.parseColor("#9CA3AF"));
            empty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(0, dp(20), 0, dp(20));
            listContainer.addView(empty);
            return;
        }

        for (File file : files) {
            boolean synced = StorageHelper.isSynced(this, file.getName());
            boolean isPlaying = file.getAbsolutePath().equals(playingPath);

            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(10), dp(8), dp(10), dp(8));

            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor(isPlaying ? "#1E3A8A" : "#18181B"));
            bg.setCornerRadius(dp(10));
            bg.setStroke(dp(1), Color.parseColor(isPlaying ? "#60A5FA" : (synced ? "#14532D" : "#27272A")));
            card.setBackground(bg);

            TextView nameTv = new TextView(this);
            nameTv.setText((isPlaying ? "▶ " : "") + StorageHelper.formatDisplayName(file.getName()));
            nameTv.setTextColor(Color.WHITE);
            nameTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            nameTv.setTypeface(Typeface.DEFAULT_BOLD);
            card.addView(nameTv);

            TextView metaTv = new TextView(this);
            String syncBadge = synced ? "● 已同步Mac" : "○ 待同步";
            metaTv.setText(syncBadge + "  ·  " + StorageHelper.formatSize(file.length()) + "  ·  点听/长按删");
            metaTv.setTextColor(Color.parseColor(synced ? "#34D399" : "#FBBF24"));
            metaTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
            card.addView(metaTv);

            card.setOnClickListener(v -> togglePlay(file));
            card.setOnLongClickListener(v -> {
                confirmDelete(file);
                return true;
            });

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            );
            lp.bottomMargin = dp(6);
            listContainer.addView(card, lp);
        }
    }

    private void togglePlay(File file) {
        if (file.getAbsolutePath().equals(playingPath)) {
            stopPlayback();
            refreshList();
            return;
        }
        stopPlayback();
        try {
            mediaPlayer = new MediaPlayer();
            mediaPlayer.setDataSource(file.getAbsolutePath());
            mediaPlayer.setOnCompletionListener(mp -> {
                stopPlayback();
                refreshList();
            });
            mediaPlayer.prepare();
            mediaPlayer.start();
            playingPath = file.getAbsolutePath();
            refreshList();
        } catch (Exception e) {
            Toast.makeText(this, "播放失败: " + e.getMessage(), Toast.LENGTH_SHORT).show();
            stopPlayback();
        }
    }

    private void stopPlayback() {
        if (mediaPlayer != null) {
            try {
                mediaPlayer.stop();
            } catch (Exception ignored) {
            }
            try {
                mediaPlayer.release();
            } catch (Exception ignored) {
            }
            mediaPlayer = null;
        }
        playingPath = null;
    }

    private void confirmDelete(File file) {
        new AlertDialog.Builder(this)
                .setTitle("手动删除本地录音?")
                .setMessage(StorageHelper.formatDisplayName(file.getName()))
                .setPositiveButton("删除", (d, w) -> {
                    if (file.getAbsolutePath().equals(playingPath)) {
                        stopPlayback();
                    }
                    file.delete();
                    StorageHelper.clearSyncMark(this, file.getName());
                    refreshList();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private int dp(int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics()));
    }
}
