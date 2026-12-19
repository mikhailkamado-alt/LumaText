package ru.lumatext.app;

import android.graphics.*;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;

/** The text field stays native. Its small overlapping windows share one scroll range. */
final class ScrollPane extends FrameLayout {
  private final MainActivity host;
  private final Paper text;
  private final OverScroller fling;
  private final int slop, minSpeed, maxSpeed;
  private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final RectF rect = new RectF();
  private VelocityTracker tracker;
  private float downX, downY, lastY, grab, fraction = -1;
  private boolean dragging, panning, scheduled, failed;
  private int lastFling, overflow;
  private long touched;
  private volatile int generation;
  private boolean pending;
  private int desired = -1;

  ScrollPane(MainActivity host, Paper field) {
    super(host);
    this.host = host;
    this.text = field;
    addView(field, new LayoutParams(-1, -1));
    fling = new OverScroller(host);
    ViewConfiguration cfg = ViewConfiguration.get(host);
    slop = cfg.getScaledTouchSlop();
    minSpeed = cfg.getScaledMinimumFlingVelocity();
    maxSpeed = cfg.getScaledMaximumFlingVelocity();
    setClipChildren(true);
  }

  private boolean live() {
    return host.pane == this && host.paper == text && !host.isDestroyed();
  }

  boolean scrolling() {
    return dragging || panning || desired >= 0 || !fling.isFinished();
  }

  private boolean complete() {
    return text.base == 0 && text.length() == text.total;
  }

  private boolean scrollable() {
    return text.total > 0 && (!complete() || text.maxY() > 0);
  }

  private boolean earlier() {
    return text.base > 0;
  }

  private boolean later() {
    return text.base + text.length() < text.total;
  }

  private final Runnable dim = () -> invalidate();

  private void wake() {
    touched = SystemClock.uptimeMillis();
    removeCallbacks(dim);
    postDelayed(dim, 1650);
    invalidate();
  }

  void cancel() {
    generation++;
    pending = false;
    desired = -1;
    fraction = -1;
    failed = false;
    overflow = 0;
    dragging = panning = false;
    fling.forceFinished(true);
    invalidate();
  }

  void moved() {
    wake();
    if (host.dirty && live() && !host.busy) {
      host.ui.removeCallbacks(host.autoDraft);
      host.ui.postDelayed(host.autoDraft, 1000);
    }
    if (!scheduled) {
      scheduled = true;
      postOnAnimation(
          () -> {
            scheduled = false;
            slide();
          });
    }
  }

  void ready() {
    if (!live()) return;
    if (overflow != 0) {
      int d = overflow;
      overflow = 0;
      pan(d);
    }
    if (!dragging && desired < 0) fraction = -1;
    moved();
  }

  private void slide() {
    if (!live() || host.busy || pending || text.restoring() || failed || text.getLayout() == null)
      return;
    if (desired >= 0) {
      request(desired, true);
      return;
    }
    if (dragging || text.hasSelection()) return;
    int pos = text.top(), end = text.visibleEnd(), len = text.length();
    int edge = Book.WINDOW / 5;
    boolean shortAbove = earlier() && (pos < edge || text.getScrollY() == 0);
    boolean shortBelow = later() && (len - end < edge || text.getScrollY() >= text.maxY());
    if (!shortAbove && !shortBelow && len <= Book.WINDOW * 2) return;
    if (len > Book.WINDOW * 2 && host.editing && text.hasFocus() && !scrolling()) return;
    int anchor = text.base + pos;
    int center = anchor + (end - pos) / 2;
    request(center, false);
  }

  // Scroll requests use the same serial executor as drafts, edits and copy. A change
  // of document, a keystroke or an explicit navigation invalidates the result.
  private void request(int target, boolean jump) {
    final int ticket = ++generation;
    final Book owner = host.book;
    final Book.Snapshot snapshot = host.pendingText();
    final int wrapStart = jump ? -1 : text.wrapStart(target - Book.WINDOW / 2);
    pending = true;
    host.worker.execute(
        () -> {
          try {
            if (ticket != generation) return;
            if (snapshot != null) snapshot.apply(owner);
            if (ticket != generation) return;
            Book.Window next = owner.window(target, wrapStart);
            host.ui.post(
                () -> {
                  if (!live() || host.book != owner || generation != ticket) return;
                  pending = false;
                  if (host.busy) return;
                  if (desired >= 0 && (!jump || target != desired)) {
                    slide();
                    return;
                  }
                  if (!jump && (text.hasSelection() || dragging)) return;
                  int anchor = jump ? target : text.absoluteTop(), dy = jump ? 0 : text.deltaY();
                  if (!jump && (anchor < next.base || anchor > next.base + next.text.length())) {
                    slide();
                    return;
                  }
                  if (jump) desired = -1;
                  if (!jump && next.base == text.base && next.text.length() == text.length())
                    return;
                  host.showWindow(next, anchor, dy, !jump);
                });
          } catch (Exception | OutOfMemoryError problem) {
            Exception error = problem instanceof OutOfMemoryError
                ? new java.io.IOException("Недостаточно памяти для чтения текста.")
                : (Exception) problem;
            host.ui.post(
                () -> {
                  if (!live() || generation != ticket) return;
                  cancel();
                  failed = true;
                  host.failure("Не удалось прочитать текст", error);
                });
          }
        });
  }

  private int inset() {
    return host.dp(6);
  }

  private float thumb() {
    if (!complete()) return Math.min(getHeight() / 3f, host.dp(38));
    return Math.min(
        getHeight() * .6f,
        Math.max(
            host.dp(38),
            getHeight() * (float) text.innerHeight() / (text.maxY() + text.innerHeight())));
  }

  private float track() {
    return Math.max(1, getHeight() - inset() * 2 - thumb());
  }

  private float ratio() {
    if (fraction >= 0) return fraction;
    if (complete()) return (float) text.getScrollY() / Math.max(1, text.maxY());
    if (!earlier() && text.getScrollY() == 0) return 0;
    if (!later() && text.getScrollY() >= text.maxY()) return 1;
    int span = Math.max(1, text.visibleEnd() - text.top());
    return Math.max(0, Math.min(1, text.absoluteTop() / (float) Math.max(1, text.total - span)));
  }

  @Override
  protected void dispatchDraw(Canvas c) {
    super.dispatchDraw(c);
    if (!scrollable() || getHeight() < host.dp(45)) return;
    long age = SystemClock.uptimeMillis() - touched;
    float alpha = dragging || age < 1650 ? 1f : host.motion() ? 1f - (age - 1650) / 190f : 0;
    if (alpha <= 0) return;
    if (alpha < 1) postInvalidateOnAnimation();
    float width = host.dp(dragging ? 7 : 3.5f),
        y = inset() + track() * ratio(),
        x = getWidth() - host.dp(4);
    paint.setColor(0xfff5f5f5);
    paint.setAlpha(Math.round((dragging ? 235 : 155) * alpha));
    rect.set(x - width, y, x, y + thumb());
    c.drawRoundRect(rect, width, width, paint);
    if (!dragging) return;
    float mid = y + thumb() / 2, right = x - host.dp(20), half = host.dp(16);
    rect.set(right - host.dp(61), mid - half, right, mid + half);
    paint.setColor(0xf1202020);
    c.drawRoundRect(rect, half, half, paint);
    paint.setColor(Color.WHITE);
    paint.setTextAlign(Paint.Align.CENTER);
    paint.setTextSize(host.dp(14));
    c.drawText(
        Math.round(ratio() * 100) + " %",
        rect.centerX(),
        mid - (paint.ascent() + paint.descent()) * .5f,
        paint);
  }

  private void seek(float y) {
    fraction =
        y <= inset()
            ? 0
            : y >= getHeight() - inset()
                ? 1
                : Math.max(0, Math.min(1, (y - grab - inset()) / track()));
    if (complete()) text.scrollTo(0, Math.round(text.maxY() * fraction));
    else {
      int span = Math.max(1, text.visibleEnd() - text.top());
      int next = fraction == 1 ? text.total : Math.round(fraction * Math.max(1, text.total - span));
      if (desired != next) {
        desired = next;
        moved();
      }
    }
    wake();
  }

  private void pan(int dy) {
    if (dy == 0 || text.getLayout() == null) return;
    int end = text.maxY(), proposed = text.getScrollY() + dy;
    if (text.restoring()) {
      overflow = host.clamp(overflow + dy, -getHeight(), getHeight());
      return;
    }
    int to = host.clamp(proposed, 0, end);
    text.scrollTo(text.getScrollX(), to);
    if (proposed != to) {
      if (proposed < 0 ? earlier() : later()) {
        overflow = host.clamp(overflow + proposed - to, -getHeight(), getHeight());
        moved();
      } else fling.forceFinished(true);
    }
  }

  private void recycle() {
    if (tracker != null) {
      tracker.recycle();
      tracker = null;
    }
  }

  @Override
  public boolean onInterceptTouchEvent(MotionEvent e) {
    if (host.busy || !live()) return false;
    float x = e.getX(), y = e.getY();
    switch (e.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        fling.forceFinished(true);
        recycle();
        failed = false;
        overflow = 0;
        panning = dragging = false;
        downX = x;
        downY = lastY = y;
        float center = inset() + track() * ratio() + thumb() / 2;
        boolean near = Math.abs(y - center) < Math.max(thumb() / 2, host.dp(24));
        if (scrollable() && x >= getWidth() - host.dp(near ? 34 : 14)) {
          cancel();
          dragging = true;
          grab = near ? y - center + thumb() / 2 : thumb() / 2;
          if (host.prefs.getBoolean("feedback", true))
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
          getParent().requestDisallowInterceptTouchEvent(true);
          return true;
        }
        tracker = VelocityTracker.obtain();
        tracker.addMovement(e);
        break;
      case MotionEvent.ACTION_MOVE:
        if (tracker != null) tracker.addMovement(e);
        if (e.getPointerCount() == 1
            && Math.abs(y - downY) > slop
            && Math.abs(y - downY) > Math.abs(x - downX)
            && (e.getEventTime() - e.getDownTime() < ViewConfiguration.getLongPressTimeout()
                || !text.hasSelection())) {
          panning = true;
          getParent().requestDisallowInterceptTouchEvent(true);
          pan(Math.round(lastY - y));
          lastY = y;
          return true;
        }
        break;
      case MotionEvent.ACTION_UP:
      case MotionEvent.ACTION_CANCEL:
        recycle();
        break;
    }
    return false;
  }

  @Override
  public boolean onTouchEvent(MotionEvent e) {
    int action = e.getActionMasked();
    if (dragging) {
      if (action != MotionEvent.ACTION_CANCEL) seek(e.getY());
      if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
        dragging = false;
        if (desired < 0 && !text.restoring()) fraction = -1;
        wake();
      }
      return true;
    }
    if (!panning) return false;
    if (tracker != null) tracker.addMovement(e);
    if (action == MotionEvent.ACTION_MOVE) {
      pan(Math.round(lastY - e.getY()));
      lastY = e.getY();
    }
    if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
      panning = false;
      if (tracker != null && action == MotionEvent.ACTION_UP) {
        tracker.computeCurrentVelocity(1000, maxSpeed);
        int v = -(int) tracker.getYVelocity();
        if (Math.abs(v) > minSpeed) {
          lastFling = 0;
          fling.fling(0, 0, 0, v, 0, 0, -10000000, 10000000);
          postInvalidateOnAnimation();
        }
      }
      recycle();
    }
    return true;
  }

  @Override
  public void computeScroll() {
    if (fling.computeScrollOffset()) {
      int pos = fling.getCurrY();
      pan(pos - lastFling);
      lastFling = pos;
      postInvalidateOnAnimation();
    }
  }

  @Override
  protected void onDetachedFromWindow() {
    cancel();
    recycle();
    removeCallbacks(dim);
    super.onDetachedFromWindow();
  }
}
