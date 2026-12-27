/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.morphe.extension.instagram.patches.navigation.glass;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;

import java.util.ArrayList;
import java.util.List;

import app.morphe.extension.crimera.TabHaptics;
import app.morphe.extension.instagram.utils.Pref;
import app.morphe.extension.shared.Logger;

/**
 * Turns Instagram's floating tab bar into liquid glass.
 * <p>
 * Instagram paints the floating bar with its own pill drawable. The glass is painted in place of that pill,
 * so the layout, the icons, the colours and the hiding of the bar all stay in Instagram's hands, and the
 * stock pill comes back by itself if the glass ever fails.
 */
@SuppressWarnings("unused")
public final class GlassNavigationBar
        implements View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener, Choreographer.FrameCallback {
    /** Seconds for a full change between light and dark glass. */
    private static final float SCHEME_SECONDS = 0.28f;
    /** Size of the bar while the page is scrolled down, and while a finger holds it. */
    private static final float SHRUNK_SCALE = 0.86f;
    private static final float HELD_SCALE = 1.03f;
    /** Stiffness of the capsule on its way to a tab, and while it is held by a finger. */
    private static final float GLIDE = 240f;
    private static final float FOLLOW = 2400f;
    /** Width of the pill: a share of the screen within limits, as on an iPhone. */
    private static final float PILL_SHARE = 0.78f;
    private static final float PILL_MIN_DP = 288f;
    private static final float PILL_MAX_DP = 340f;
    /** Instagram's own distance between the pill and the edge of the screen. */
    private static final float STOCK_SIDE_DP = 16f;
    /** Room below the bar for the lens and the shadow, where the system does not leave any. */
    private static final float BOTTOM_GAP_DP = 16f;
    /** How long the capsule waits on a tapped tab for Instagram to switch to it. */
    private static final long PENDING_MS = 700;

    /** Bars that are on screen now. */
    private static final List<GlassNavigationBar> ATTACHED = new ArrayList<>();

    private final ViewGroup bar;
    private final Window window;
    private final GlassRenderer renderer;
    private final Lens lens = new Lens();
    private final int touchSlop;

    private final GlassGeometry now = new GlassGeometry();
    private final GlassGeometry drawn = new GlassGeometry();

    // Positions are kept in the coordinates of the unscaled bar.
    private final Spring centre = new Spring(GLIDE, 0.80f, 0.3f);
    private final Spring width = new Spring(500f, 1f, 0.3f);
    private final Spring lift = new Spring(420f, 0.82f, 0.004f);
    private final Spring glow = new Spring(300f, 1f, 0.004f);
    private final Spring held = new Spring(380f, 0.85f, 0.002f);
    private final Spring shrink = new Spring(170f, 1f, 0.002f);
    private boolean ticking;
    private long lastFrameNanos;
    private boolean placed;
    private int placedWidth;
    /**
     * Speed of the capsule in dp per second, smoothed. The capsule is stretched by its speed, and the speed
     * of a finger is far too uneven to be used directly: the capsule would tremble.
     */
    private float speed;

    private final List<View> tabs = new ArrayList<>();
    private final RectF pill = new RectF();
    /** Distance between the pill and the first and last tab, known once Instagram has drawn its pill. */
    private float pillMargin = -1f;
    private float pillHeight;
    private boolean docked;

    private View shownTab;
    private View pendingTab;
    private long pendingUntil;
    private boolean pressed;
    private boolean dragging;
    private boolean liftUntilArrival;
    private long liftAtLeastUntil;
    private float downX;
    private float downY;
    private long downTime;
    private float fingerX;
    /** The tab the capsule was over last while dragging. */
    private View passedTab;

    private int scrolled;
    private boolean pageTouched;
    private float pageTouchY;
    private float pageDrag;

    private ViewTreeObserver observer;
    private float schemeTarget;
    private boolean failed;

    // ---------------------------------------------------------------------------------------------
    // Entry points
    // ---------------------------------------------------------------------------------------------

    /**
     * Instagram offers its floating bar from Android 15 on. The layout itself also works on older versions,
     * where the window ends above the system navigation bar. The lens needs Android 13.
     *
     * @param offered whether Instagram offers the floating bar on this version of Android.
     */
    public static boolean isFloatingBarSupported(boolean offered) {
        return offered || Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && Pref.liquidGlassNavigationBar();
    }

    /** Space that Instagram leaves below the floating pill: the height of the system navigation bar, or 0. */
    public static int bottomInset(Activity activity, int inset) {
        if (!Pref.liquidGlassNavigationBar()) return inset;
        return Math.max(inset, Math.round(BOTTOM_GAP_DP * activity.getResources().getDisplayMetrics().density));
    }

    /**
     * Makes the floating pill narrower. Instagram uses its distance from the side in three places: for the
     * pill, for the row of buttons and for the width of a button. All of them get the same extra space.
     *
     * @param space Instagram's value, or 0 where the bar is not floating.
     */
    public static int sideSpace(int space) {
        if (space <= 0 || !Pref.liquidGlassNavigationBar()) return space;
        DisplayMetrics screen = Resources.getSystem().getDisplayMetrics();
        float dp = screen.density;
        float pill = Math.max(PILL_MIN_DP * dp, Math.min(PILL_MAX_DP * dp, screen.widthPixels * PILL_SHARE));
        return space + Math.max(0, Math.round((screen.widthPixels - pill) / 2f - STOCK_SIDE_DP * dp));
    }

    /**
     * Start of the draw method of Instagram's floating pill.
     *
     * @param colour the colour Instagram gave the pill. The icons are always chosen to suit it.
     * @return true if the glass was drawn and the stock pill must not be drawn.
     */
    public static boolean drawPill(Drawable stockPill, Canvas canvas, int colour) {
        try {
            ViewGroup bar = barOf(stockPill);
            if (bar == null) return false;
            GlassNavigationBar glass = find(bar);
            if (glass == null) {
                glass = new GlassNavigationBar(bar);
                glass.start();
            }
            if (glass.failed) return false;
            glass.learnPill(stockPill.getBounds());
            glass.matchColour(colour);
            // The first frame has not been prepared yet.
            return glass.placed && glass.draw(canvas);
        } catch (Throwable t) {
            Logger.printException(() -> "Liquid glass: could not draw, keeping the stock bar", t);
            return false;
        }
    }

    /**
     * Start of dispatchTouchEvent of Instagram's activities.
     *
     * @return true if the touch belongs to the glass and Instagram must not see it.
     */
    public static boolean onActivityTouch(Activity activity, MotionEvent event) {
        for (int i = 0; i < ATTACHED.size(); i++) {
            GlassNavigationBar glass = ATTACHED.get(i);
            if (glass.failed || !glass.placed || glass.window != activity.getWindow()) continue;
            try {
                return glass.handleTouch(event);
            } catch (Throwable t) {
                glass.fail(t);
                return false;
            }
        }
        return false;
    }

    private static ViewGroup barOf(Drawable drawable) {
        Drawable.Callback callback = drawable.getCallback();
        // The pill sits inside an InsetDrawable, whose callback is the bar.
        for (int depth = 0; depth < 4 && callback instanceof Drawable; depth++) {
            callback = ((Drawable) callback).getCallback();
        }
        return callback instanceof ViewGroup ? (ViewGroup) callback : null;
    }

    private static GlassNavigationBar find(ViewGroup bar) {
        Drawable foreground = bar.getForeground();
        return foreground instanceof Lens ? ((Lens) foreground).owner() : null;
    }

    // ---------------------------------------------------------------------------------------------
    // Life cycle
    // ---------------------------------------------------------------------------------------------

    /** The lifted capsule. It is the foreground of the bar because it also covers the icons. */
    private final class Lens extends Drawable {
        boolean visible;

        GlassNavigationBar owner() {
            return GlassNavigationBar.this;
        }

        @Override
        public void draw(Canvas canvas) {
            if (failed || !visible) return;
            try {
                renderer.drawLens(canvas);
            } catch (Throwable t) {
                bar.post(() -> fail(t));
            }
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /**
     * Background of the bar while Instagram docks it, as it does under Reels. It keeps Instagram's colour,
     * including later changes to it, and adds the glass on top.
     */
    private final class DockedBackground extends ColorDrawable {
        DockedBackground(int color) {
            super(color);
        }

        @Override
        public void draw(Canvas canvas) {
            super.draw(canvas);
            if (!failed && docked && placed) GlassNavigationBar.this.draw(canvas);
        }
    }

    private GlassNavigationBar(ViewGroup bar) {
        this.bar = bar;
        Context context = bar.getContext();
        now.density = context.getResources().getDisplayMetrics().density;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        Activity activity = findActivity(bar);
        window = activity == null ? null : activity.getWindow();
        renderer = createRenderer();
    }

    private static GlassRenderer createRenderer() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                return new LensGlassRenderer();
            } catch (RuntimeException shaderRejected) {
                Logger.printException(() -> "Liquid glass: shader not supported, using a plain fill", shaderRejected);
            }
        }
        return new FlatGlassRenderer();
    }

    private static Activity findActivity(View view) {
        Context context = view.getContext();
        while (context instanceof android.content.ContextWrapper) {
            if (context instanceof Activity) return (Activity) context;
            context = ((android.content.ContextWrapper) context).getBaseContext();
        }
        return null;
    }

    private void start() {
        bar.setForeground(lens);
        bar.addOnAttachStateChangeListener(this);
        if (bar.isAttachedToWindow()) onViewAttachedToWindow(bar);
        bar.postInvalidateOnAnimation();
    }

    @Override
    public void onViewAttachedToWindow(View v) {
        if (failed || observer != null) return;
        observer = bar.getViewTreeObserver();
        observer.addOnPreDrawListener(this);
        ATTACHED.add(this);
    }

    @Override
    public void onViewDetachedFromWindow(View v) {
        if (observer != null && observer.isAlive()) observer.removeOnPreDrawListener(this);
        else bar.getViewTreeObserver().removeOnPreDrawListener(this);
        observer = null;
        ATTACHED.remove(this);
        stopTicking();
        pressed = dragging = false;
        placed = false;
    }

    /** Gives the stock look back. Runs at most once per bar. */
    private void fail(Throwable cause) {
        if (failed) return;
        failed = true;
        Logger.printException(() -> "Liquid glass: failed, showing the stock bar", cause);
        try {
            stopTicking();
            lens.visible = false;
            setBarScale(1f);
            bar.invalidate();
        } catch (Throwable t) {
            Logger.printException(() -> "Liquid glass: could not restore the stock bar", t);
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Layout: where things should be
    // ---------------------------------------------------------------------------------------------

    @Override
    public boolean onPreDraw() {
        if (failed || !bar.isShown() || bar.getWidth() == 0) return true;
        try {
            collectTabs();
            if (!findPill()) {
                placed = false;
                lens.visible = false;
                return true;
            }
            updateTargets();
            compose();
            boolean changed = !now.sameAs(drawn);
            if (changed) drawn.set(now);
            if (renderer.prepare(bar, now, changed)) bar.invalidate();
            int scroll = renderer.contentScroll();
            // A page that is one single view hides its scrolling. There the finger tells the direction.
            if (scroll == 0 && renderer.contentChanged()) scroll = Math.round(pageDrag);
            pageDrag = 0f;
            followScroll(scroll);
            if (lens.visible) renderer.prepareLens(bar, now);
        } catch (Throwable t) {
            fail(t);
        }
        return true;
    }

    /** Follows the buttons when the user or Instagram changes which tabs are shown. */
    private void collectTabs() {
        tabs.clear();
        for (int i = 0, n = bar.getChildCount(); i < n; i++) {
            View child = bar.getChildAt(i);
            if (child.getVisibility() == View.VISIBLE && child.getWidth() > 0) tabs.add(child);
        }
    }

    /** Bounds of the floating pill, reported by Instagram's own drawable. */
    private void learnPill(Rect bounds) {
        if (tabs.isEmpty() || bounds.isEmpty()) {
            if (!bounds.isEmpty()) pill.set(bounds);
            return;
        }
        pill.set(bounds);
        pillMargin = tabs.get(0).getLeft() - bounds.left;
        for (View tab : tabs) pillMargin = Math.min(pillMargin, tab.getLeft() - bounds.left);
        pillHeight = bounds.height();
    }

    /** @return false if the bar has its plain, full-width layout, which stays as it is. */
    private boolean findPill() {
        if (tabs.isEmpty()) return false;
        Drawable background = bar.getBackground();
        docked = background instanceof ColorDrawable;
        if (!docked) return !pill.isEmpty();

        // Docked at the place of the floating bar: same row of buttons, but without the pill.
        float left = Float.MAX_VALUE;
        float right = 0f;
        float centre = 0f;
        for (View tab : tabs) {
            left = Math.min(left, tab.getLeft());
            right = Math.max(right, tab.getRight());
            centre = (tab.getTop() + tab.getBottom()) / 2f;
        }
        if (pillHeight == 0f || pillMargin < 0f || left < pillMargin + 4f * now.density) return false;
        pill.set(left - pillMargin, centre - pillHeight / 2f, right + pillMargin, centre + pillHeight / 2f);
        if (!(background instanceof DockedBackground)) {
            bar.setBackground(new DockedBackground(((ColorDrawable) background).getColor()));
        }
        matchColour(((ColorDrawable) bar.getBackground()).getColor());
        return true;
    }

    private void updateTargets() {
        boolean animate = placed && placedWidth == bar.getWidth() && ValueAnimator.areAnimatorsEnabled();
        now.width = placedWidth = bar.getWidth();
        now.height = bar.getHeight();

        View selected = null;
        for (View tab : tabs) if (tab.isSelected()) selected = tab;
        if (pendingTab != null && (pendingTab == selected || SystemClock.uptimeMillis() > pendingUntil)) {
            pendingTab = null;
        }
        if (pendingTab != null) selected = pendingTab;
        if (selected != shownTab) {
            // Another page, maybe one that cannot scroll: give it the full bar.
            if (shownTab != null) expand();
            shownTab = selected;
        }

        // A finger that is held on another tab calls the lens there before anything is selected.
        View aim = pressed && !dragging ? tabAt(downX) : selected;
        if (dragging) {
            aimAtFinger();
        } else if (aim != null) {
            float extra = Math.max(0f, pillMargin - 4f * now.density);
            aimCapsule(aim.getLeft() - extra, aim.getRight() + extra, animate && now.capsuleAlpha > 0f, false);
        }
        float alpha = selected != null || pressed || dragging ? 1f : 0f;
        if (!animate) now.capsuleAlpha = alpha;
        else if (now.capsuleAlpha != alpha) wake();
        placed = true;
    }

    private void aimCapsule(float left, float right, boolean animate, boolean followsFinger) {
        float x = (left + right) / 2f;
        if (!animate) {
            centre.snap(x);
            width.snap(right - left);
            speed = 0f;
            return;
        }
        centre.tune(followsFinger ? FOLLOW : GLIDE, followsFinger ? 1f : 0.80f);
        if (centre.target == x && width.target == right - left) return;
        centre.target = x;
        width.target = right - left;
        wake();
    }

    /** Keeps the capsule under the finger, between the centres of the first and the last tab. */
    private void aimAtFinger() {
        float first = Float.MAX_VALUE;
        float last = 0f;
        float widest = 0f;
        for (View tab : tabs) {
            float middle = (tab.getLeft() + tab.getRight()) / 2f;
            first = Math.min(first, middle);
            last = Math.max(last, middle);
            widest = Math.max(widest, tab.getWidth());
        }
        float half = widest / 2f + Math.max(0f, pillMargin - 4f * now.density);
        float x = Math.max(first, Math.min(last, fingerX));
        aimCapsule(x - half, x + half, true, true);
    }

    // ---------------------------------------------------------------------------------------------
    // Frame: where things are right now
    // ---------------------------------------------------------------------------------------------

    /** Turns the current state of the springs into shapes, sizes and colours. */
    private void compose() {
        float dp = now.density;
        // A docked bar also carries Instagram's solid background, which has to keep its size.
        float scale = docked ? 1f
                : (1f - (1f - SHRUNK_SCALE) * shrink.value) * (1f + (HELD_SCALE - 1f) * held.value);
        setBarScale(scale);
        now.scale = scale;
        now.pill.set(pill);

        float raise = lift.value;
        float stretch = Math.min(12f, speed * 0.010f) * dp;
        float middle = pill.centerY();
        float halfHeight = pill.height() / 2f - 4f * dp - 0.16f * stretch + 9f * dp * raise;
        // The bar cannot draw outside of itself.
        halfHeight = Math.max(1f, Math.min(halfHeight, Math.min(middle, now.height - middle)));
        float halfWidth = Math.max(halfHeight * 0.6f, width.value / 2f + stretch / 2f + 5f * dp * raise);
        now.capsule.set(centre.value - halfWidth, middle - halfHeight, centre.value + halfWidth, middle + halfHeight);
        now.lift = raise;
        now.touchGlow = glow.value;

        lens.visible = raise > 0.004f && now.capsuleAlpha > 0f;
    }

    private void setBarScale(float scale) {
        if (bar.getScaleX() == scale) return;
        bar.setPivotX(pill.centerX());
        bar.setPivotY(pill.bottom);
        bar.setScaleX(scale);
        bar.setScaleY(scale);
    }

    private boolean draw(Canvas canvas) {
        try {
            renderer.draw(canvas, now);
            return true;
        } catch (Throwable t) {
            bar.post(() -> fail(t));
            return false;
        }
    }

    private void wake() {
        if (ticking || failed) return;
        ticking = true;
        lastFrameNanos = 0;
        Choreographer.getInstance().postFrameCallback(this);
    }

    private void stopTicking() {
        ticking = false;
        Choreographer.getInstance().removeFrameCallback(this);
    }

    @Override
    public void doFrame(long nanos) {
        if (!ticking || failed) return;
        try {
            // After a long pause the animation continues instead of jumping ahead.
            float seconds = lastFrameNanos == 0 ? 0.008f : Math.min(0.032f, (nanos - lastFrameNanos) / 1e9f);
            lastFrameNanos = nanos;
            boolean moving = animate(seconds);
            bar.invalidate();
            if (moving) Choreographer.getInstance().postFrameCallback(this);
            else ticking = false;
        } catch (Throwable t) {
            fail(t);
        }
    }

    /** @return true while anything still moves. */
    private boolean animate(float seconds) {
        long time = SystemClock.uptimeMillis();
        boolean enabled = ValueAnimator.areAnimatorsEnabled();
        if (liftUntilArrival) {
            float distance = Math.abs(centre.value - centre.target);
            if (distance < 10f * now.density && pendingTab == null) liftUntilArrival = false;
        }
        boolean raised = pressed || dragging || liftUntilArrival || time < liftAtLeastUntil;
        lift.target = raised && enabled ? 1f : 0f;
        held.target = pressed || dragging ? 1f : 0f;
        glow.target = pressed || dragging ? 1f : 0f;

        Spring[] springs = {centre, width, lift, glow, held, shrink};
        boolean moving = false;
        for (Spring spring : springs) {
            if (enabled) moving |= spring.step(seconds);
            else spring.snap(spring.target);
        }
        float wanted = Math.abs(centre.velocity) / now.density;
        speed += (wanted - speed) * (1f - (float) Math.exp(-seconds / 0.07f));
        if (speed < 2f && wanted == 0f) speed = 0f;
        moving |= speed != 0f;
        float capsuleTarget = shownTab != null || pressed || dragging ? 1f : 0f;
        moving |= now.capsuleAlpha != capsuleTarget || now.pillDark != schemeTarget;
        now.capsuleAlpha = approach(now.capsuleAlpha, capsuleTarget, seconds / 0.16f);
        now.pillDark = approach(now.pillDark, schemeTarget, seconds / SCHEME_SECONDS);
        // Timers that must be looked at again although nothing moves.
        return moving || liftUntilArrival || time < liftAtLeastUntil || pendingTab != null;
    }

    // ---------------------------------------------------------------------------------------------
    // Touch and scrolling
    // ---------------------------------------------------------------------------------------------

    private final int[] barOnScreen = new int[2];

    private boolean handleTouch(MotionEvent event) {
        int action = event.getActionMasked();
        bar.getLocationOnScreen(barOnScreen);
        float x = (event.getRawX() - barOnScreen[0]) / now.scale;
        float y = (event.getRawY() - barOnScreen[1]) / now.scale;

        if (action == MotionEvent.ACTION_DOWN) {
            dragging = false;
            pressed = bar.isShown() && bar.getAlpha() > 0.5f && pill.contains(x, y) && !isCovered(event);
        }
        if (!pressed && !dragging) {
            followFinger(event, action);
            return false;
        }

        switch (action) {
            case MotionEvent.ACTION_DOWN:
                pageTouched = false;
                downX = x;
                downY = y;
                downTime = event.getEventTime();
                liftUntilArrival = false;
                moveGlow(x, y);
                expand();
                return false;

            case MotionEvent.ACTION_MOVE:
                moveGlow(x, y);
                if (!dragging) {
                    float dx = Math.abs(x - downX);
                    float dy = Math.abs(y - downY);
                    if (dy > touchSlop && dy > dx) {
                        release();
                        return false;
                    }
                    if (dx <= touchSlop) return false;
                    startDragging(event);
                }
                fingerX = x;
                View under = tabAt(x);
                if (under != null && under != passedTab) {
                    passedTab = under;
                    TabHaptics.slide(bar.getContext());
                }
                aimAtFinger();
                return true;

            case MotionEvent.ACTION_UP:
                if (dragging) {
                    fingerX = x;
                    finishDragging();
                    release();
                    return true;
                }
                View tapped = tabAt(x);
                // A long press has its own action in Instagram, for example switching accounts.
                if (tapped != null && event.getEventTime() - downTime < ViewConfiguration.getLongPressTimeout()) {
                    TabHaptics.click(bar.getContext());
                    goTo(tapped);
                }
                // A quick tap still shows the lifted glass.
                liftAtLeastUntil = SystemClock.uptimeMillis() + 110;
                release();
                return false;

            case MotionEvent.ACTION_CANCEL:
                boolean wasDragging = dragging;
                release();
                return wasDragging;

            default:
                return dragging;
        }
    }

    /** Whether something Instagram shows above the bar, such as a sheet, gets this touch instead. */
    private boolean isCovered(MotionEvent event) {
        View below = bar;
        while (below.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) below.getParent();
            for (int i = parent.indexOfChild(below) + 1, n = parent.getChildCount(); i < n; i++) {
                if (takesTouch(parent.getChildAt(i), event)) return true;
            }
            below = parent;
        }
        return false;
    }

    /** Empty and transparent containers often lie above the bar, only a view that reacts counts. */
    private static boolean takesTouch(View view, MotionEvent event) {
        if (view.getVisibility() != View.VISIBLE || view.getAlpha() == 0f) return false;
        int[] position = new int[2];
        view.getLocationOnScreen(position);
        if (event.getRawX() < position[0] || event.getRawX() >= position[0] + view.getWidth()
                || event.getRawY() < position[1] || event.getRawY() >= position[1] + view.getHeight()) return false;
        if (view.isClickable() || view.isLongClickable()) return true;
        if (!(view instanceof ViewGroup)) return false;
        ViewGroup group = (ViewGroup) view;
        for (int i = 0, n = group.getChildCount(); i < n; i++) {
            if (takesTouch(group.getChildAt(i), event)) return true;
        }
        return false;
    }

    private void moveGlow(float x, float y) {
        now.touchX = x;
        now.touchY = y;
        wake();
    }

    private void startDragging(MotionEvent event) {
        dragging = true;
        passedTab = tabAt(downX);
        // From here on the finger moves the capsule, so the pressed tab must not click on release.
        MotionEvent cancel = MotionEvent.obtain(event);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        window.superDispatchTouchEvent(cancel);
        cancel.recycle();
    }

    private void finishDragging() {
        View nearest = tabAt(fingerX);
        if (nearest == null || nearest.isSelected()) return;
        TabHaptics.click(bar.getContext());
        goTo(nearest);
        // The normal click, posted like Android does it, so Instagram navigates in its usual way.
        nearest.post(nearest::performClick);
    }

    /** Sends the capsule ahead to a tab that is about to be selected. */
    private void goTo(View tab) {
        if (tab.isSelected()) return;
        pendingTab = tab;
        pendingUntil = SystemClock.uptimeMillis() + PENDING_MS;
        liftUntilArrival = true;
    }

    private void release() {
        pressed = dragging = false;
        wake();
    }

    private View tabAt(float x) {
        View nearest = null;
        float best = Float.MAX_VALUE;
        for (View tab : tabs) {
            float distance = Math.max(0f, Math.max(tab.getLeft() - x, x - tab.getRight()));
            if (distance < best) {
                best = distance;
                nearest = tab;
            }
        }
        return nearest;
    }

    private void expand() {
        scrolled = 0;
        if (shrink.target == 0f) return;
        shrink.target = 0f;
        wake();
    }

    private void followFinger(MotionEvent event, int action) {
        if (action == MotionEvent.ACTION_DOWN) {
            pageTouched = true;
            pageDrag = 0f;
        } else if (action == MotionEvent.ACTION_MOVE && event.getPointerCount() == 1) {
            if (pageTouched) pageDrag += event.getRawY() - pageTouchY;
        } else {
            pageTouched = false;
        }
        pageTouchY = event.getRawY();
    }

    private void followScroll(int delta) {
        if (delta == 0 || pressed || dragging || docked) return;
        scrolled = (delta < 0) == (scrolled < 0) ? scrolled + delta : delta;
        if (scrolled < -56 * now.density && shrink.target == 0f) {
            shrink.target = 1f;
            wake();
        } else if (scrolled > 28 * now.density) {
            expand();
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Colours
    // ---------------------------------------------------------------------------------------------

    /** Dark glass behind the light icons that Instagram puts on a dark bar, and the other way round. */
    private void matchColour(int colour) {
        schemeTarget = Color.luminance(colour) < 0.5f ? 1f : 0f;
        if (!placed) now.pillDark = schemeTarget;
        else if (schemeTarget != now.pillDark) wake();
    }

    private static float approach(float value, float target, float step) {
        return value < target ? Math.min(target, value + step) : Math.max(target, value - step);
    }
}
