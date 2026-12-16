package app.kemofure.translator;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import com.google.android.gms.tasks.Task;

public final class MainActivity extends Activity {
    private static final int ALLOW_CAPTURE = 1;
    private static final int ALLOW_NOTIFICATIONS = 2;
    private static final int PICK_OFFLINE_MODEL = 3;
    private static final int BACKGROUND = Color.rgb(17, 29, 24);
    private static final int SURFACE = Color.rgb(28, 45, 36);
    private static final int TEXT = Color.rgb(242, 248, 236);
    private static final int QUIET = Color.rgb(185, 207, 190);
    private static final int ACCENT = Color.rgb(185, 237, 136);

    private TextView modelStatus;
    private TextView offlineStatus;
    private TextView sessionStatus;
    private Button overlayButton;
    private Button modelButton;
    private Button importButton;
    private Button startButton;
    private SharedPreferences prefs;
    private boolean modelReady;
    private boolean waitingForCapture;
    private int modelCheck;
    private Task<Void> watchedDownload;
    private Task<Void> watchedImport;
    private boolean importFailed;

    private final BroadcastReceiver serviceState = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            renderControls();
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences(CaptureService.PREFERENCES, MODE_PRIVATE);
        getWindow().setDecorFitsSystemWindows(false);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BACKGROUND);
        scroll.setFillViewport(true);
        LinearLayout container = column();
        container.setGravity(Gravity.CENTER_HORIZONTAL);
        container.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets frame = insets.getInsets(WindowInsets.Type.systemBars()
                    | WindowInsets.Type.displayCutout());
            view.setPadding(frame.left + dp(22), frame.top + dp(30),
                    frame.right + dp(22), frame.bottom + dp(28));
            return insets;
        });
        scroll.addView(container);

        LinearLayout content = column();
        container.addView(content, new LinearLayout.LayoutParams(
                Math.min(dp(490), getResources().getDisplayMetrics().widthPixels - dp(44)), -2));
        add(content, label("兽娘翻译", 32, TEXT, true), 0);
        add(content, label("けものフレンズ３　·　日语 → 简体中文", 15, QUIET, false), 8);

        LinearLayout display = card(content, 26);
        add(display, label("译文显示", 17, TEXT, true), 0);
        radioChoices(display, CaptureService.STYLE, 0, "原文下方小字", "覆盖原文");
        add(display, label("识别范围", 17, TEXT, true), 10);
        radioChoices(display, CaptureService.REGION, 0, "整个游戏画面", "仅画面下半部");
        Switch contextTranslation = new Switch(this);
        contextTranslation.setText("剧情翻译增强（USB）");
        contextTranslation.setTextColor(TEXT);
        contextTranslation.setTextSize(15);
        contextTranslation.setMinHeight(dp(45));
        contextTranslation.setChecked(prefs.getBoolean(CaptureService.SCENE_TRANSLATION, false));
        contextTranslation.setOnCheckedChangeListener((view, enabled) ->
                prefs.edit().putBoolean(CaptureService.SCENE_TRANSLATION, enabled).apply());
        add(display, contextTranslation, 9);
        add(display, label("开启时优先使用电脑。关闭或断开 USB 后使用手机模型。", 13, QUIET, false), 2);

        LinearLayout setup = card(content, 14);
        offlineStatus = label("", 14, TEXT, false);
        add(setup, offlineStatus, 0);
        importButton = button("导入高质量离线模型", false, view -> pickOfflineModel());
        add(setup, importButton, 8);
        modelStatus = label("正在检查基础离线模型…", 14, QUIET, false);
        add(setup, modelStatus, 8);
        overlayButton = button("开启悬浮窗权限", false, view -> startActivity(new Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))));
        add(setup, overlayButton, 8);
        modelButton = button("下载基础离线模型", false, view -> watchDownload(TranslationModels.download()));
        add(setup, modelButton, 7);

        startButton = button("开始翻译", true, view -> {
            if (CaptureService.isRunning()) {
                stopService(new Intent(this, CaptureService.class));
            } else {
                beginCapture();
            }
        });
        add(content, startButton, 18);
        sessionStatus = label("", 14, QUIET, false);
        add(content, sessionStatus, 10);
        setContentView(scroll);
        renderControls();
    }

    @Override protected void onStart() {
        super.onStart();
        registerReceiver(serviceState, new IntentFilter(CaptureService.STATE_CHANGED),
                Context.RECEIVER_NOT_EXPORTED);
    }

    @Override protected void onResume() {
        super.onResume();
        renderControls();
        Task<Void> importing = OfflineModel.pendingImport();
        if (importing != null) {
            watchImport(importing);
        }
        Task<Void> pending = TranslationModels.pendingDownload();
        if (pending != null) {
            watchDownload(pending);
        } else {
            refreshModel();
        }
    }

    @Override protected void onStop() {
        unregisterReceiver(serviceState);
        super.onStop();
    }

    private void refreshModel() {
        int check = ++modelCheck;
        TranslationModels.isReady().addOnCompleteListener(this, result -> {
            if (check != modelCheck) {
                return;
            }
            modelReady = result.isSuccessful() && result.getResult();
            modelStatus.setText(modelReady ? "基础离线模型已就绪" : result.isSuccessful()
                    ? "基础离线模型首次使用需联网下载" : "基础模型状态读取失败，可以重新下载。");
            renderControls();
        });
    }

    private void watchDownload(Task<Void> task) {
        ++modelCheck;
        if (watchedDownload == task) {
            return;
        }
        watchedDownload = task;
        modelStatus.setText("正在下载基础离线模型，请保持网络连接…");
        renderControls();
        task.addOnCompleteListener(result -> {
            if (isDestroyed()) {
                return;
            }
            watchedDownload = null;
            modelReady = result.isSuccessful();
            modelStatus.setText(modelReady ? "基础离线模型已就绪"
                    : "模型下载失败。请确认网络可连接 Google 模型下载服务后重试。");
            renderControls();
        });
    }

    private void pickOfflineModel() {
        Intent documents = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        startActivityForResult(documents, PICK_OFFLINE_MODEL);
    }

    private void watchImport(Task<Void> task) {
        if (watchedImport == task) {
            return;
        }
        watchedImport = task;
        importFailed = false;
        renderControls();
        task.addOnCompleteListener(result -> {
            if (!isDestroyed()) {
                watchedImport = null;
                importFailed = !result.isSuccessful();
                renderControls();
            }
        });
    }

    private void renderControls() {
        boolean overlayAllowed = Settings.canDrawOverlays(this);
        boolean running = CaptureService.isRunning();
        boolean offlineSupported = OfflineModel.isSupported(this);
        boolean offlineInstalled = OfflineModel.isInstalled(this);
        offlineStatus.setVisibility(offlineSupported ? View.VISIBLE : View.GONE);
        offlineStatus.setText(watchedImport != null ? "正在复制并校验 1.35 GB 离线模型…"
                : offlineInstalled ? "高质量离线模型已就绪 · Hy-MT3"
                : importFailed ? "导入失败，请选择完整的 Hy-MT3-1.8B-Q4_K_M.gguf 文件。"
                : "高质量离线模型需要导入 1.35 GB 的 GGUF 文件");
        importButton.setVisibility(offlineSupported && !offlineInstalled ? View.VISIBLE : View.GONE);
        importButton.setEnabled(watchedImport == null && !running);
        overlayButton.setVisibility(overlayAllowed ? View.GONE : View.VISIBLE);
        modelStatus.setVisibility(offlineInstalled ? View.GONE : View.VISIBLE);
        modelButton.setVisibility(modelReady || offlineInstalled ? View.GONE : View.VISIBLE);
        modelButton.setEnabled(watchedDownload == null);
        startButton.setText(running ? "停止翻译" : "开始翻译");
        startButton.setEnabled(running || (overlayAllowed && (modelReady || offlineInstalled) && !waitingForCapture));
        String error = CaptureService.lastProblem();
        sessionStatus.setText(running ? "翻译已启动。可在通知栏或此处停止。"
                : error != null ? error : "在系统分享窗口中选择「单个应用」，然后选择けものフレンズ３。");
    }

    private void beginCapture() {
        if (!Settings.canDrawOverlays(this) || (!modelReady && !OfflineModel.isInstalled(this))) {
            renderControls();
            return;
        }
        waitingForCapture = true;
        renderControls();
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !prefs.getBoolean("askedNotifications", false)) {
            prefs.edit().putBoolean("askedNotifications", true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, ALLOW_NOTIFICATIONS);
        } else {
            showCaptureChooser();
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        super.onRequestPermissionsResult(request, names, results);
        if (request == ALLOW_NOTIFICATIONS) {
            showCaptureChooser();
        }
    }

    private void showCaptureChooser() {
        MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
        try {
            startActivityForResult(manager.createScreenCaptureIntent(), ALLOW_CAPTURE);
        } catch (RuntimeException failure) {
            waitingForCapture = false;
            renderControls();
            sessionStatus.setText("系统无法打开屏幕分享，请稍后重试。");
        }
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_OFFLINE_MODEL) {
            if (result == RESULT_OK && data != null && data.getData() != null) {
                watchImport(OfflineModel.importModel(this, data.getData()));
            }
            return;
        }
        if (request != ALLOW_CAPTURE) {
            return;
        }
        waitingForCapture = false;
        renderControls();
        if (result == RESULT_OK && data != null) {
            Intent service = new Intent(this, CaptureService.class)
                    .putExtra(CaptureService.CONSENT_CODE, result)
                    .putExtra(CaptureService.CONSENT_DATA, data);
            try {
                startForegroundService(service);
            } catch (RuntimeException failure) {
                sessionStatus.setText("系统未能启动翻译。请回到这里重新授权屏幕分享。");
            }
        }
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout card(LinearLayout parent, int margin) {
        LinearLayout card = column();
        card.setPadding(dp(17), dp(16), dp(17), dp(16));
        card.setBackground(round(SURFACE, 18));
        add(parent, card, margin);
        return card;
    }

    private void radioChoices(LinearLayout parent, String key, int defaultValue, String first, String second) {
        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.VERTICAL);
        String[] choices = {first, second};
        for (int index = 0; index < choices.length; index++) {
            RadioButton choice = new RadioButton(this);
            choice.setId(View.generateViewId());
            choice.setText(choices[index]);
            choice.setTextColor(TEXT);
            choice.setTextSize(15);
            choice.setMinHeight(dp(42));
            choice.setButtonTintList(new ColorStateList(
                    new int[][]{{android.R.attr.state_checked}, {}}, new int[]{ACCENT, QUIET}));
            group.addView(choice);
        }
        group.check(group.getChildAt(prefs.getInt(key, defaultValue) == 1 ? 1 : 0).getId());
        group.setOnCheckedChangeListener((view, id) ->
                prefs.edit().putInt(key, id == group.getChildAt(1).getId() ? 1 : 0).apply());
        add(parent, group, 3);
    }

    private Button button(String text, boolean main, View.OnClickListener click) {
        Button button = new Button(this);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(main ? BACKGROUND : TEXT);
        button.setTextSize(main ? 17 : 14);
        if (main) {
            button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        button.setMinHeight(dp(main ? 54 : 46));
        button.setBackgroundTintList(new ColorStateList(
                new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{main ? 0xFF647568 : SURFACE, main ? ACCENT : 0xFF3A5945}));
        button.setOnClickListener(click);
        return button;
    }

    private TextView label(String text, int sp, int color, boolean bold) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextColor(color);
        label.setTextSize(sp);
        if (bold) {
            label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        return label;
    }

    private GradientDrawable round(int color, int dpRadius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(dpRadius));
        return shape;
    }

    private void add(LinearLayout parent, View child, int margin) {
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
        layout.topMargin = dp(margin);
        parent.addView(child, layout);
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
