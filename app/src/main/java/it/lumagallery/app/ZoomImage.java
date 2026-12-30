package it.lumagallery.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.ImageView;

final class ZoomImage extends ImageView {
    private final Matrix transform = new Matrix();
    private final ScaleGestureDetector pinch;
    private final GestureDetector gestures;
    private float zoom = 1f;
    private boolean pinched;
    private boolean locked;

    ZoomImage(Context context, Runnable previous, Runnable next) {
        super(context);
        setBackgroundColor(0xff08090b);
        setScaleType(ScaleType.MATRIX);
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                pinched = true;
                scale(detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                return true;
            }
        });
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }
            @Override public boolean onDoubleTap(MotionEvent event) {
                if (zoom > 1f) fit();
                else scale(2.5f, event.getX(), event.getY());
                return true;
            }
            @Override public boolean onScroll(MotionEvent first, MotionEvent last, float dx, float dy) {
                if (zoom > 1f && !pinch.isInProgress()) {
                    transform.postTranslate(-dx, -dy);
                    constrain();
                    setImageMatrix(transform);
                }
                return true;
            }
            @Override public boolean onFling(MotionEvent first, MotionEvent last, float x, float y) {
                if (first != null && last != null && Math.abs(x) > Math.abs(y) * 1.4f && zoom <= 1f && !pinched
                        && Math.abs(last.getX() - first.getX()) > getWidth() * .12f) {
                    if (x < 0) next.run();
                    else previous.run();
                    return true;
                }
                return false;
            }
        });
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        fit();
    }

    @Override public void setImageBitmap(Bitmap bitmap) {
        super.setImageBitmap(bitmap);
        fit();
    }

    private void fit() {
        Drawable drawable = getDrawable();
        if (drawable == null || getWidth() == 0 || getHeight() == 0) return;
        transform.setRectToRect(bounds(drawable), new RectF(0, 0, getWidth(), getHeight()), Matrix.ScaleToFit.CENTER);
        zoom = 1f;
        setImageMatrix(transform);
    }

    private static RectF bounds(Drawable drawable) {
        return new RectF(0, 0, drawable.getIntrinsicWidth(), drawable.getIntrinsicHeight());
    }

    private void scale(float multiplier, float x, float y) {
        if (getDrawable() == null) return;
        float adjusted = Math.max(1f, Math.min(6f, zoom * multiplier));
        transform.postScale(adjusted / zoom, adjusted / zoom, x, y);
        zoom = adjusted;
        constrain();
        setImageMatrix(transform);
    }

    private void constrain() {
        RectF rect = bounds(getDrawable());
        transform.mapRect(rect);
        transform.postTranslate(correction(rect.left, rect.right, getWidth()),
                correction(rect.top, rect.bottom, getHeight()));
    }

    private static float correction(float start, float end, int viewport) {
        if (end - start <= viewport) return (viewport - (end + start)) / 2;
        if (start > 0) return -start;
        return Math.max(0, viewport - end);
    }

    /**
     * Modalità ricalco: il disegno resta fermo così com'è (stesso zoom e
     * stessa posizione, così si può ricalcare anche un dettaglio ingrandito)
     * e nessun tocco ha effetto.
     */
    void setLocked(boolean locked) {
        this.locked = locked;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (locked) return true;
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) pinched = false;
        pinch.onTouchEvent(event);
        gestures.onTouchEvent(event);
        return true;
    }
}
