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
import android.graphics.Rect;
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
 * Pure canvas, no libraries. Background: cached gradient bitmap
 * plus cheap vsync motion (orbs, rising motifs, finger glow).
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
        private final Paint shapePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Random rnd = new Random(42);
        private final float[] px, py, pr, ps; // floating motif spots
        private Bitmap cached;
        private Bitmap glowSprite;
        private int cachedW, cachedH;
        private float touchX = -1, touchY = -1;
        private long startNs;
        private boolean running;
        // Precomputed once: no dp() / allocation in the draw loop.
        private final float density;
        private final float strokePx;
        private final RectF dst = new RectF();
        private final Path triPath = new Path();

        AnimatedBackground(Context c, Ui.Theme theme) {
            super(c);
            this.theme = theme;
            setLayerType(LAYER_TYPE_HARDWARE, null);
            density = c.getResources().getDisplayMetrics().density;
            strokePx = 2f * density;
            int n = 14;
            px = new float[n]; py = new float[n];
            pr = new float[n]; ps = new float[n];
            for (int i = 0; i < n; i++) {
                px[i] = rnd.nextFloat();
                py[i] = rnd.nextFloat();
                pr[i] = (7 + rnd.nextFloat() * 26) * density;
                ps[i] = 0.008f + rnd.nextFloat() * 0.02f; // rise /sec
            }
        }

        void setTouch(float x, float y) { touchX = x; touchY = y; }
        void clearTouch() { touchX = touchY = -1; }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            startNs = System.nanoTime();
            running = true;
            postInvalidateOnAnimation();
        }

        @Override protected void onDetachedFromWindow() {
            running = false;
            if (cached != null) { cached.recycle(); cached = null; }
            if (glowSprite != null) {
                glowSprite.recycle(); glowSprite = null;
            }
            cachedW = cachedH = 0;
            super.onDetachedFromWindow();
        }

        @Override protected void onSizeChanged(int w, int h,
                                               int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            if (w > 0 && h > 0 && (w != cachedW || h != cachedH)) {
                cachedW = w; cachedH = h;
                renderCache(w, h);
            }
        }

        private void renderCache(int w, int h) {
            // Quarter-resolution gradient: it is a soft wash, the
            // upscale is invisible, and the texture upload / fill
            // cost per frame drops 4x vs half-resolution.
            int bw = Math.max(1, w / 4), bh = Math.max(1, h / 4);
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
            paint.setShader(null);
            if (cached != null) cached.recycle();
            cached = bmp;
            // One radial-glow sprite, tinted per orb at draw time
            // via paint alpha/color filter-free alpha only: no
            // RadialGradient allocation per orb per frame.
            if (glowSprite == null) {
                int gs = 128;
                glowSprite = Bitmap.createBitmap(gs, gs,
                        Bitmap.Config.ARGB_8888);
                Canvas gc = new Canvas(glowSprite);
                Paint gp = new Paint(Paint.ANTI_ALIAS_FLAG);
                gp.setShader(new RadialGradient(gs / 2f, gs / 2f,
                        gs / 2f,
                        Color.argb(110, 255, 255, 255),
                        Color.argb(0, 255, 255, 255),
                        Shader.TileMode.CLAMP));
                gc.drawCircle(gs / 2f, gs / 2f, gs / 2f, gp);
            }
        }

        // Rich motion, cheap frames: cached gradient (translated
        // a few px, never re-scaled), 3 glow sprites, 14 rising
        // rings/triangles, finger glow. Zero allocation, zero
        // dp() calls, hardware layer, vsync-driven. The scan
        // thread work that used to starve this loop is cut in
        // GateService (targeted lookups + leaner snapshots).
        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (w == 0 || h == 0) return;
            if (cached == null || w != cachedW || h != cachedH) {
                cachedW = w; cachedH = h;
                renderCache(w, h);
            }
            float t = (System.nanoTime() - startNs) / 1_000_000_000f;
            float driftX = (float) Math.sin(t * 0.22) * 10f * density;
            float driftY = (float) Math.cos(t * 0.17) * 8f * density;
            float pad = 14f * density;
            dst.set(-pad + driftX, -pad + driftY,
                    w + pad + driftX, h + pad + driftY);
            canvas.drawBitmap(cached, null, dst, paint);

            // Moving glow orbs (pre-rendered sprite).
            if (glowSprite != null) {
                for (int i = 0; i < 3; i++) {
                    float gx = w * (0.22f + 0.28f * i
                            + 0.10f * (float) Math.sin(t * 0.35 + i * 2.1));
                    float gy = h * (0.20f + 0.28f * i
                            + 0.08f * (float) Math.cos(t * 0.28 + i * 1.7));
                    float gr = w * (0.30f + 0.07f * i);
                    dst.set(gx - gr, gy - gr, gx + gr, gy + gr);
                    canvas.drawBitmap(glowSprite, null, dst, paint);
                }
            }

            // Rising rings / play triangles with soft pulse.
            shapePaint.setStyle(Paint.Style.STROKE);
            shapePaint.setStrokeWidth(strokePx);
            for (int i = 0; i < px.length; i++) {
                float fy = py[i] - (t * ps[i]) % 1.15f;
                if (fy < -0.08f) fy += 1.15f;
                float cxp = (px[i]
                        + 0.015f * (float) Math.sin(t * 0.6 + i)) * w;
                float cyp = fy * h;
                float r = pr[i]
                        * (1f + 0.12f * (float) Math.sin(t * 1.3 + i * 1.9));
                int alpha = 34 + (int) (26
                        * (0.5f + 0.5f * Math.sin(t * 1.1 + i * 2.3)));
                shapePaint.setColor(Color.argb(alpha, 255, 255, 255));
                if (theme.playMotifs) {
                    triPath.reset();
                    triPath.moveTo(cxp - r * 0.6f, cyp - r);
                    triPath.lineTo(cxp - r * 0.6f, cyp + r);
                    triPath.lineTo(cxp + r, cyp);
                    triPath.close();
                    canvas.drawPath(triPath, shapePaint);
                } else {
                    canvas.drawCircle(cxp, cyp, r, shapePaint);
                }
            }

            // Finger glow (same sprite).
            if (touchX >= 0 && glowSprite != null) {
                float gr = 130f * density;
                dst.set(touchX - gr, touchY - gr,
                        touchX + gr, touchY + gr);
                canvas.drawBitmap(glowSprite, null, dst, paint);
            }
            if (running && isShown()) postInvalidateOnAnimation();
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
