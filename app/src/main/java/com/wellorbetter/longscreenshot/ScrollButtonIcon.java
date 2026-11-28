package com.wellorbetter.longscreenshot;

import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/** Capture corners and a down arrow, tinted by the screenshot shelf. */
final class ScrollButtonIcon extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path shape = new Path();
    private final int size;
    private ColorStateList tint;
    private ColorFilter filter;

    ScrollButtonIcon(float density) {
        size = Math.round(24 * density);
        paint.setColor(0xFFFFFFFF);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.75f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        shape.moveTo(8, 4);
        shape.lineTo(4, 4);
        shape.lineTo(4, 8);
        shape.moveTo(16, 4);
        shape.lineTo(20, 4);
        shape.lineTo(20, 8);
        shape.moveTo(4, 16);
        shape.lineTo(4, 20);
        shape.lineTo(8, 20);
        shape.moveTo(16, 20);
        shape.lineTo(20, 20);
        shape.lineTo(20, 16);
        shape.moveTo(12, 6);
        shape.lineTo(12, 17);
        shape.moveTo(8.5f, 13.5f);
        shape.lineTo(12, 17);
        shape.lineTo(15.5f, 13.5f);
    }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        int restoreTo = canvas.save();
        canvas.translate(bounds.left, bounds.top);
        canvas.scale(bounds.width() / 24f, bounds.height() / 24f);
        canvas.drawPath(shape, paint);
        canvas.restoreToCount(restoreTo);
    }

    @Override public void setAlpha(int alpha) {
        paint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override public void setColorFilter(ColorFilter filter) {
        this.filter = filter;
        updateTint(getState());
        invalidateSelf();
    }

    @Override public void setTintList(ColorStateList tint) {
        this.tint = tint;
        updateTint(getState());
        invalidateSelf();
    }

    @Override public boolean isStateful() {
        return tint != null && tint.isStateful();
    }

    @Override protected boolean onStateChange(int[] state) {
        if (!isStateful()) return false;
        updateTint(state);
        return true;
    }

    private void updateTint(int[] state) {
        ColorFilter color = filter;
        if (color == null && tint != null) {
            color = new PorterDuffColorFilter(
                    tint.getColorForState(state, tint.getDefaultColor()), PorterDuff.Mode.SRC_IN);
        }
        paint.setColorFilter(color);
    }

    @Override @SuppressWarnings("deprecation")
    public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    @Override public int getIntrinsicWidth() { return size; }
    @Override public int getIntrinsicHeight() { return size; }
}
