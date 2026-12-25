package com.ronnie.gatekeeper;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;

import java.util.Random;

/**
 * Hand-built interactive views: flowing themed background, swipeable
 * intention cards, countdown ring, confetti, flame.
 * Pure canvas, no libraries. Background is a cached bitmap;
 */
final class Views {
    private Views() {}

    // ==================================================================
    // Animated themed background: flowing gradient waves + floating
    // shapes + a glow that follows the finger (parallax touch).
    // ==================================================================
    static final class AnimatedBackground extends View {
        private final Ui.Theme theme;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG
                | Paint.FILTER_BITMAP_FLAG);
        private final Random rnd = new Random(42);
        private final float[] px, py, pr; // static ring/triangle spots
        private Bitmap cached;
        private int cachedW, cachedH;
        AnimatedBackground(Context c, Ui.Theme theme) {
            super(c);
            this.theme = theme;
            setLayerType(LAYER_TYPE_HARDWARE, null);
            int n = 12;
            px = new float[n]; py = new float[n]; pr = new float[n];
            for (int i = 0; i < n; i++) {
                px[i] = rnd.nextFloat();
                py[i] = rnd.nextFloat();
                pr[i] = 8 + rnd.nextFloat() * 24;
            }
        }

        // No frame loop and no touch glow: the scene is rendered
        // once per size (half resolution, smooth gradient) and
        // blitted. A full-screen gradient redraw every frame was
        // the popup lag.
        void setTouch(float x, float y) {}
        void clearTouch() {}

        @Override protected void onSizeChanged(int w, int h,
                                               int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            if (w > 0 && h > 0 && (w != cachedW || h != cachedH)) {
                cachedW = w; cachedH = h;
                renderCache(w, h);
            }
        }

        private void renderCache(int w, int h) {
            int bw = Math.max(1, w / 2), bh = Math.max(1, h / 2);
            Bitmap bmp = Bitmap.createBitmap(bw, bh,
                    Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(null);
            paint.setColor(Color.rgb(10, 8, 22));
            canvas.drawRect(0, 0, bw, bh, paint);
            paint.setShader(new LinearGradient(0, 0, bw, bh,
                    theme.gradient, null, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, bw, bh, paint);
            paint.setShader(new LinearGradient(0, 0, 0, bh,
                    new int[]{Color.argb(70, 0, 0, 0),
                            Color.argb(205, 0, 0, 0)},
                    null, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, bw, bh, paint);
            for (int i = 0; i < 3; i++) {
                float gx = bw * (0.25f + 0.25f * i);
                float gy = bh * (0.22f + 0.26f * i);
                float gr = bw * (0.34f + 0.08f * i);
                int col = theme.gradient[(i * 2 + 1)
                        % theme.gradient.length];
                paint.setShader(new RadialGradient(gx, gy, gr,
                        Color.argb(90, Color.red(col), Color.green(col),
                                Color.blue(col)),
                        Color.argb(0, Color.red(col), Color.green(col),
                                Color.blue(col)),
                        Shader.TileMode.CLAMP));
                canvas.drawCircle(gx, gy, gr, paint);
            }
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Math.max(1f,
                    Ui.dp(getContext(), 2) / 2f));
            for (int i = 0; i < px.length; i++) {
                paint.setColor(Color.argb(42, 255, 255, 255));
                float cxp = px[i] * bw, cyp = py[i] * bh;
                float r = Ui.dp(getContext(), pr[i]) / 2f;
                if (theme.playMotifs) {
                    Path tri = new Path();
                    tri.moveTo(cxp - r * 0.6f, cyp - r);
                    tri.lineTo(cxp - r * 0.6f, cyp + r);
                    tri.lineTo(cxp + r, cyp);
                    tri.close();
                    canvas.drawPath(tri, paint);
                } else {
                    canvas.drawCircle(cxp, cyp, r, paint);
                }
            }
            if (cached != null) cached.recycle();
            cached = bmp;
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w == 0 || h == 0) return;
            if (cached == null || w != cachedW || h != cachedH) {
                cachedW = w; cachedH = h;
                renderCache(w, h);
            }
            canvas.drawBitmap(cached, null,
                    new RectF(0, 0, w, h), paint);
        }

        @Override protected void onDetachedFromWindow() {
            if (cached != null) { cached.recycle(); cached = null; }
            cachedW = cachedH = 0;
            super.onDetachedFromWindow();
        }
    }

    // ==================================================================
    // Swipeable intention cards with spring snap.
    // ==================================================================
    static final class CardPager extends FrameLayout {
        interface OnPage { void onPage(int index); }

        private final View[] cards;
        private float offset;          // in page units
        private int current;
        private float downX, downOffset, lastX;
        private long downMs;
        private boolean dragging;
        private ValueAnimator snap;
        private OnPage listener;

        CardPager(Context c, View[] cards) {
            super(c);
            this.cards = cards;
            for (View card : cards) {
                addView(card, new LayoutParams(
                        LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
            }
            setClipChildren(false);
            setClipToPadding(false);
        }

        void setOnPage(OnPage l) { listener = l; }
        int current() { return current; }

        void goTo(int index, boolean animate) {
            current = Math.max(0, Math.min(cards.length - 1, index));
            if (snap != null) snap.cancel();
            if (!animate) {
                offset = current;
                layoutCards();
                if (listener != null) listener.onPage(current);
                return;
            }
            snap = ValueAnimator.ofFloat(offset, current);
            snap.setDuration(300);
            snap.setInterpolator(new OvershootInterpolator(1.15f));
            snap.addUpdateListener(a -> {
                offset = (Float) a.getAnimatedValue();
                layoutCards();
            });
            snap.start();
            if (listener != null) listener.onPage(current);
        }

        private float pageStep() {
            return getWidth() * 0.78f;
        }

        private void layoutCards() {
            int w = getWidth(), h = getHeight();
            if (w == 0) return;
            float cardW = w * 0.72f;
            for (int i = 0; i < cards.length; i++) {
                View card = cards[i];
                float dist = i - offset;
                float cx = w / 2f + dist * pageStep();
                float scale = 1f - Math.min(0.16f, Math.abs(dist) * 0.16f);
                card.setScaleX(scale);
                card.setScaleY(scale);
                card.setAlpha(1f - Math.min(0.55f, Math.abs(dist) * 0.55f));
                int cw = Math.round(cardW);
                // Measure only when the width actually changed;
                // measuring every animation frame caused lag.
                if (card.getMeasuredWidth() != cw
                        || card.getMeasuredHeight() == 0) {
                    card.measure(
                            MeasureSpec.makeMeasureSpec(cw,
                                    MeasureSpec.EXACTLY),
                            MeasureSpec.makeMeasureSpec(h,
                                    MeasureSpec.AT_MOST));
                }
                int ch = card.getMeasuredHeight();
                int left = Math.round(cx - cw / 2f);
                int top = (h - ch) / 2;
                card.layout(left, top, left + cw, top + ch);
            }
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            layoutCards();
        }

        private float interceptDownX, interceptDownY;

        @Override public boolean onInterceptTouchEvent(MotionEvent ev) {
            // Direction-aware: only steal the gesture once it is
            // clearly horizontal, so a vertical scroll (landscape /
            // small screen / large fonts, where the gate content
            // scrolls) starting on the cards still scrolls and
            // START stays reachable. Taps fall through to
            // onTouchEvent because the cards don't consume them.
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    interceptDownX = ev.getX();
                    interceptDownY = ev.getY();
                    return false;
                case MotionEvent.ACTION_MOVE: {
                    float dx = Math.abs(ev.getX() - interceptDownX);
                    float dy = Math.abs(ev.getY() - interceptDownY);
                    int slop = Ui.dp(getContext(), 10);
                    return dx > slop && dx > dy;
                }
                default:
                    return false;
            }
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (snap != null) snap.cancel();
                    downX = lastX = ev.getX();
                    downOffset = offset;
                    downMs = System.currentTimeMillis();
                    dragging = true;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!dragging) return true;
                    float dx = ev.getX() - downX;
                    if (Math.abs(dx) > Ui.dp(getContext(), 10)
                            && getParent() != null) {
                        // Clearly horizontal: keep the scrolling
                        // ancestor from stealing the card swipe.
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    float target = downOffset - dx / pageStep();
                    // Rubber-band at the edges.
                    if (target < 0) target *= 0.35f;
                    if (target > cards.length - 1) {
                        target = cards.length - 1
                                + (target - (cards.length - 1)) * 0.35f;
                    }
                    offset = target;
                    lastX = ev.getX();
                    layoutCards();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    dragging = false;
                    float totalDx = ev.getX() - downX;
                    long dt = Math.max(1, System.currentTimeMillis() - downMs);
                    float velocity = totalDx / dt; // px per ms
                    int targetPage;
                    if (Math.abs(totalDx) < Ui.dp(getContext(), 12) && dt < 300) {
                        // Tap: center the tapped card if it was a side card.
                        float tapPage = offset + (ev.getX() - getWidth() / 2f) / pageStep();
                        targetPage = Math.round(tapPage);
                    } else if (velocity < -0.45f) {
                        targetPage = (int) Math.floor(offset) + 1;
                    } else if (velocity > 0.45f) {
                        targetPage = (int) Math.ceil(offset) - 1;
                    } else {
                        targetPage = Math.round(offset);
                    }
                    goTo(targetPage, true);
                    return true;
                }
            }
            return true;
        }
    }

    // ==================================================================
    // Confetti burst. Fires once, calls back when done.
    // ==================================================================
    static final class ConfettiView extends View {
        private static final int[] COLORS = {
                Ui.PINK, Ui.AMBER, Ui.CYAN, Ui.GREEN, Ui.VIOLET,
                Color.WHITE, Color.parseColor("#F77737")};
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Random rnd = new Random();
        private float[] x, y, vx, vy, rot, vr, size;
        private int[] color;
        private long startMs;
        private Runnable onDone;
        private boolean fired;

        ConfettiView(Context c) { super(c); }

        void burst(Runnable onDone) {
            this.onDone = onDone;
            int n = 60;
            x = new float[n]; y = new float[n]; vx = new float[n];
            vy = new float[n]; rot = new float[n]; vr = new float[n];
            size = new float[n]; color = new int[n];
            for (int i = 0; i < n; i++) {
                x[i] = 0.5f;
                y[i] = 0.62f;
                double ang = -Math.PI / 2 + (rnd.nextFloat() - 0.5) * 1.9;
                float speed = 0.35f + rnd.nextFloat() * 0.75f;
                vx[i] = (float) Math.cos(ang) * speed;
                vy[i] = (float) Math.sin(ang) * speed;
                rot[i] = rnd.nextFloat() * 360;
                vr[i] = (rnd.nextFloat() - 0.5f) * 720;
                size[i] = 5 + rnd.nextFloat() * 8;
                color[i] = COLORS[rnd.nextInt(COLORS.length)];
            }
            startMs = System.currentTimeMillis();
            fired = true;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            if (!fired) return;
            float t = (System.currentTimeMillis() - startMs) / 1000f;
            int w = getWidth(), h = getHeight();
            float gravity = 0.85f;
            boolean anyVisible = false;
            for (int i = 0; i < x.length; i++) {
                float px = (x[i] + vx[i] * t) * w;
                float py = (y[i] + vy[i] * t + 0.5f * gravity * t * t) * h;
                if (py < h + 40) anyVisible = true;
                float alpha = t < 1.1f ? 255 : Math.max(0, 255 * (1.7f - t) / 0.6f);
                paint.setColor(Color.argb((int) alpha,
                        Color.red(color[i]), Color.green(color[i]),
                        Color.blue(color[i])));
                canvas.save();
                canvas.translate(px, py);
                canvas.rotate(rot[i] + vr[i] * t);
                float s = Ui.dp(getContext(), size[i]);
                canvas.drawRect(-s / 2, -s / 4, s / 2, s / 4, paint);
                canvas.restore();
            }
            if (t < 1.7f && anyVisible) {
                postInvalidateDelayed(33);
            } else {
                fired = false;
                if (onDone != null) onDone.run();
            }
        }
    }
}
