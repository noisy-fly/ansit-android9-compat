package ltd.tgwgroup.ansit;

import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.DisplayMetrics;
import android.view.Surface;
import android.view.WindowManager;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class LegacyService extends Service {
    static final String START = "ltd.tgwgroup.ansit.legacy.START";
    static final String CAPTURE = "ltd.tgwgroup.ansit.legacy.CAPTURE";
    static final String STOP = "ltd.tgwgroup.ansit.legacy.STOP";
    static final String PREFS = "compat";
    static final String PREF_BATTERY_HOLD = "battery_hold";
    static final String PREF_LAST_RESULT = "last_result";
    private static final String CHANNEL = "capture";
    private static final int NOTIFICATION_ID = 1001;
    private static final long NOTIFICATION_CAPTURE_DELAY_MS = 1000L;
    private static final long TOUCH_CAPTURE_DELAY_MS = 0L;
    private static final long CAPTURE_TIMEOUT_MS = 8000L;

    static volatile String lastResult = "尚无结果";
    static volatile boolean running = false;
    static volatile String touchStatus = "未启动";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final LegacyCaptureGate gate = new LegacyCaptureGate();
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private Runnable captureTimeout;
    private LegacyTouchMonitor touchMonitor;
    private volatile LlmCall activeCall;

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannel();
        String saved = getSharedPreferences(PREFS, 0).getString(PREF_LAST_RESULT, null);
        if (saved != null && !saved.isEmpty()) {
            lastResult = saved;
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (STOP.equals(action)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (START.equals(action)) {
            startForeground(NOTIFICATION_ID, notification("准备屏幕捕获"));
            Intent consent = intent.getParcelableExtra("resultData");
            int code = intent.getIntExtra("resultCode", 0);
            if (consent != null && code == -1) {
                try {
                    MediaProjectionManager manager = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
                    MediaProjection next = manager.getMediaProjection(code, consent);
                    if (next == null) {
                        if (projection == null) stopSelf();
                        return START_NOT_STICKY;
                    }
                    replaceProjection(next);
                } catch (RuntimeException error) {
                    updateLastResult("屏幕捕获启动失败");
                    if (projection == null) stopSelf();
                    return START_NOT_STICKY;
                }
            } else if (projection == null) {
                stopSelf();
                return START_NOT_STICKY;
            }
            running = true;
            syncTouchMonitor();
            return START_NOT_STICKY;
        }
        if (CAPTURE.equals(action) && projection != null) {
            requestCapture(NOTIFICATION_CAPTURE_DELAY_MS);
        } else if (projection == null) {
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void replaceProjection(MediaProjection next) {
        releaseCapture();
        MediaProjection old = projection;
        projection = next;
        next.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                if (projection == next) {
                    stopSelf();
                }
            }
        }, main);
        if (old != null) {
            try {
                old.stop();
            } catch (Exception ignored) {
            }
        }
    }

    private void syncTouchMonitor() {
        boolean enabled = getSharedPreferences(PREFS, 0).getBoolean(PREF_BATTERY_HOLD, true);
        if (enabled) {
            if (touchMonitor == null) {
                touchStatus = "正在初始化长按监听…";
                notifyStatus("点击通知截图；正在初始化长按监听…");
                startTouchMonitor();
            } else {
                notifyStatus("服务运行中（" + touchStatus + "）");
            }
        } else {
            stopTouchMonitor();
            touchStatus = "已关闭（仅通知栏触发）";
            notifyStatus("点击通知截图；如通知栏仍展开请收起");
        }
    }

    private void stopTouchMonitor() {
        if (touchMonitor != null) {
            touchMonitor.stop();
            touchMonitor = null;
        }
    }

    private void requestCapture(long delayMs) {
        int id = gate.begin();
        if (id == 0) return;
        notifyStatus("正在准备截图…");
        if (delayMs <= 0L) {
            capture(id);
        } else {
            main.postDelayed(() -> capture(id), delayMs);
        }
    }

    private void startTouchMonitor() {
        LegacyTouchMonitor monitor = new LegacyTouchMonitor(this, new LegacyTouchMonitor.Listener() {
            @Override
            public void ready() {
                main.post(() -> {
                    if (projection != null && touchMonitor != null) {
                        touchStatus = "Root 长按已就绪";
                        notifyStatus("长按电池图标 3 秒并松开，或点击通知截图");
                    }
                });
            }

            @Override
            public void unavailable() {
                main.post(() -> {
                    if (projection != null && touchMonitor != null) {
                        touchStatus = "长按不可用（请检查 Root）";
                        notifyStatus("长按不可用，请检查 Root；可点击通知截图");
                    }
                });
            }

            @Override
            public void triggered() {
                main.post(() -> {
                    PowerManager power = (PowerManager) getSystemService(POWER_SERVICE);
                    KeyguardManager keyguard = (KeyguardManager) getSystemService(KEYGUARD_SERVICE);
                    WindowManager window = (WindowManager) getSystemService(WINDOW_SERVICE);
                    if (projection != null
                            && power.isInteractive()
                            && !keyguard.isKeyguardLocked()
                            && window.getDefaultDisplay().getRotation() == Surface.ROTATION_0) {
                        requestCapture(TOUCH_CAPTURE_DELAY_MS);
                    }
                });
            }
        });
        touchMonitor = monitor;
        monitor.start();
    }

    private void capture(int id) {
        if (!gate.current(id) || projection == null) return;
        try {
            releaseCapture();
            DisplayMetrics metrics = new DisplayMetrics();
            ((WindowManager) getSystemService(WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(metrics);
            int width = metrics.widthPixels;
            int height = metrics.heightPixels;
            reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
            reader.setOnImageAvailableListener(source -> {
                if (!gate.current(id)) {
                    releaseCapture();
                    return;
                }
                Image image = null;
                try {
                    image = source.acquireLatestImage();
                    if (image == null) return;
                    Image.Plane plane = image.getPlanes()[0];
                    ByteBuffer buffer = plane.getBuffer();
                    int paddedWidth = computePaddedWidth(width, plane.getRowStride(), plane.getPixelStride());
                    Bitmap padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888);
                    Bitmap bitmap = null;
                    try {
                        padded.copyPixelsFromBuffer(buffer);
                        bitmap = Bitmap.createBitmap(padded, 0, 0, width, height);
                    } finally {
                        image.close();
                        if (bitmap != padded) padded.recycle();
                    }
                    releaseCapture();
                    notifyStatus("正在请求模型…");
                    Bitmap captured = bitmap;
                    worker.execute(() -> answer(id, captured));
                } catch (Exception | OutOfMemoryError error) {
                    if (image != null) {
                        try { image.close(); } catch (Exception ignored) {}
                    }
                    fail(id, "截图失败，请重试");
                }
            }, main);
            display = projection.createVirtualDisplay(
                    "AnsItCapture",
                    width,
                    height,
                    metrics.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.getSurface(),
                    null,
                    main);
            if (display == null) throw new IllegalStateException("No virtual display");
            captureTimeout = () -> {
                if (gate.current(id) && reader != null) {
                    fail(id, "截图超时，请重试");
                }
            };
            main.postDelayed(captureTimeout, CAPTURE_TIMEOUT_MS);
        } catch (Exception | OutOfMemoryError error) {
            fail(id, "屏幕捕获失败，请重新授权后重试");
        }
    }

    static int computePaddedWidth(int width, int rowStride, int pixelStride) {
        int safePixelStride = Math.max(1, pixelStride);
        int rowPadding = Math.max(0, rowStride - safePixelStride * width);
        return width + rowPadding / safePixelStride;
    }

    private void answer(int id, Bitmap bitmap) {
        LlmCall call = new LlmCall();
        activeCall = call;
        String response;
        try {
            ApiConfig config = ApiConfig.read(new File(getFilesDir(), ApiConfig.FILE_NAME));
            SearchConfig search = readSearchConfig();
            AnswerPromptConfig prompt = readPromptConfig();
            String encoded = LlmCall.encodeJpeg(bitmap);
            response = LegacyAnswer.display(call.answer(
                    config,
                    search,
                    encoded,
                    "image/jpeg",
                    Collections.emptyList(),
                    prompt));
        } catch (CancellationException cancelled) {
            return;
        } catch (Exception error) {
            response = (error instanceof LlmCall.Failure
                    || error instanceof ApiConfig.Invalid
                    || error instanceof SearchConfig.Invalid)
                    ? error.getMessage()
                    : "解答失败，请检查接口和网络";
        } finally {
            bitmap.recycle();
            if (activeCall == call) activeCall = null;
        }
        String result = response;
        main.post(() -> {
            if (!gate.current(id)) return;
            updateLastResult(result);
            gate.finish(id);
            notifyStatus(result);
        });
    }

    private SearchConfig readSearchConfig() {
        try {
            return SearchConfig.read(new File(getFilesDir(), SearchConfig.FILE_NAME));
        } catch (Exception ignored) {
            return SearchConfig.disabled();
        }
    }

    private AnswerPromptConfig readPromptConfig() {
        try {
            return LegacyAnswer.resolvePrompt(
                    AnswerPromptConfig.read(new File(getFilesDir(), AnswerPromptConfig.FILE_NAME)));
        } catch (Exception ignored) {
            return LegacyAnswer.PROMPT;
        }
    }

    private void fail(int id, String message) {
        releaseCapture();
        if (!gate.current(id)) return;
        updateLastResult(message);
        gate.finish(id);
        notifyStatus(message);
    }

    private void updateLastResult(String value) {
        lastResult = value;
        getSharedPreferences(PREFS, 0).edit().putString(PREF_LAST_RESULT, value).apply();
    }

    private void releaseCapture() {
        if (captureTimeout != null) {
            main.removeCallbacks(captureTimeout);
            captureTimeout = null;
        }
        if (display != null) {
            display.release();
            display = null;
        }
        if (reader != null) {
            reader.setOnImageAvailableListener(null, null);
            reader.close();
            reader = null;
        }
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            NotificationChannel channel = new NotificationChannel(CHANNEL, "屏幕捕获", NotificationManager.IMPORTANCE_DEFAULT);
            channel.setSound(null, null);
            channel.enableVibration(false);
            manager.createNotificationChannel(channel);
        }
    }

    private PendingIntent serviceAction(String action, int code) {
        Intent intent = new Intent(this, LegacyService.class).setAction(action);
        return PendingIntent.getService(this, code, intent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification notification(String status) {
        PendingIntent content = serviceAction(CAPTURE, 3);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        return builder
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("AnsIt 兼容版")
                .setContentText(status)
                .setStyle(new Notification.BigTextStyle().bigText(status))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(content)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(Notification.PRIORITY_DEFAULT)
                .addAction(android.R.drawable.ic_menu_camera, "截图解答", serviceAction(CAPTURE, 1))
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", serviceAction(STOP, 2))
                .build();
    }

    private void notifyStatus(String status) {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        manager.notify(NOTIFICATION_ID, notification(status));
    }

    @Override
    public void onDestroy() {
        running = false;
        touchStatus = "未启动";
        gate.stop();
        main.removeCallbacksAndMessages(null);
        stopTouchMonitor();
        LlmCall call = activeCall;
        if (call != null) call.cancel();
        releaseCapture();
        if (projection != null) {
            MediaProjection old = projection;
            projection = null;
            old.stop();
        }
        worker.shutdownNow();
        stopForeground(true);
        super.onDestroy();
    }
}
