package app.kemofure.translator;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.input.InputManager;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.util.LruCache;
import android.view.Display;
import android.view.WindowManager;

import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.nl.translate.Translator;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public final class CaptureService extends Service {
    static final String PREFERENCES = "translator";
    static final String STYLE = "style";
    static final String REGION = "region";
    static final String SCENE_TRANSLATION = "sceneTranslation";
    static final String CONSENT_CODE = "consentCode";
    static final String CONSENT_DATA = "consentData";
    static final String STATE_CHANGED = "app.kemofure.translator.STATE_CHANGED";
    private static final String STOP = "app.kemofure.translator.STOP";
    private static final String CHANNEL = "live_translation";
    private static final int NOTIFICATION = 1;
    private static final int FRAME_INTERVAL = 520;
    private static final int MAX_FRAME_EDGE = 1664;
    private static final long CONTEXT_TIMEOUT = 20_000;

    private static boolean running;
    private static String problem;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean busy = new AtomicBoolean();
    private final LruCache<String, String> translations = new LruCache<>(384);
    private final StableReadings stabilizer = new StableReadings();
    private final Set<String> pending = new HashSet<>();
    private final ArrayDeque<String> previousDialogue = new ArrayDeque<>(2);
    private final ExecutorService sceneExecutor = Executors.newSingleThreadExecutor();
    private List<GameText.Reading> activeReadings = List.of();
    private List<String> contextForDialogue = List.of();
    private String dialogueKey;
    private GameText.Scene dialogueScene;
    private long lastDialogueAt;
    private long companionRetryAfter;
    private long onDeviceRetryAfter;
    private boolean contextualPending;
    private boolean basicReady;
    private int activeFrameWidth;
    private int activeFrameHeight;
    private HandlerThread imageThread;
    private Handler imageHandler;
    private WindowManager windows;
    private SharedPreferences prefs;
    private TranslationOverlay overlay;
    private MediaProjection projection;
    private VirtualDisplay display;
    private volatile ImageReader reader;
    private TextRecognizer recognizer;
    private Translator translator;
    private GameText gameText;
    private OnDeviceTranslator onDeviceTranslator;
    private volatile boolean visible = true;
    private volatile boolean dead;
    private volatile int generation;
    private int nativeWidth;
    private int nativeHeight;
    private long lastFrameAt;
    private int frameFailures;
    private boolean reportedCaptions;
    private final Runnable sampleLater = () -> {
        ImageReader source = reader;
        if (source != null) {
            onFrame(source);
        }
    };

    private final MediaProjection.Callback projectionCallback = new MediaProjection.Callback() {
        @Override public void onStop() {
            stopSelf();
        }

        @Override public void onCapturedContentResize(int width, int height) {
            if (!dead && display != null && width > 0 && height > 0
                    && (nativeWidth != width || nativeHeight != height)) {
                try {
                    setCaptureSize(width, height);
                } catch (RuntimeException error) {
                    fail("无法调整屏幕分享尺寸，请重新开始翻译。", error);
                }
            }
        }

        @Override public void onCapturedContentVisibilityChanged(boolean isVisible) {
            visible = isVisible;
            if (!isVisible) {
                clearOverlay();
            } else if (imageHandler != null) {
                imageHandler.post(sampleLater);
            }
        }
    };

    private final SharedPreferences.OnSharedPreferenceChangeListener settingsListener = (store, key) -> {
        if (overlay == null) {
            return;
        }
        if (STYLE.equals(key)) {
            overlay.setCover(store.getInt(STYLE, 0) == 1);
        }
        if (REGION.equals(key) || SCENE_TRANSLATION.equals(key)) {
            clearOverlay();
        }
    };

    static boolean isRunning() {
        return running;
    }

    static String lastProblem() {
        return problem;
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null || STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (running) {
            return START_NOT_STICKY;
        }
        Intent consent = intent.getParcelableExtra(CONSENT_DATA, Intent.class);
        if (consent == null || !Settings.canDrawOverlays(this)) {
            fail("请先开启悬浮窗权限，再重新授权屏幕分享。", null);
            return START_NOT_STICKY;
        }
        problem = null;
        try {
            startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            projection = getSystemService(MediaProjectionManager.class).getMediaProjection(
                    intent.getIntExtra(CONSENT_CODE, Activity.RESULT_CANCELED), consent);
            if (projection == null) {
                fail("屏幕分享授权已失效，请重新开始翻译。", null);
                return START_NOT_STICKY;
            }
            projection.registerCallback(projectionCallback, main);
            Display physicalDisplay = getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            if (physicalDisplay == null) {
                throw new IllegalStateException("The phone display is unavailable");
            }
            Context windowContext = createWindowContext(physicalDisplay,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
            windows = windowContext.getSystemService(WindowManager.class);
            prefs = getSharedPreferences(PREFERENCES, MODE_PRIVATE);
            openOverlay(windowContext);
            prefs.registerOnSharedPreferenceChangeListener(settingsListener);
            imageThread = new HandlerThread("translation-frames");
            imageThread.start();
            imageHandler = new Handler(imageThread.getLooper());
            recognizer = TextRecognition.getClient(new JapaneseTextRecognizerOptions.Builder().build());
            translator = TranslationModels.createTranslator();
            gameText = new GameText(this);
            if (OfflineModel.isInstalled(this)) {
                onDeviceTranslator = new OnDeviceTranslator(this);
            }
            TranslationModels.isReady().addOnCompleteListener(result -> {
                if (!dead) {
                    basicReady = result.isSuccessful() && result.getResult();
                    translateReadings();
                }
            });
            Rect screen = windows.getMaximumWindowMetrics().getBounds();
            setCaptureSize(screen.width(), screen.height());
            running = true;
            sendState();
        } catch (RuntimeException error) {
            fail("无法开启屏幕翻译，请检查悬浮窗权限并重新授权。", error);
        }
        return START_NOT_STICKY;
    }

    private Notification notification() {
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(
                CHANNEL, "实时画面翻译", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, CaptureService.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_status)
                .setContentTitle("兽娘翻译运行中")
                .setContentText("正在识别并翻译分享的画面")
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "停止翻译", stop).build())
                .setOngoing(true)
                .build();
    }

    private void openOverlay(Context windowContext) {
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        params.setFitInsetsTypes(0);
        params.alpha = Math.min(0.79f, getSystemService(InputManager.class).getMaximumObscuringOpacityForTouch());
        params.setTitle("兽娘翻译字幕");
        TranslationOverlay view = new TranslationOverlay(windowContext);
        view.setCover(prefs.getInt(STYLE, 0) == 1);
        windows.addView(view, params);
        overlay = view;
    }

    private void setCaptureSize(int width, int height) {
        clearOverlay();
        nativeWidth = width;
        nativeHeight = height;
        float scale = Math.min(1f, (float) MAX_FRAME_EDGE / Math.max(width, height));
        int frameWidth = Math.max(1, Math.round(width * scale));
        int frameHeight = Math.max(1, Math.round(height * scale));
        int density = getResources().getDisplayMetrics().densityDpi;
        ImageReader next = ImageReader.newInstance(frameWidth, frameHeight, PixelFormat.RGBA_8888, 3);
        try {
            if (display == null) {
                display = projection.createVirtualDisplay("Game translation", frameWidth, frameHeight,
                        density, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        next.getSurface(), null, null);
                if (display == null) {
                    throw new IllegalStateException("Media projection returned no virtual display");
                }
            } else {
                display.resize(frameWidth, frameHeight, density);
                display.setSurface(next.getSurface());
            }
        } catch (RuntimeException error) {
            next.close();
            throw error;
        }
        ImageReader previous = reader;
        reader = next;
        next.setOnImageAvailableListener(this::onFrame, imageHandler);
        if (previous != null) {
            previous.setOnImageAvailableListener(null, null);
            imageHandler.post(previous::close);
        }
    }

    private void onFrame(ImageReader source) {
        if (dead || source != reader) {
            return;
        }
        imageHandler.removeCallbacks(sampleLater);
        if (!visible) {
            try (Image ignored = source.acquireLatestImage()) {
                return;
            }
        }
        long now = SystemClock.elapsedRealtime();
        long cooldown = FRAME_INTERVAL - (now - lastFrameAt);
        if (cooldown > 0 || !busy.compareAndSet(false, true)) {
            imageHandler.postDelayed(sampleLater, Math.max(80, cooldown));
            return;
        }
        int epoch = generation;
        int cropTop = prefs.getInt(REGION, 0) == 1 ? source.getHeight() / 2 : 0;
        Bitmap bitmap;
        try (Image image = source.acquireLatestImage()) {
            if (image == null) {
                busy.set(false);
                return;
            }
            lastFrameAt = now;
            bitmap = copyImage(image, cropTop);
        } catch (RuntimeException error) {
            main.post(() -> {
                if (isCurrent(source, epoch)) {
                    handleFrameFailure(error);
                } else {
                    busy.set(false);
                }
            });
            return;
        }
        main.post(() -> recognize(source, bitmap, cropTop, epoch));
    }

    private static Bitmap copyImage(Image image, int cropTop) {
        int width = image.getWidth();
        int height = image.getHeight();
        Image.Plane plane = image.getPlanes()[0];
        int packedRow = width * plane.getPixelStride();
        int stride = plane.getRowStride();
        ByteBuffer pixels = plane.getBuffer();
        if (stride != packedRow || cropTop > 0) {
            ByteBuffer packed = ByteBuffer.allocateDirect(packedRow * (height - cropTop));
            for (int row = cropTop; row < height; row++) {
                pixels.limit(pixels.capacity());
                pixels.position(row * stride);
                pixels.limit(row * stride + packedRow);
                packed.put(pixels);
            }
            packed.flip();
            pixels = packed;
        }
        Bitmap bitmap = Bitmap.createBitmap(width, height - cropTop, Bitmap.Config.ARGB_8888);
        bitmap.copyPixelsFromBuffer(pixels);
        return bitmap;
    }

    private void recognize(ImageReader source, Bitmap bitmap, int cropTop, int epoch) {
        if (!isCurrent(source, epoch)) {
            bitmap.recycle();
            busy.set(false);
            return;
        }
        int width = source.getWidth();
        int height = source.getHeight();
        recognizer.process(InputImage.fromBitmap(bitmap, 0)).addOnCompleteListener(result -> {
            bitmap.recycle();
            if (!isCurrent(source, epoch)) {
                busy.set(false);
            } else if (result.isSuccessful()) {
                busy.set(false);
                updateReadings(width, height, cropTop, result.getResult());
            } else {
                handleFrameFailure(result.getException());
            }
        });
    }

    private void updateReadings(int width, int height, int cropTop, Text found) {
        activeFrameWidth = width;
        activeFrameHeight = height;
        frameFailures = 0;
        activeReadings = stabilizer.update(gameText.read(found, width, height, cropTop));
        for (GameText.Reading reading : activeReadings) {
            if (reading.dialogue()) {
                updateDialogueContext(reading);
                break;
            }
        }
        showLines();
        translateReadings();
    }

    private void updateDialogueContext(GameText.Reading reading) {
        long now = SystemClock.elapsedRealtime();
        if (now - lastDialogueAt > CONTEXT_TIMEOUT || dialogueScene != reading.scene()) {
            previousDialogue.clear();
            contextForDialogue = List.of();
        }
        dialogueScene = reading.scene();
        lastDialogueAt = now;
        if (reading.key().equals(dialogueKey)) {
            return;
        }
        dialogueKey = reading.key();
        contextForDialogue = List.copyOf(previousDialogue);
        if (previousDialogue.size() == 2) {
            previousDialogue.removeFirst();
        }
        previousDialogue.addLast((reading.speaker().isEmpty() ? "" : reading.speaker() + "：")
                + reading.source());
    }

    private boolean preferCompanion(GameText.Reading reading) {
        return reading.dialogue() && prefs.getBoolean(SCENE_TRANSLATION, false);
    }

    private boolean canUseOnDevice(GameText.Reading reading) {
        return onDeviceTranslator != null
                && (reading.dialogue() || !basicReady || reading.source().length() >= 10);
    }

    private String cacheKey(GameText.Reading reading) {
        String engine = preferCompanion(reading) ? "usb:" : canUseOnDevice(reading) ? "local:" : "basic:";
        return engine + reading.key();
    }

    private void translateReadings() {
        long now = SystemClock.elapsedRealtime();
        for (GameText.Reading reading : activeReadings) {
            String key = cacheKey(reading);
            if (gameText.fixed(reading.source()) != null || translations.get(key) != null
                    || pending.contains(key)) {
                continue;
            }
            boolean usb = preferCompanion(reading) && now >= companionRetryAfter;
            boolean device = canUseOnDevice(reading) && now >= onDeviceRetryAfter;
            if (usb || device) {
                if (!contextualPending) {
                    translateWithModel(reading, key, usb);
                }
            } else if (basicReady) {
                translateWithBasicModel(reading, key);
            }
        }
    }

    private void translateWithModel(GameText.Reading reading, String key, boolean usb) {
        contextualPending = true;
        pending.add(key);
        List<String> context = reading.dialogue() ? contextForDialogue : List.of();
        Tasks.call(sceneExecutor, () -> usb
                        ? SceneTranslator.translate(gameText, reading, context, SceneTranslator.PORT, null, 5000)
                        : onDeviceTranslator.translate(gameText, reading, context))
                .addOnCompleteListener(result -> {
                    contextualPending = false;
                    pending.remove(key);
                    if (dead) {
                        return;
                    }
                    if (result.isSuccessful()) {
                        acceptTranslation(reading, key, result.getResult());
                        Log.i("KemofureTranslate", usb
                                ? "Translated stable text with the USB model"
                                : "Translated stable text with the on-device Hy-MT3 model");
                    } else if (usb) {
                        companionRetryAfter = SystemClock.elapsedRealtime() + 5000;
                    } else {
                        onDeviceRetryAfter = SystemClock.elapsedRealtime() + 15000;
                        Log.w("KemofureTranslate", "On-device Hy-MT3 is unavailable", result.getException());
                    }
                    translateReadings();
                });
    }

    private void translateWithBasicModel(GameText.Reading reading, String key) {
        if (!pending.add(key)) {
            return;
        }
        Task<String> task = translator.translate(GameText.offlineSource(reading.source()));
        task.addOnCompleteListener(result -> {
            pending.remove(key);
            if (!dead && result.isSuccessful()) {
                acceptTranslation(reading, key, result.getResult());
            }
        });
    }

    private void acceptTranslation(GameText.Reading reading, String key, String text) {
        String improved = GameText.repair(reading.source(), text);
        translations.put(key, improved);
        showLines();
    }

    private void showLines() {
        List<TranslationOverlay.Line> translated = new ArrayList<>();
        List<Rect> originalBounds = new ArrayList<>();
        for (GameText.Reading reading : activeReadings) {
            originalBounds.add(reading.bounds());
            String text = gameText.fixed(reading.source());
            if (text == null) {
                text = translations.get(cacheKey(reading));
            }
            if (text != null && GameText.containsChinese(text) && !text.equals(reading.source())) {
                translated.add(new TranslationOverlay.Line(reading.bounds(), text, reading.lines()));
            }
        }
        overlay.show(activeFrameWidth, activeFrameHeight, nativeWidth, nativeHeight, translated, originalBounds);
        if (!translated.isEmpty() && !reportedCaptions) {
            reportedCaptions = true;
            Log.i("KemofureTranslate", "Received the first translated text blocks");
        }
    }

    private boolean isCurrent(ImageReader source, int epoch) {
        return !dead && visible && source == reader && epoch == generation;
    }

    private void clearOverlay() {
        generation++;
        stabilizer.clear();
        activeReadings = List.of();
        if (overlay != null) {
            overlay.show(0, 0, 0, 0, List.of(), List.of());
        }
    }

    private void handleFrameFailure(Exception error) {
        busy.set(false);
        if (++frameFailures >= 3) {
            fail("画面识别或翻译失败，请回到翻译器检查离线模型后重试。", error);
        }
    }

    private void fail(String message, Exception error) {
        problem = message;
        if (error != null) {
            Log.w("KemofureTranslate", message, error);
        }
        stopSelf();
    }

    private void sendState() {
        sendBroadcast(new Intent(STATE_CHANGED).setPackage(getPackageName()));
    }

    @Override public void onDestroy() {
        dead = true;
        running = false;
        if (onDeviceTranslator != null) {
            onDeviceTranslator.close();
        }
        sceneExecutor.shutdownNow();
        if (prefs != null) {
            prefs.unregisterOnSharedPreferenceChangeListener(settingsListener);
        }
        if (overlay != null) {
            windows.removeViewImmediate(overlay);
            overlay = null;
        }
        if (display != null) {
            display.release();
        }
        if (projection != null) {
            projection.unregisterCallback(projectionCallback);
            projection.stop();
        }
        ImageReader previous = reader;
        reader = null;
        if (previous != null) {
            previous.setOnImageAvailableListener(null, null);
            imageHandler.post(previous::close);
        }
        if (imageThread != null) {
            imageThread.quitSafely();
        }
        if (recognizer != null) {
            recognizer.close();
        }
        if (translator != null) {
            translator.close();
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        sendState();
        super.onDestroy();
    }
}
