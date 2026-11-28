package com.wellorbetter.longscreenshot;

import android.graphics.Bitmap;
import android.graphics.Rect;

import java.io.IOException;

/** Keeps the fixed strips of the first screenshot aligned with the scroll viewport. */
final class FixedScreenshotBands implements AutoCloseable {
    record Rows(int topStart, int topEnd, int bottomStart, int bottomEnd) {
        boolean isEmpty() {
            return topStart == topEnd && bottomStart == bottomEnd;
        }
    }

    static Rows rows(int shotTop, int shotBottom, int windowTop, int windowBottom,
            int viewportTop, int viewportBottom) {
        int first = Math.max(shotTop, windowTop);
        int last = Math.min(shotBottom, windowBottom);
        if (viewportTop < first || viewportBottom > last || viewportTop >= viewportBottom) {
            return new Rows(0, 0, 0, 0);
        }
        return new Rows(first - shotTop, viewportTop - shotTop,
                viewportBottom - shotTop, last - shotTop);
    }

    record Source(Bitmap image, int left, int width, Rows rows) {
        FixedScreenshotBands copy() {
            if (image.isRecycled()) return null;
            Bitmap top = null;
            Bitmap bottom = null;
            try {
                top = strip(rows.topStart(), rows.topEnd());
                bottom = strip(rows.bottomStart(), rows.bottomEnd());
                return new FixedScreenshotBands(top, bottom);
            } catch (RuntimeException | OutOfMemoryError error) {
                recycle(top);
                recycle(bottom);
                ModuleOptions.issue("Could not preserve fixed screenshot areas", error);
                return null;
            }
        }

        private Bitmap strip(int start, int end) {
            if (start == end) return null;
            Bitmap region = Bitmap.createBitmap(image, left, start, width, end - start);
            if (region != image && region.getConfig() != Bitmap.Config.HARDWARE) return region;
            try {
                Bitmap copy = region.copy(Bitmap.Config.ARGB_8888, false);
                if (copy == null) throw new IllegalStateException("Could not copy screenshot strip");
                return copy;
            } finally {
                if (region != image) region.recycle();
            }
        }
    }

    static Source source(Bitmap original, Rect screenshot, Rect window, Rect viewport) {
        if (original == null || original.isRecycled() || screenshot == null || window == null
                || original.getWidth() != screenshot.width()
                || original.getHeight() != screenshot.height()
                || !screenshot.contains(viewport) || viewport.left < window.left
                || viewport.right > window.right) return null;
        Rows rows = rows(screenshot.top, screenshot.bottom, window.top, window.bottom,
                viewport.top, viewport.bottom);
        if (rows.isEmpty()) return null;
        return new Source(original, viewport.left - screenshot.left, viewport.width(), rows);
    }

    private final Bitmap top;
    private final Bitmap bottom;

    private FixedScreenshotBands(Bitmap top, Bitmap bottom) {
        this.top = top;
        this.bottom = bottom;
    }

    int topHeight() { return top == null ? 0 : top.getHeight(); }
    int bottomHeight() { return bottom == null ? 0 : bottom.getHeight(); }

    void writeTop(ScrollPng output) throws IOException {
        if (top != null) output.append(top, 0, top.getHeight());
    }

    void writeBottom(ScrollPng output) throws IOException {
        if (bottom != null) output.append(bottom, 0, bottom.getHeight());
    }

    private static void recycle(Bitmap bitmap) {
        if (bitmap != null) bitmap.recycle();
    }

    @Override public void close() {
        recycle(top);
        recycle(bottom);
    }
}
