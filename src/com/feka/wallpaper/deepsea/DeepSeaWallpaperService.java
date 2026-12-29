package com.feka.wallpaper.deepsea;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Bundle;
import android.service.wallpaper.WallpaperService;
import android.view.Choreographer;
import android.view.SurfaceHolder;
import android.view.WindowManager;

public class DeepSeaWallpaperService extends WallpaperService {

    @Override
    public Engine onCreateEngine() {
        return new DeepSeaEngine();
    }

    private final class DeepSeaEngine extends Engine
            implements Choreographer.FrameCallback, SensorEventListener {

        private static final int ORB_COUNT = 4;
        private static final int BUBBLE_COUNT = 22;

        private final Choreographer choreographer = Choreographer.getInstance();
        private final SensorManager sensorManager =
                (SensorManager) getSystemService(SENSOR_SERVICE);
        private final Sensor gravitySensor = sensorManager != null
                ? (sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY) != null
                    ? sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY)
                    : sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER))
                : null;

        private final Paint bgPaint = new Paint();
        private final Paint orbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint specPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bubblePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        private int width = 1080;
        private int height = 2400;
        private boolean visible = false;
        private boolean sensorActive = false;
        private long lastFrameNs = 0;
        private float time = 0f;

        // Smoothed tilt parallax [-1..1]
        private float targetTiltX = 0f, targetTiltY = 0f;
        private float tiltX = 0f, tiltY = 0f;
        private float pageOffset = 0.5f;

        // Touch ripple state
        private float rippleX = 0f, rippleY = 0f;
        private float rippleProgress = 1f; // 1 = inactive

        // Orb parameters: baseX, baseY, radiusRatio, speedX, speedY, phase, parallax, coreColor, glowColor
        private final float[][] orbs = {
                {0.26f, 0.28f, 0.28f, 0.22f, 0.17f, 0.0f, 1.0f},
                {0.78f, 0.44f, 0.24f, 0.18f, 0.24f, 1.7f, 1.4f},
                {0.34f, 0.72f, 0.30f, 0.15f, 0.20f, 3.1f, 0.8f},
                {0.74f, 0.18f, 0.18f, 0.27f, 0.19f, 4.5f, 1.7f},
        };
        private final int[] orbCoreColors = {
                0x8000B4D8, // bioluminescent teal
                0x800077B6, // pelagic cerulean
                0x781D4ED8, // abyssal sapphire
                0x7A38BDF8, // shallow cyan glass
        };
        private final int[] orbGlowColors = {
                0x4400B4D8,
                0x3E0284C7,
                0x382563EB,
                0x407DD3FC,
        };
        private final int[] orbRimColors = {
                0x6690E0EF,
                0x557DD3FC,
                0x4460A5FA,
                0x70BAE6FD,
        };

        // Bubbles: x, y, r, speed, phase
        private final float[][] bubbles = new float[BUBBLE_COUNT][5];

        DeepSeaEngine() {
            rimPaint.setStyle(Paint.Style.STROKE);
            ripplePaint.setStyle(Paint.Style.STROKE);
            setTouchEventsEnabled(true);

            for (int i = 0; i < BUBBLE_COUNT; i++) {
                float seed = (i * 0.6180339f) % 1f;
                bubbles[i][0] = ((i * 73) % 100) / 100f;
                bubbles[i][1] = ((i * 41) % 100) / 100f;
                bubbles[i][2] = 0.0022f + seed * 0.0052f;
                bubbles[i][3] = 0.014f + seed * 0.028f;
                bubbles[i][4] = i * 1.13f;
            }
        }

        private void rebuildBackground() {
            Shader bg = new LinearGradient(
                    0f, 0f, width * 0.25f, height,
                    new int[]{0xFF01050C, 0xFF041428, 0xFF030F20, 0xFF010610},
                    new float[]{0f, 0.36f, 0.72f, 1f},
                    Shader.TileMode.CLAMP);
            bgPaint.setShader(bg);
        }

        @Override
        public void onSurfaceCreated(SurfaceHolder holder) {
            super.onSurfaceCreated(holder);
            if (Build.VERSION.SDK_INT >= 30) {
                holder.getSurface().setFrameRate(
                        120f, android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
            }
        }

        @Override
        public void onSurfaceChanged(SurfaceHolder holder, int format, int w, int h) {
            super.onSurfaceChanged(holder, format, w, h);
            width = Math.max(1, w);
            height = Math.max(1, h);
            rebuildBackground();
            drawFrame();
        }

        @Override
        public void onOffsetsChanged(float xOffset, float yOffset, float xStep, float yStep,
                                     int xPixelOffset, int yPixelOffset) {
            pageOffset = xOffset;
        }

        @Override
        public Bundle onCommand(String action, int x, int y, int z, Bundle extras,
                                boolean resultRequested) {
            if (android.app.WallpaperManager.COMMAND_TAP.equals(action)
                    || android.app.WallpaperManager.COMMAND_SECONDARY_TAP.equals(action)) {
                rippleX = x;
                rippleY = y;
                rippleProgress = 0f;
            }
            return super.onCommand(action, x, y, z, extras, resultRequested);
        }

        @Override
        public void onVisibilityChanged(boolean vis) {
            super.onVisibilityChanged(vis);
            visible = vis;
            if (vis) {
                lastFrameNs = 0;
                if (gravitySensor != null && sensorManager != null && !sensorActive) {
                    sensorManager.registerListener(
                            this, gravitySensor, SensorManager.SENSOR_DELAY_GAME);
                    sensorActive = true;
                }
                choreographer.removeFrameCallback(this);
                choreographer.postFrameCallback(this);
            } else {
                choreographer.removeFrameCallback(this);
                if (sensorActive && sensorManager != null) {
                    sensorManager.unregisterListener(this);
                    sensorActive = false;
                }
            }
        }

        @Override
        public void onSurfaceDestroyed(SurfaceHolder holder) {
            visible = false;
            choreographer.removeFrameCallback(this);
            if (sensorActive && sensorManager != null) {
                sensorManager.unregisterListener(this);
                sensorActive = false;
            }
            super.onSurfaceDestroyed(holder);
        }

        @Override
        public void onSensorChanged(SensorEvent event) {
            // Normalize gravity/accel X/Y into gentle [-1..1] tilt
            targetTiltX = Math.max(-1f, Math.min(1f, -event.values[0] / 6.5f));
            targetTiltY = Math.max(-1f, Math.min(1f, (event.values[1] - 4.5f) / 6.5f));
        }

        @Override
        public void onAccuracyChanged(Sensor sensor, int accuracy) {}

        @Override
        public void doFrame(long frameTimeNanos) {
            if (!visible) return;
            if (lastFrameNs == 0) {
                lastFrameNs = frameTimeNanos;
            }
            float dt = Math.min(0.05f, (frameTimeNanos - lastFrameNs) * 1e-9f);
            lastFrameNs = frameTimeNanos;
            time += dt;

            // Smooth low-pass parallax filter (frame-rate independent)
            float alpha = 1f - (float) Math.exp(-dt * 4.5f);
            tiltX += (targetTiltX - tiltX) * alpha;
            tiltY += (targetTiltY - tiltY) * alpha;

            if (rippleProgress < 1f) {
                rippleProgress = Math.min(1f, rippleProgress + dt * 1.15f);
            }

            // Advance bubbles
            for (int i = 0; i < BUBBLE_COUNT; i++) {
                bubbles[i][1] -= bubbles[i][3] * dt;
                if (bubbles[i][1] < -0.05f) {
                    bubbles[i][1] = 1.05f;
                    bubbles[i][0] = ((bubbles[i][0] + 0.37f) % 1f);
                }
            }

            drawFrame();
            choreographer.postFrameCallback(this);
        }

        private void drawFrame() {
            SurfaceHolder holder = getSurfaceHolder();
            Canvas c = null;
            try {
                c = Build.VERSION.SDK_INT >= 26
                        ? holder.lockHardwareCanvas()
                        : holder.lockCanvas();
                if (c == null) return;

                // 1. Abyssal midnight backdrop
                c.drawRect(0, 0, width, height, bgPaint);

                float minDim = Math.min(width, height);
                float maxTiltPx = minDim * 0.048f;
                float pagePx = (pageOffset - 0.5f) * width * 0.08f;

                // 2. Floating liquid glass orbs
                for (int i = 0; i < ORB_COUNT; i++) {
                    float[] o = orbs[i];
                    float breathe = 1f + 0.065f * (float) Math.sin(time * 0.7f + o[5]);
                    float r = o[2] * minDim * breathe;

                    float cx = (o[0] + 0.065f * (float) Math.sin(time * o[3] + o[5])) * width
                            + tiltX * maxTiltPx * o[6] - pagePx * o[6];
                    float cy = (o[1] + 0.048f * (float) Math.cos(time * o[4] + o[5] * 1.3f)) * height
                            + tiltY * maxTiltPx * o[6];

                    // Subtle nudge away from active tap ripple
                    if (rippleProgress < 1f) {
                        float dx = cx - rippleX;
                        float dy = cy - rippleY;
                        float d2 = dx * dx + dy * dy;
                        float maxR = minDim * 0.85f;
                        if (d2 > 1f && d2 < maxR * maxR) {
                            float d = (float) Math.sqrt(d2);
                            float push = (1f - rippleProgress) * (1f - d / maxR) * minDim * 0.055f;
                            cx += (dx / d) * push;
                            cy += (dy / d) * push;
                        }
                    }

                    // Outer bioluminescent halo
                    float haloR = r * 1.95f;
                    orbPaint.setShader(new RadialGradient(
                            cx, cy, haloR,
                            new int[]{orbGlowColors[i], 0x00000000},
                            new float[]{0.0f, 1.0f},
                            Shader.TileMode.CLAMP));
                    c.drawCircle(cx, cy, haloR, orbPaint);

                    // Liquid glass sphere body (off-center highlight origin)
                    orbPaint.setShader(new RadialGradient(
                            cx - r * 0.32f, cy - r * 0.34f, r * 1.35f,
                            new int[]{0x48E0F7FF, orbCoreColors[i], 0x45031326},
                            new float[]{0.0f, 0.52f, 1.0f},
                            Shader.TileMode.CLAMP));
                    c.drawCircle(cx, cy, r, orbPaint);

                    // Crisp Fresnel glass rim
                    rimPaint.setStrokeWidth(Math.max(1.5f, minDim * 0.0022f));
                    rimPaint.setColor(orbRimColors[i]);
                    c.drawCircle(cx, cy, r, rimPaint);

                    // Specular soft highlight crescent inside upper-left
                    specPaint.setShader(new RadialGradient(
                            cx - r * 0.33f, cy - r * 0.36f, r * 0.42f,
                            new int[]{0x66FFFFFF, 0x00FFFFFF},
                            new float[]{0.0f, 1.0f},
                            Shader.TileMode.CLAMP));
                    c.drawCircle(cx - r * 0.30f, cy - r * 0.32f, r * 0.40f, specPaint);
                }

                // 3. Rising bioluminescent micro-bubbles
                for (int i = 0; i < BUBBLE_COUNT; i++) {
                    float[] b = bubbles[i];
                    float sway = 0.012f * (float) Math.sin(time * 0.9f + b[4]);
                    float bx = (b[0] + sway) * width + tiltX * maxTiltPx * 0.4f;
                    float by = b[1] * height + tiltY * maxTiltPx * 0.4f;
                    float br = b[2] * minDim;
                    float twinkle = 0.45f + 0.55f * (float) Math.sin(time * 1.8f + b[4]);
                    int alpha = (int) (twinkle * 115f);
                    bubblePaint.setColor(Color.argb(alpha, 144, 224, 239));
                    c.drawCircle(bx, by, br, bubblePaint);
                }

                // 4. Touch ripple ring
                if (rippleProgress < 1f) {
                    float rp = rippleProgress;
                    float rr = minDim * (0.04f + 0.42f * (1f - (1f - rp) * (1f - rp)));
                    int rAlpha = (int) ((1f - rp) * 145f);
                    ripplePaint.setStrokeWidth(Math.max(2f, minDim * 0.004f * (1f - rp * 0.6f)));
                    ripplePaint.setColor(Color.argb(rAlpha, 125, 211, 252));
                    c.drawCircle(rippleX, rippleY, rr, ripplePaint);
                }
            } finally {
                if (c != null) {
                    holder.unlockCanvasAndPost(c);
                }
            }
        }
    }
}
