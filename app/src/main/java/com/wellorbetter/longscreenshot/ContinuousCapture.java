package com.wellorbetter.longscreenshot;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.MediaStore;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.SurfaceControl;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Scrolls the visible target at display cadence and commits only registered screenshot rows. */
final class ContinuousCapture {
    private static final int FRAME_MS = 125;
    private static final int FRAME_SETTLE_MS = 230;
    private static final int GESTURE_MS = 1650;
    private static final int INPUT_STEP_MS = 16;
    private static final int TARGET_CHECK_MS = 120;
    private static final int SAMPLE_BLOCK_ROWS = 24;
    private static final int MATCH_BLOCK_SIZE = 24;
    private static final int MATCH_SEARCH_RADIUS = 16;
    private static final int SAFE_INSETS = WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout();
    private static final int INPUT_WAIT_FOR_RESULT = 1;
    private static final int INPUT_ASYNC = 0;
    private static final long DISK_RESERVE_BYTES = 64L * 1024 * 1024;
    // Markup rejects images at or above this pixel count.
    private static final int MARKUP_PIXEL_LIMIT = 26_214_400;
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    private final Object host;
    private final Access api;
    private final UserHandle owner;
    private final Runnable onClosed;
    private final Context context;
    private final WindowManager windowManager;
    private final ActivityManager activities;
    private final View shelf;
    private final int shelfVisibility;
    private final Object source;
    private final Display display;
    private final int displayId;
    private final int rotation;
    private final int taskId;
    private final ComponentName targetActivity;
    private final int targetUid;
    private final Rect crop;
    private final Rect touchArea;
    private final Bitmap original;
    private final Rect originalBounds;
    private final FixedScreenshotBands.Source fixedSource;
    private final ScrollAlignment.FrameEdges frameEdges;
    private final MotionEvent.PointerProperties[] finger = {new MotionEvent.PointerProperties()};
    private final MotionEvent.PointerCoords[] location = {new MotionEvent.PointerCoords()};
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread frameThread = new HandlerThread("LongScreenshotFrames");
    private final HandlerThread inputThread = new HandlerThread("LongScreenshotInput");
    private final AtomicBoolean stopping = new AtomicBoolean();
    private final ArrayDeque<int[]> availableSamples = new ArrayDeque<>(2);
    private int[] sampleBlock;
    private int[] sampleColumns;
    private Handler frames;
    private Handler input;
    private Button finishButton;
    private Object captureArgs;
    private Frame anchor;
    private Frame previous;
    private Frame initialFrame;
    private boolean edgesResolved;
    private boolean uncertainAlignment;
    private final int[] matchBlock = new int[MATCH_BLOCK_SIZE * MATCH_BLOCK_SIZE];
    private final int[] matchStrip = new int[MATCH_BLOCK_SIZE
            * (MATCH_BLOCK_SIZE + 2 * MATCH_SEARCH_RADIUS)];
    private ScrollPng output;
    private FixedScreenshotBands fixedBands;
    private volatile int position;
    private volatile boolean stationary;
    private int bottom;
    private int maxOutputHeight;
    private int unchangedGestures;
    private long downTime;
    private long nextTargetCheck;
    private float fingerY;
    private volatile boolean suppressEditor;
    private boolean shelfHidden;
    private volatile boolean targetChanged;

    ContinuousCapture(Access api, Object host, UserHandle owner, Object response, Runnable onClosed)
            throws ReflectiveOperationException {
        this.api = api;
        this.host = host;
        this.owner = owner;
        this.onClosed = onClosed;
        if (!Process.myUserHandle().equals(owner)) {
            throw new IllegalStateException("Screenshot target is in a different profile");
        }
        context = (Context) Reflect.field(host, "context");
        display = (Display) Reflect.field(host, "display");
        displayId = display.getDisplayId();
        rotation = display.getRotation();
        Context overlayContext = context.createDisplayContext(display)
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
        windowManager = overlayContext.getSystemService(WindowManager.class);
        activities = context.getSystemService(ActivityManager.class);
        source = Reflect.field(Reflect.field(host, "imageCapture"), "windowManager");
        shelf = (View) Reflect.field(Reflect.field(host, "viewProxy"), "view");
        shelfVisibility = shelf.getVisibility();
        Object screenshot = Reflect.field(host, "pendingScreenshotData");
        taskId = (int) Reflect.field(screenshot, "taskId");
        targetActivity = (ComponentName) Reflect.field(screenshot, "topComponent");
        original = (Bitmap) Reflect.field(screenshot, "bitmap");
        originalBounds = (Rect) Reflect.field(screenshot, "originalScreenBounds");
        String packageName = (String) api.getResponsePackage.invoke(response);
        if (targetActivity == null || !targetActivity.getPackageName().equals(packageName)) {
            throw new TargetChangedException();
        }
        try {
            targetUid = context.getPackageManager().getPackageUid(packageName, 0);
        } catch (PackageManager.NameNotFoundException e) {
            throw new IllegalStateException("Screenshot target is unavailable", e);
        }
        crop = new Rect((Rect) api.getResponseBounds.invoke(response));
        Rect window = (Rect) api.getWindowBounds.invoke(response);
        if (window != null) crop.offset(window.left, window.top);
        var metrics = windowManager.getCurrentWindowMetrics();
        Rect available = new Rect(metrics.getBounds());
        var insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(SAFE_INSETS);
        available.inset(insets.left, insets.top, insets.right, insets.bottom);
        if (!crop.intersect(available) || crop.height() < 180 || crop.width() < 80 || taskId < 0) {
            throw new IllegalStateException("No suitable scroll viewport");
        }
        touchArea = new Rect(crop);
        boolean keepFixed = ModuleOptions.keepFixedBands();
        boolean compareFrames = keepFixed && ModuleOptions.compareFixedFrames();
        if (compareFrames && window != null && originalBounds != null) {
            Rect fullWindow = new Rect(window);
            if (fullWindow.intersect(originalBounds) && fullWindow.contains(crop)) {
                crop.set(fullWindow);
            }
        }
        frameEdges = compareFrames ? new ScrollAlignment.FrameEdges(crop.height()) : null;
        // Only the system-reported mode uses the scroll response to choose the fixed strips.
        fixedSource = keepFixed && !compareFrames
                ? FixedScreenshotBands.source(original, originalBounds, window, crop) : null;
        if (!targetStillVisible()) throw new TargetChangedException();
        bottom = crop.height();
        finishButton = new Button(overlayContext);
        finger[0].id = 0;
        finger[0].toolType = MotionEvent.TOOL_TYPE_FINGER;
        location[0].size = 1;
    }

    void start(Method stopInput, int timeoutMessage) {
        try {
            ((Handler) Reflect.field(host, "screenshotHandler")).removeMessages(timeoutMessage);
            stopInput.invoke(Reflect.field(host, "viewProxy"));
            shelf.setVisibility(View.INVISIBLE);
            shelfHidden = true;
            showFinishButton();
            Object nativeWindow = Reflect.field(host, "window");
            Reflect.method(nativeWindow.getClass(), "removeWindow").invoke(nativeWindow);
            frameThread.start();
            inputThread.start();
            frames = new Handler(frameThread.getLooper());
            input = new Handler(inputThread.getLooper());
            finishButton.post(() -> prepareSurface(0));
        } catch (ReflectiveOperationException | RuntimeException e) {
            fail(e);
        }
    }

    private void showFinishButton() {
        String language = context.getResources().getConfiguration().getLocales().get(0).getLanguage();
        finishButton.setText("zh".equals(language) ? "结束并保存" : "Finish and save");
        finishButton.setAllCaps(false);
        float density = context.getResources().getDisplayMetrics().density;
        applyScreenshotButtonColors();
        finishButton.setPadding((int) (18 * density), 0, (int) (18 * density), 0);
        finishButton.setOnClickListener(view -> finish(false));
        finishButton.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) view.performClick();
            return true;
        });
        var params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                Math.round(48 * density),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                android.graphics.PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.BOTTOM | Gravity.END;
        params.setFitInsetsTypes(SAFE_INSETS);
        params.setFitInsetsIgnoringVisibility(true);
        params.x = Math.round(14 * density);
        params.y = Math.round(12 * density);
        params.setTitle("Long screenshot controls");
        windowManager.addView(finishButton, params);
    }

    private void applyScreenshotButtonColors() {
        Context shelfContext = shelf.getContext();
        var resources = shelfContext.getResources();
        String systemUi = ScrollScreenshotModule.SYSTEM_UI;
        int layout = resources.getIdentifier("shelf_action_chip", "layout", systemUi);
        int text = resources.getIdentifier("overlay_action_chip_text", "id", systemUi);
        View chip = LayoutInflater.from(shelfContext).inflate(layout, null);
        TextView chipText = chip.requireViewById(text);
        finishButton.setBackgroundTintList(null);
        finishButton.setBackground(chip.getBackground().mutate());
        finishButton.setTextColor(chipText.getTextColors());
    }

    private void prepareSurface(int attempts) {
        if (stopping.get()) return;
        try {
            Object root = api.getViewRoot.invoke(finishButton);
            Object layer = root == null ? null : api.getSurface.invoke(root);
            if (shelf.isAttachedToWindow()
                    || !(layer instanceof SurfaceControl surface) || !surface.isValid()) {
                if (attempts >= 20) {
                    throw new IllegalStateException("Screenshot window handoff did not complete");
                }
                main.postDelayed(() -> prepareSurface(attempts + 1), 25);
                return;
            }
            restoreShelfVisibility();
            Object builder = api.args.newInstance();
            api.setCrop.invoke(builder, crop);
            Object exclusions = Array.newInstance(SurfaceControl.class, 1);
            Array.set(exclusions, 0, surface);
            api.setExclude.invoke(builder, exclusions);
            captureArgs = api.buildArgs.invoke(builder);
            frames.post(this::firstFrame);
        } catch (ReflectiveOperationException | RuntimeException e) {
            fail(e);
        }
    }

    private void firstFrame() {
        if (stopping.get()) return;
        Frame baseline = null;
        try {
            baseline = originalFrame();
            previous = captureFrame(0, baseline);
            anchor = previous;
            if (frameEdges != null) initialFrame = previous;
            maxOutputHeight = (MARKUP_PIXEL_LIMIT - 1) / previous.bitmap.getWidth();
            output = new ScrollPng(context.getCacheDir(), previous.bitmap.getWidth());
            if (fixedSource != null) {
                fixedBands = fixedSource.copy();
                if (fixedBands != null) {
                    if (bodyHeightLimit() < 1) throw new IOException("Fixed areas exceed Markup size limit");
                    fixedBands.writeTop(output);
                }
            }
            Log.i(ScrollScreenshotModule.TAG, "Continuous scroll started for screenshot");
            if (crop.height() >= bodyHeightLimit()) {
                finish(false);
                return;
            }
            input.post(this::beginGesture);
            frames.postDelayed(this::sample, FRAME_MS);
        } catch (Exception | OutOfMemoryError e) {
            if (baseline != null && baseline != previous) recycleFrame(baseline);
            fail(e);
        }
    }

    private Frame originalFrame() {
        if (original == null || original.isRecycled() || originalBounds == null
                || !originalBounds.contains(crop)
                || original.getWidth() != originalBounds.width()
                || original.getHeight() != originalBounds.height()) return null;
        Bitmap region = Bitmap.createBitmap(original, crop.left - originalBounds.left,
                crop.top - originalBounds.top, crop.width(), crop.height());
        Bitmap copy = null;
        try {
            copy = region.copy(Bitmap.Config.ARGB_8888, false);
            return copy == null ? null : new Frame(copy, 0, sampleRows(copy));
        } catch (RuntimeException | OutOfMemoryError error) {
            if (copy != null) copy.recycle();
            throw error;
        } finally {
            if (region != original) region.recycle();
        }
    }

    private Frame captureFrame(int offset, Frame baseline) throws ReflectiveOperationException {
        if (!targetStillVisible()) throw new TargetChangedException();
        Object listener = api.newListener.invoke(null);
        api.captureDisplay.invoke(source, displayId, captureArgs, listener);
        Object result = api.getBuffer.invoke(listener);
        if (result == null) throw new IllegalStateException("System screenshot returned no buffer");
        HardwareBuffer buffer = (HardwareBuffer) api.getHardwareBuffer.invoke(result);
        Bitmap raw = null;
        Bitmap image = null;
        try {
            raw = (Bitmap) api.asBitmap.invoke(result);
            if (raw == null || raw.getWidth() != crop.width() || raw.getHeight() != crop.height()) {
                throw new IllegalStateException("Screenshot viewport changed");
            }
            if (!targetStillVisible()) throw new TargetChangedException();
            if (baseline != null) return baseline;
            image = raw.copy(Bitmap.Config.ARGB_8888, false);
            if (image == null) throw new IllegalStateException("Could not copy screenshot pixels");
            return new Frame(image, offset, sampleRows(image));
        } catch (RuntimeException | OutOfMemoryError e) {
            if (image != null) image.recycle();
            throw e;
        } finally {
            if (raw != null) raw.recycle();
            if (buffer != null) buffer.close();
        }
    }

    private boolean targetStillVisible() {
        if (targetChanged) return false;
        if (display.isValid() && display.getRotation() == rotation) {
            List<ActivityManager.RunningTaskInfo> tasks = activities.getRunningTasks(1);
            if (!tasks.isEmpty() && tasks.get(0).taskId == taskId) {
                ComponentName top = tasks.get(0).topActivity;
                if (top == null || targetActivity.getPackageName().equals(top.getPackageName())) {
                    return true;
                }
            }
        }
        targetChanged = true;
        return false;
    }

    private int[] sampleRows(Bitmap image) {
        int columns = ScrollAlignment.COLUMNS;
        int width = image.getWidth();
        int height = image.getHeight();
        int[] samples = availableSamples.pollFirst();
        if (samples == null) samples = new int[height * columns];
        if (sampleBlock == null) {
            sampleBlock = new int[width * SAMPLE_BLOCK_ROWS];
            sampleColumns = new int[columns];
            for (int x = 0; x < columns; x++) sampleColumns[x] = (x + 1) * width / (columns + 1);
        }
        for (int top = 0; top < height; top += SAMPLE_BLOCK_ROWS) {
            int count = Math.min(SAMPLE_BLOCK_ROWS, height - top);
            image.getPixels(sampleBlock, 0, width, 0, top, width, count);
            for (int y = 0; y < count; y++) {
                for (int x = 0; x < columns; x++) {
                    samples[(top + y) * columns + x] = sampleBlock[y * width + sampleColumns[x]];
                }
            }
        }
        return samples;
    }

    private void sample() {
        if (stopping.get()) return;
        Frame captured = null;
        try {
            captured = captureFrame(position, null);
            ScrollAlignment.Motion motion = ScrollAlignment.measure(previous.samples,
                    captured.samples, crop.height());
            stationary = motion.stationary();
            if (motion.offset() > 0) {
                int shift = exactShift(previous.bitmap, captured.bitmap, motion.offset());
                if (shift == 0) {
                    shift = motion.offset();
                    uncertainAlignment = true;
                }
                position += shift;
                int written = bodyHeight();
                Frame current = new Frame(captured.bitmap, position, captured.samples);
                if (resolveEdges(current, shift, written) && shouldAppend(current)) {
                    appendFrame(current, written);
                }
                if (previous != anchor && previous != initialFrame) recycleFrame(previous);
                previous = current;
                captured = null;
                if (context.getCacheDir().getUsableSpace() < DISK_RESERVE_BYTES) finish(true);
            }
        } catch (Exception | OutOfMemoryError e) {
            ModuleOptions.issue("Continuous screenshot frame capture failed", e);
            finish(true);
        } finally {
            if (captured != null && captured.bitmap != anchor.bitmap) recycleFrame(captured);
        }
        if (!stopping.get()) frames.postDelayed(this::sample, FRAME_MS);
    }

    private int exactShift(Bitmap older, Bitmap newer, int estimate) {
        int minShift = Math.max(1, estimate - MATCH_SEARCH_RADIUS);
        int maxShift = Math.min(estimate + MATCH_SEARCH_RADIUS,
                newer.getHeight() - MATCH_BLOCK_SIZE);
        int lastBlockTop = newer.getHeight() - maxShift - MATCH_BLOCK_SIZE;
        int candidates = maxShift - minShift + 1;
        long matches = (1L << candidates) - 1;
        int stride = MATCH_BLOCK_SIZE;
        for (int i = 1; i <= 3 && matches != 0; i++) {
            int x = (newer.getWidth() - stride) * i / 4;
            int y = lastBlockTop * i / 4;
            newer.getPixels(matchBlock, 0, stride, x, y, stride, stride);
            older.getPixels(matchStrip, 0, stride, x, y + minShift, stride, stride + candidates - 1);
            for (long remaining = matches; remaining != 0; remaining &= remaining - 1) {
                int offset = Long.numberOfTrailingZeros(remaining);
                int start = offset * stride;
                if (!java.util.Arrays.equals(matchBlock, 0, matchBlock.length,
                        matchStrip, start, start + matchBlock.length)) {
                    matches &= ~(1L << offset);
                }
            }
        }
        return Long.bitCount(matches) == 1 ? minShift + Long.numberOfTrailingZeros(matches) : 0;
    }

    private boolean resolveEdges(Frame current, int shift, int written) {
        if (frameEdges == null) {
            // Disable implicit footer detection while testing the fixed-area settings.
            // int footer = ScrollAlignment.footer(previous.samples, current.samples, shift, crop.height());
            // if (footer < bottom && footer + anchor.offset > written) bottom = footer;
            return true;
        }
        if (!edgesResolved && frameEdges.observe(initialFrame.samples, current.samples, position)) {
            edgesResolved = true;
            bottom = frameEdges.bottom();
            ModuleOptions.debug("Frame comparison fixed rows: top=" + frameEdges.top()
                    + ", bottom=" + (crop.height() - bottom));
        }
        return edgesResolved;
    }

    private void appendFrame(Frame current, int written) throws IOException {
        int top = frameEdges == null ? 0 : frameEdges.top();
        int seam = ScrollAlignment.join(anchor.samples, anchor.offset, current.samples,
                current.offset, written, crop.height(), top, bottom);
        if (seam >= 0) {
            int limit = bodyHeightLimit();
            if (seam >= limit) {
                finish(false);
                return;
            }
            output.append(anchor.bitmap, written - anchor.offset, seam - anchor.offset);
            if (anchor != previous && anchor != initialFrame) recycleFrame(anchor);
            anchor = current;
            ModuleOptions.debug("Continuous scroll accepted seam at row " + seam);
            int viewportEnd = edgesResolved ? bottom : crop.height();
            if (anchor.offset + viewportEnd >= limit) finish(false);
        } else if (current.offset - anchor.offset >= (bottom - top) * 3 / 4) {
            finish(true);
        }
    }

    private boolean shouldAppend(Frame current) {
        int top = frameEdges == null ? 0 : frameEdges.top();
        // Start looking at 40% overlap so one sampling interval can cross the target.
        return current.offset - anchor.offset >= (bottom - top) * 3 / 5
                || current.offset + bottom >= bodyHeightLimit();
    }

    private int bodyHeight() {
        return output.height() - (fixedBands == null ? 0 : fixedBands.topHeight());
    }

    private int bodyHeightLimit() {
        int fixedRows = fixedBands == null ? 0 : fixedBands.topHeight() + fixedBands.bottomHeight();
        if (edgesResolved) fixedRows += crop.height() - bottom;
        return maxOutputHeight - fixedRows;
    }

    private void beginGesture() {
        if (stopping.get()) return;
        try {
            if (!targetStillVisible()) {
                finish(true);
                return;
            }
            int start = position;
            fingerY = touchArea.top + touchArea.height() * 0.79f;
            downTime = SystemClock.uptimeMillis();
            nextTargetCheck = downTime + TARGET_CHECK_MS;
            sendTouch(MotionEvent.ACTION_DOWN, fingerY, INPUT_WAIT_FOR_RESULT);
            input.postDelayed(() -> moveFinger(start), INPUT_STEP_MS);
        } catch (ReflectiveOperationException | RuntimeException e) {
            ModuleOptions.issue("Continuous screenshot touch failed", e);
            finish(true);
        }
    }

    private void moveFinger(int start) {
        if (stopping.get() || downTime == 0) return;
        try {
            long now = SystemClock.uptimeMillis();
            long elapsed = now - downTime;
            if (now >= nextTargetCheck || elapsed >= GESTURE_MS) {
                nextTargetCheck = now + TARGET_CHECK_MS;
                if (!targetStillVisible()) {
                    finish(true);
                    return;
                }
            }
            double fraction = Math.min(1.0, (double) elapsed / GESTURE_MS);
            float easing = (float) ((1.0 - Math.cos(Math.PI * fraction)) / 2.0);
            fingerY = touchArea.top + touchArea.height() * (0.79f - 0.57f * easing);
            if (fraction == 1.0) {
                sendTouch(MotionEvent.ACTION_UP, fingerY, INPUT_WAIT_FOR_RESULT);
                downTime = 0;
                frames.postDelayed(() -> afterGesture(start), FRAME_SETTLE_MS);
            } else {
                sendTouch(MotionEvent.ACTION_MOVE, fingerY, INPUT_ASYNC);
                input.postDelayed(() -> moveFinger(start), INPUT_STEP_MS);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            ModuleOptions.issue("Continuous scrolling could not inject a touch event", e);
            finish(true);
        }
    }

    private void sendTouch(int action, float y, int mode) throws ReflectiveOperationException {
        location[0].x = touchArea.left + touchArea.width() * 0.46f;
        location[0].y = y;
        location[0].pressure = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL
                ? 0 : 1;
        MotionEvent event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action,
                1, finger, location, 0, 0, 1, 1, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
        try {
            api.setDisplay.invoke(event, displayId);
            if (!(boolean) api.inject.invoke(api.inputManager, event, mode, targetUid)) {
                throw new IllegalStateException("Input rejected by the target window");
            }
        } finally {
            event.recycle();
        }
    }

    private void afterGesture(int start) {
        if (stopping.get()) return;
        if (position - start < 4) {
            unchangedGestures++;
            if (unchangedGestures >= 2) {
                finish(!stationary);
                return;
            }
        } else {
            unchangedGestures = 0;
        }
        input.post(this::beginGesture);
    }

    void interruptForNewScreenshot() {
        suppressEditor = true;
        finish(true);
    }

    private void finish(boolean partial) {
        if (!stopping.compareAndSet(false, true)) return;
        main.post(() -> {
            if (finishButton != null) {
                finishButton.setEnabled(false);
                boolean zh = "zh".equals(context.getResources().getConfiguration().getLocales()
                        .get(0).getLanguage());
                finishButton.setText(zh ? "正在保存…" : "Saving…");
            }
        });
        if (input != null) {
            input.removeCallbacksAndMessages(null);
            input.post(() -> {
                try {
                    if (downTime != 0) sendTouch(MotionEvent.ACTION_CANCEL, fingerY, INPUT_ASYNC);
                } catch (ReflectiveOperationException | RuntimeException e) {
                    ModuleOptions.issue("Could not cancel screenshot touch", e);
                } finally {
                    downTime = 0;
                    inputThread.quitSafely();
                    if (frames != null) frames.post(() -> save(partial));
                }
            });
        } else if (frames != null) {
            frames.post(() -> save(partial));
        } else {
            main.post(() -> {
                if (!suppressEditor) toast("无法启动连续滚动长截图");
                closeWindow();
            });
        }
    }

    private void save(boolean partial) {
        Uri saved = null;
        try {
            if (anchor == null || output == null) throw new IllegalStateException("No screenshot frame");
            if (previous != anchor && (frameEdges == null || edgesResolved)) {
                appendFrame(previous, bodyHeight());
            }
            int start = bodyHeight() - anchor.offset;
            int limit = bodyHeightLimit() - anchor.offset;
            if (edgesResolved && bottom < crop.height()) {
                output.append(anchor.bitmap, start, Math.min(bottom, limit));
                output.append(initialFrame.bitmap, bottom, crop.height());
            } else {
                output.append(anchor.bitmap, start, Math.min(crop.height(), limit));
            }
            if (fixedBands != null) fixedBands.writeBottom(output);
            saved = publish();
            Log.i(ScrollScreenshotModule.TAG, "Continuous screenshot saved, height=" + output.height());
        } catch (Exception | OutOfMemoryError e) {
            ModuleOptions.issue("Continuous screenshot export failed", e);
        } finally {
            releaseFrames();
            frameThread.quitSafely();
            Uri uri = saved;
            boolean incomplete = partial || (anchor != null && position - anchor.offset > 32);
            main.post(() -> openResult(uri, incomplete));
        }
    }

    private Uri publish() throws IOException {
        ContentResolver resolver = context.getContentResolver();
        ContentValues data = new ContentValues();
        data.put(MediaStore.Images.Media.DISPLAY_NAME,
                "LongScreenshot_" + LocalDateTime.now().format(FILE_TIME) + ".png");
        data.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Screenshots");
        data.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        data.put(MediaStore.Images.Media.WIDTH, crop.width());
        data.put(MediaStore.Images.Media.HEIGHT, output.height());
        data.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), data);
        if (uri == null) throw new IOException("MediaStore returned no URI");
        try {
            try (OutputStream stream = resolver.openOutputStream(uri, "w")) {
                if (stream == null) throw new IOException("MediaStore returned no output stream");
                output.writeTo(stream);
            }
            data.clear();
            data.put(MediaStore.Images.Media.IS_PENDING, 0);
            if (resolver.update(uri, data, null, null) != 1) throw new IOException("Could not publish image");
            return uri;
        } catch (IOException | RuntimeException e) {
            try {
                resolver.delete(uri, null, null);
            } catch (RuntimeException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }

    private void openResult(Uri uri, boolean partial) {
        if (suppressEditor) {
            closeWindow();
            return;
        }
        if (uri == null) {
            toast("滚动长截图失败");
            closeWindow();
            return;
        }
        if (uncertainAlignment) {
            boolean zh = "zh".equals(context.getResources().getConfiguration()
                    .getLocales().get(0).getLanguage());
            toast(zh ? "部分画面未能精确对齐，长图可能有拼接问题"
                    : "Some frames could not be aligned exactly. The screenshot may have stitching errors.");
        }
        try {
            api.edit.invoke(Reflect.field(host, "actionIntentCreator"), uri,
                    (Consumer<Intent>) intent -> main.post(() -> launchEditor(intent, partial)));
            closeWindow();
        } catch (ReflectiveOperationException | RuntimeException e) {
            ModuleOptions.issue("Could not create system screenshot editor intent", e);
            toast("长图已保存，无法打开编辑器");
            closeWindow();
        }
    }

    private void launchEditor(Intent intent, boolean partial) {
        try {
            if (suppressEditor || !targetStillVisible()) return;
            ActivityOptions options = ActivityOptions.makeBasic();
            options.setLaunchDisplayId(displayId);
            api.launch.invoke(context, intent, options.toBundle(), owner);
            if (partial && !uncertainAlignment) {
                toast("滚动提前结束，已保存可确认的部分");
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            ModuleOptions.issue("Could not open system screenshot editor", e);
            toast("长图已保存，无法打开编辑器");
        }
    }

    private void releaseFrames() {
        if (previous != null && previous != anchor && previous != initialFrame) previous.bitmap.recycle();
        if (anchor != null) anchor.bitmap.recycle();
        if (initialFrame != null && initialFrame != anchor) initialFrame.bitmap.recycle();
        availableSamples.clear();
        sampleBlock = null;
        sampleColumns = null;
        if (fixedBands != null) fixedBands.close();
        if (output != null) {
            try {
                output.close();
            } catch (IOException e) {
                ModuleOptions.issue("Could not close screenshot spool", e);
            }
        }
    }

    private void recycleFrame(Frame frame) {
        frame.bitmap.recycle();
        if (availableSamples.size() < 2) availableSamples.addFirst(frame.samples);
    }

    private void fail(Throwable error) {
        ModuleOptions.issue("Could not start continuous scroll capture", error);
        finish(true);
    }

    private void hideControls() {
        if (finishButton != null && finishButton.isAttachedToWindow()) {
            windowManager.removeViewImmediate(finishButton);
        }
        finishButton = null;
    }

    private void closeWindow() {
        hideControls();
        restoreShelfVisibility();
        onClosed.run();
    }

    private void restoreShelfVisibility() {
        if (!shelfHidden) return;
        shelfHidden = false;
        shelf.setVisibility(shelfVisibility);
    }

    private void toast(String message) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show();
    }

    private record Frame(Bitmap bitmap, int offset, int[] samples) {}

    static final class TargetChangedException extends IllegalStateException {
        TargetChangedException() { super("Screenshot target changed"); }
    }

    static final class Access {
        final Method getResponseBounds;
        final Method getWindowBounds;
        final Method getResponsePackage;
        final Method getSurface;
        final Method getViewRoot;
        final Constructor<?> args;
        final Method setCrop;
        final Method setExclude;
        final Method buildArgs;
        final Method captureDisplay;
        final Method newListener;
        final Method getBuffer;
        final Method getHardwareBuffer;
        final Method asBitmap;
        final Object inputManager;
        final Method setDisplay;
        final Method inject;
        final Method edit;
        final Method launch;

        Access(ClassLoader loader) throws ReflectiveOperationException {
            Class<?> response = loader.loadClass("android.view.ScrollCaptureResponse");
            getResponseBounds = Reflect.method(response, "getBoundsInWindow");
            getWindowBounds = Reflect.method(response, "getWindowBounds");
            getResponsePackage = Reflect.method(response, "getPackageName");
            getViewRoot = Reflect.method(View.class, "getViewRootImpl");
            getSurface = Reflect.method(loader.loadClass("android.view.ViewRootImpl"), "getSurfaceControl");
            String capture = "android.window.ScreenCaptureInternal";
            Class<?> screen = loader.loadClass(capture);
            Class<?> captureArgs = loader.loadClass(capture + "$CaptureArgs");
            Class<?> baseBuilder = loader.loadClass(capture + "$CaptureArgs$Builder");
            args = baseBuilder.getDeclaredConstructor();
            setCrop = Reflect.method(baseBuilder, "setSourceCrop", Rect.class);
            setExclude = Reflect.method(baseBuilder, "setExcludeLayers", SurfaceControl[].class);
            buildArgs = Reflect.method(baseBuilder, "build");
            captureDisplay = Reflect.method(loader.loadClass("android.view.IWindowManager"),
                    "captureDisplay", int.class, captureArgs,
                    loader.loadClass(capture + "$ScreenCaptureListener"));
            newListener = Reflect.method(screen, "createSyncCaptureListener");
            getBuffer = Reflect.method(newListener.getReturnType(), "getBuffer");
            getHardwareBuffer = Reflect.method(getBuffer.getReturnType(), "getHardwareBuffer");
            asBitmap = Reflect.method(getBuffer.getReturnType(), "asBitmap");
            Class<?> input = loader.loadClass("android.hardware.input.InputManagerGlobal");
            inputManager = Reflect.method(input, "getInstance").invoke(null);
            setDisplay = Reflect.method(InputEvent.class, "setDisplayId", int.class);
            inject = Reflect.method(input, "injectInputEvent", InputEvent.class, int.class, int.class);
            edit = Reflect.method(loader.loadClass(ScrollScreenshotModule.SCREENSHOT + "ActionIntentCreator"),
                    "createEdit", Uri.class, Consumer.class);
            launch = Reflect.method(Context.class, "startActivityAsUser",
                    Intent.class, Bundle.class, UserHandle.class);
        }
    }
}
