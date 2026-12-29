package com.poolguide.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Gravity;
import android.view.OrientationEventListener;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;

import org.opencv.android.OpenCVLoader;
import org.opencv.core.Mat;
import org.opencv.android.Utils;

import java.nio.ByteBuffer;

public class GuideService extends Service {

    public static final String ACTION_START = "com.poolguide.app.START";
    public static final String EXTRA_RESULT_CODE = "resultCode";
    public static final String EXTRA_RESULT_DATA = "resultData";

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final VisionEngine visionEngine = new VisionEngine();

    private WindowManager windowManager;
    private GuideView guideView;
    private LinearLayout controls;
    private Button toggleButton;

    private MediaProjection projection;
    private MediaProjection.Callback projectionCallback;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;

    private HandlerThread analysisThread;
    private Handler analysisHandler;
    private OrientationEventListener orientationListener;

    private boolean analysisEnabled = true;
    private boolean shuttingDown = false;
    private int resultCode;
    private Intent resultData;
    private int lastRotation = -1;
    private long lastAnalysisTime = 0;

    @Override
    public void onCreate() {
        super.onCreate();

        OpenCVLoader.initDebug();
        createOverlay();

        analysisThread = new HandlerThread("PoolGuideAnalysis");
        analysisThread.start();
        analysisHandler = new Handler(analysisThread.getLooper());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_START.equals(intent.getAction())
                && projection == null) {

            resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, -1);
            resultData = intent.getParcelableExtra(EXTRA_RESULT_DATA);

            startAsForeground();
            startProjection();
            watchRotation();
        }
        return START_NOT_STICKY;
    }

    private void startAsForeground() {
        String channelId = "poolguide_capture";
        NotificationManager manager = getSystemService(NotificationManager.class);

        NotificationChannel channel = new NotificationChannel(
                channelId,
                "PoolGuide – przechwytywanie ekranu",
                NotificationManager.IMPORTANCE_LOW
        );
        manager.createNotificationChannel(channel);

        Notification notification = new Notification.Builder(this, channelId)
                .setContentTitle("PoolGuide działa")
                .setContentText("Analizowanie obrazu gry")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .build();

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                    7,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            );
        } else {
            startForeground(7, notification);
        }
    }

    private void startProjection() {
        MediaProjectionManager manager =
                getSystemService(MediaProjectionManager.class);

        projection = manager.getMediaProjection(resultCode, resultData);

        if (projection == null) {
            setStatus("Nie można uruchomić przechwytywania ekranu");
            return;
        }

        projectionCallback = new MediaProjection.Callback() {
            @Override
            public void onStop() {
                mainHandler.post(() -> setStatus("Przechwytywanie zatrzymane"));
            }
        };

        projection.registerCallback(projectionCallback, mainHandler);
        recreateCaptureDisplay();
    }

    private void recreateCaptureDisplay() {
        if (projection == null || shuttingDown) return;

        try {
            if (virtualDisplay != null) {
                virtualDisplay.release();
                virtualDisplay = null;
            }
            if (imageReader != null) {
                imageReader.close();
                imageReader = null;
            }

            DisplayManager displayManager =
                    (DisplayManager) getSystemService(DISPLAY_SERVICE);
            Display display = displayManager.getDisplay(Display.DEFAULT_DISPLAY);

            DisplayMetrics metrics = new DisplayMetrics();
            display.getRealMetrics(metrics);
            lastRotation = display.getRotation();

            int width = metrics.widthPixels;
            int height = metrics.heightPixels;

            imageReader = ImageReader.newInstance(
                    width,
                    height,
                    PixelFormat.RGBA_8888,
                    2
            );

            imageReader.setOnImageAvailableListener(reader -> {
                Image image = null;
                try {
                    image = reader.acquireLatestImage();
                    if (image == null) return;

                    long now = System.currentTimeMillis();
                    if (now - lastAnalysisTime < 220) return;
                    lastAnalysisTime = now;

                    if (!analysisEnabled) return;

                    Bitmap bitmap = imageToBitmap(image, width, height);
                    Mat mat = new Mat();
                    Utils.bitmapToMat(bitmap, mat);

                    VisionEngine.Prediction prediction =
                            visionEngine.analyze(mat, width, height);

                    mat.release();
                    bitmap.recycle();

                    mainHandler.post(() -> {
                        if (guideView != null) {
                            guideView.setPrediction(prediction);
                        }
                    });
                } catch (Throwable error) {
                    error.printStackTrace();
                    mainHandler.post(() ->
                            setStatus("Analiza: " + error.getClass().getSimpleName())
                    );
                } finally {
                    if (image != null) image.close();
                }
            }, analysisHandler);

            virtualDisplay = projection.createVirtualDisplay(
                    "PoolGuideDisplay",
                    width,
                    height,
                    metrics.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    imageReader.getSurface(),
                    null,
                    mainHandler
            );

            setStatus("Otwórz 8 Ball Pool w poziomie i zacznij celować");
        } catch (Throwable error) {
            error.printStackTrace();
            setStatus("Błąd ekranu: " + error.getClass().getSimpleName());
        }
    }

    private Bitmap imageToBitmap(Image image, int width, int height) {
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer buffer = plane.getBuffer();
        buffer.rewind();

        int pixelStride = plane.getPixelStride();
        int rowStride = plane.getRowStride();
        int rowPadding = rowStride - pixelStride * width;

        Bitmap padded = Bitmap.createBitmap(
                width + rowPadding / pixelStride,
                height,
                Bitmap.Config.ARGB_8888
        );

        padded.copyPixelsFromBuffer(buffer);
        return Bitmap.createBitmap(padded, 0, 0, width, height);
    }

    private void createOverlay() {
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        guideView = new GuideView();

        WindowManager.LayoutParams guideParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
        );
        guideParams.gravity = Gravity.TOP | Gravity.START;

        controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.HORIZONTAL);
        controls.setBackgroundColor(0xCC111820);
        controls.setPadding(8, 8, 8, 8);

        toggleButton = new Button(this);
        toggleButton.setText("LINIE: ON");
        toggleButton.setTextSize(12);
        toggleButton.setOnClickListener(v -> {
            analysisEnabled = !analysisEnabled;
            toggleButton.setText(analysisEnabled ? "LINIE: ON" : "LINIE: OFF");

            if (!analysisEnabled) {
                VisionEngine.Prediction empty = new VisionEngine.Prediction();
                empty.status = "Linie wyłączone";
                guideView.setPrediction(empty);
            }
        });

        Button close = new Button(this);
        close.setText("X");
        close.setTextSize(12);
        close.setOnClickListener(v -> shutdown());

        controls.addView(toggleButton);
        controls.addView(close);

        WindowManager.LayoutParams controlParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
        );
        controlParams.gravity = Gravity.TOP | Gravity.START;
        controlParams.x = 20;
        controlParams.y = 170;

        windowManager.addView(guideView, guideParams);
        windowManager.addView(controls, controlParams);
    }

    private void watchRotation() {
        orientationListener = new OrientationEventListener(this) {
            @Override
            public void onOrientationChanged(int orientation) {
                if (projection == null || shuttingDown) return;

                DisplayManager dm =
                        (DisplayManager) getSystemService(DISPLAY_SERVICE);
                Display display = dm.getDisplay(Display.DEFAULT_DISPLAY);
                int rotation = display.getRotation();

                if (lastRotation != -1 && rotation != lastRotation) {
                    lastRotation = rotation;
                    mainHandler.removeCallbacks(recreateRunnable);
                    mainHandler.postDelayed(recreateRunnable, 500);
                }
            }
        };

        if (orientationListener.canDetectOrientation()) {
            orientationListener.enable();
        }
    }

    private final Runnable recreateRunnable = this::recreateCaptureDisplay;

    private void setStatus(String text) {
        if (guideView == null) return;

        VisionEngine.Prediction current = guideView.prediction;
        if (current == null || current.segments.isEmpty()) {
            VisionEngine.Prediction status = new VisionEngine.Prediction();
            status.status = text;
            guideView.setPrediction(status);
        }
    }

    private void shutdown() {
        if (shuttingDown) return;
        shuttingDown = true;

        try {
            if (orientationListener != null) orientationListener.disable();
            if (virtualDisplay != null) virtualDisplay.release();
            if (imageReader != null) imageReader.close();

            if (projection != null) {
                if (projectionCallback != null) {
                    projection.unregisterCallback(projectionCallback);
                }
                projection.stop();
            }

            if (windowManager != null) {
                if (controls != null) windowManager.removeView(controls);
                if (guideView != null) windowManager.removeView(guideView);
            }
        } catch (Exception ignored) {
        }

        if (analysisThread != null) analysisThread.quitSafely();

        stopForeground(true);
        stopSelf();
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private class GuideView extends View {

        private VisionEngine.Prediction prediction;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint background = new Paint(Paint.ANTI_ALIAS_FLAG);

        GuideView() {
            super(GuideService.this);
            setBackgroundColor(Color.TRANSPARENT);
        }

        void setPrediction(VisionEngine.Prediction value) {
            prediction = value;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);

            VisionEngine.Prediction p = prediction;
            if (p == null) return;

            float scale = Math.max(0.6f, getWidth() / 2340f);

            for (VisionEngine.Segment segment : p.segments) {
                paint.setPathEffect(segment.dashed
                        ? new DashPathEffect(
                        new float[]{18 * scale, 12 * scale}, 0)
                        : null);

                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeCap(Paint.Cap.ROUND);

                paint.setColor(0xDD000000);
                paint.setStrokeWidth(8 * scale);
                canvas.drawLine(
                        (float) segment.x1, (float) segment.y1,
                        (float) segment.x2, (float) segment.y2,
                        paint
                );

                paint.setColor(segment.color);
                paint.setStrokeWidth(3.5f * scale);
                canvas.drawLine(
                        (float) segment.x1, (float) segment.y1,
                        (float) segment.x2, (float) segment.y2,
                        paint
                );
            }

            paint.setPathEffect(null);
            paint.setStyle(Paint.Style.FILL);

            for (VisionEngine.Marker marker : p.markers) {
                paint.setColor(marker.pocket ? 0xFF35E86B : 0xFFFF5252);
                canvas.drawCircle(
                        (float) marker.x,
                        (float) marker.y,
                        (marker.pocket ? 17 : 11) * scale,
                        paint
                );

                if (marker.pocket) {
                    paint.setColor(Color.WHITE);
                    paint.setTextSize(25 * scale);
                    paint.setFakeBoldText(true);
                    canvas.drawText(
                            "ŁUZA",
                            (float) marker.x + 22 * scale,
                            (float) marker.y - 15 * scale,
                            paint
                    );
                    paint.setFakeBoldText(false);
                }
            }

            if (p.status != null && !p.status.isEmpty()) {
                paint.setTextSize(28 * scale);
                paint.setColor(Color.WHITE);

                float x = 30 * scale;
                float y = 42 * scale;
                float width = paint.measureText(p.status);

                background.setColor(0xAA10151D);
                canvas.drawRect(
                        x - 12 * scale,
                        y - 34 * scale,
                        x + width + 12 * scale,
                        y + 12 * scale,
                        background
                );
                canvas.drawText(p.status, x, y, paint);
            }
        }
    }
}
