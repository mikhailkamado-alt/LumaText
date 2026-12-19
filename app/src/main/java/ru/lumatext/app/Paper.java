package ru.lumatext.app;

import android.graphics.*;
import android.text.*;
import android.text.method.*;
import android.text.style.*;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.util.ArrayDeque;
import java.util.Arrays;

final class Paper extends EditText {
  final MainActivity host;
  private final Paint ink = new Paint(1);
  private final KeyListener typing;
  private final BackgroundColorSpan mark = new BackgroundColorSpan(0x80808080);
  private boolean changing, numbers;
  private int firstLine = 1;
  private int[] breaks;
  private final ArrayDeque<Change> undo = new ArrayDeque<>(), redo = new ArrayDeque<>();
  private int cost;

  static class Change {
    int at;
    String pre, post;

    Change(int at, String pre, String post) {
      this.at = at;
      this.pre = pre;
      this.post = post;
    }

    int size() {
      return pre.length() + post.length();
    }
  }

  // Layout.BREAK_STRATEGY_SIMPLE is the API-23 equivalent of the newer LineBreaker constant.
  @android.annotation.SuppressLint("WrongConstant")
  Paper(MainActivity a) {
    super(a);
    host = a;
    setBackground(null);
    setHintTextColor(Glass.MUTED);
    setTextColor(0xfff5f5f5);
    setHighlightColor(0x80a0a0a0);
    setGravity(Gravity.TOP | Gravity.START);
    setInputType(
        InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
    typing = getKeyListener();
    setSaveEnabled(false);
    setFreezesText(false);
    setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO);
    setLineSpacing(0, 1.22f);
    setVerticalScrollBarEnabled(false);
    setOverScrollMode(OVER_SCROLL_NEVER);
    setScrollBarStyle(SCROLLBARS_INSIDE_OVERLAY);
    setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
    setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
    setFilters(
        new InputFilter[] {
          (src, start, end, dest, lo, hi) -> {
            if (changing) return null;
            if (!host.editing || host.all || host.busy) return dest.subSequence(lo, hi);
            if (dest.length() - (hi - lo) + (end - start) > Book.MAX_EDIT
                || total - (hi - lo) + (end - start) > Book.LIMIT + Book.MAX_EDIT) {
              host.toast(
                  "Фрагмент слишком длинный. Откройте текст через «Из буфера» на главном экране.");
              return dest.subSequence(lo, hi);
            }
            for (int i = start; i < end; i++)
              if (src.charAt(i) == '\r') return Book.normal(src.subSequence(start, end).toString());
            return null;
          }
        });
    addTextChangedListener(
        new TextWatcher() {
          String before;

          public void beforeTextChanged(CharSequence s, int at, int len, int count) {
            if (!changing) before = s.subSequence(at, at + len).toString();
          }

          public void onTextChanged(CharSequence s, int at, int removed, int added) {
            breaks = null;
            if (changing) return;
            String after = s.subSequence(at, at + added).toString();
            if (before == null || after.equals(before)) return;
            int a = Book.offset(original, at), z = Book.offset(original, at + removed);
            String exact = after.replace("\n", host.book.eol);
            record(new Change(base + at, original.substring(a, z), exact));
            original.replace(a, z, exact);
            total += added - removed;
            host.changed();
          }

          public void afterTextChanged(Editable s) {}
        });
    ink.setTextAlign(Paint.Align.RIGHT);
    ink.setColor(0xff707070);
  }

  private boolean styled, styledMono, styledHorizontal;
  private int styledSize;

  void style() {
    boolean nextNumbers = host.prefs.getBoolean("numbers", false);
    boolean mono = host.prefs.getBoolean("mono", false);
    int size = host.clamp(host.prefs.getInt("size", 17), 12, 32);
    boolean horizontal = !forceWrap && !host.prefs.getBoolean("wrap", true);
    if (styled && nextNumbers == numbers && mono == styledMono && size == styledSize
        && horizontal == styledHorizontal) return;
    styled = true;
    styledMono = mono;
    styledSize = size;
    styledHorizontal = horizontal;
    numbers = nextNumbers;
    int anchor = top(), offset = deltaY(), x = getScrollX();
    setTypeface(mono ? Typeface.MONOSPACE : Typeface.DEFAULT);
    setTextSize(size);
    ink.setTextSize(getTextSize() * .7f);
    setHorizontallyScrolling(!forceWrap && !host.prefs.getBoolean("wrap", true));
    setHorizontalScrollBarEnabled(!forceWrap && !host.prefs.getBoolean("wrap", true));
    margins();
    if (getLayout() != null && length() > 0) position(anchor, offset, horizontal ? x : 0);
  }

  private void margins() {
    int width = host.dp(18);
    if (numbers)
      width +=
          Math.round(ink.measureText(String.valueOf(Math.max(100, host.book.lines)))) + host.dp(6);
    setPadding(width, host.dp(14), host.dp(18), host.dp(28));
  }

  void mode() {
    changing = true;
    boolean write = host.editing && !host.all;
    int pos = Math.max(0, getSelectionEnd()), sx = getScrollX(), sy = getScrollY();
    if (write) {
      setTextIsSelectable(false);
      setKeyListener(typing);
    } else {
      setKeyListener(null);
      setTextIsSelectable(true);
    }
    setMovementMethod(ArrowKeyMovementMethod.getInstance());
    setFocusable(true);
    setFocusableInTouchMode(true);
    setLongClickable(true);
    setClickable(true);
    setShowSoftInputOnFocus(write);
    setCursorVisible(write);
    setHint(write ? "Начните писать…" : "Файл пуст");
    setSelection(Math.min(pos, length()));
    scrollTo(sx, sy);
    changing = false;
  }

  int base, total;
  private StringBuilder original = new StringBuilder();
  private boolean forceWrap;
  private int restoring;

  Book.Snapshot snapshot() {
    return new Book.Snapshot(base, total, length(), original.toString());
  }

  private void record(Change change) {
    undo.addLast(change);
    redo.clear();
    cost += change.size();
    while (undo.size() > 200 || cost > 1000000) cost -= undo.removeFirst().size();
  }

  void clearHistory() {
    undo.clear();
    redo.clear();
    cost = 0;
  }

  // Keep the UTF-16 offset and exact EOLs with the change, independent of the current view.
  void insertLarge(int a, int z, String text) {
    String old = original.substring(Book.offset(original, a), Book.offset(original, z));
    Change delta = new Change(base + a, old, text.replace("\n", host.book.eol));
    external(delta, true, () -> record(delta));
  }

  void external(Change c, boolean forward, Runnable done) {
    String before = forward ? c.pre : c.post, after = forward ? c.post : c.pre;
    int end = c.at + Book.normal(before).length(), target = c.at + Book.normal(after).length();
    host.job(
        "Правка",
        () -> {
          Book b = host.book;
          if (!b.range(c.at, end).equals(before))
            throw new java.io.IOException("Положение правки изменилось.");
          b.splice(c.at, end, after);
          return b.window(target);
        },
        w -> {
          done.run();
          host.changed();
          host.showWindow(w, target, 0, false);
        });
  }

  void step(boolean forward) {
    if (!host.editing || host.all || host.busy) return;
    ArrayDeque<Change> from = forward ? redo : undo;
    if (from.isEmpty()) {
      host.toast(forward ? "Нечего повторить" : "Пока нет правок");
      return;
    }
    Change c = from.peekLast();
    String before = Book.normal(forward ? c.pre : c.post), afterRaw = forward ? c.post : c.pre;
    String after = Book.normal(afterRaw);
    int at = c.at - base, end = at + before.length();
    Runnable done =
        () -> {
          from.removeLast();
          if (forward) {
            undo.addLast(c);
            cost += c.size();
          } else {
            redo.addLast(c);
            cost -= c.size();
          }
        };
    if (at < 0 || end > length() || length() - before.length() + after.length() > Book.MAX_EDIT) {
      external(c, forward, done);
      return;
    }
    if (!getText().subSequence(at, end).toString().equals(before)) {
      host.toast("Положение правки изменилось");
      return;
    }
    changing = true;
    BaseInputConnection.removeComposingSpans(getText());
    original.replace(Book.offset(original, at), Book.offset(original, end), afterRaw);
    total += after.length() - before.length();
    getText().replace(at, end, after);
    setSelection(at + after.length());
    changing = false;
    done.run();
    host.changed();
    bringPointIntoView(at + after.length());
  }

  void load(Book.Window w, int anchor, int dy, boolean preserve) {
    int a = base + getSelectionStart(),
        z = base + getSelectionEnd(),
        x = preserve ? getScrollX() : 0;
    changing = true;
    base = w.base;
    total = w.total;
    firstLine = w.line;
    original = new StringBuilder(w.raw);
    forceWrap = w.partial;
    setHorizontallyScrolling(!forceWrap && !host.prefs.getBoolean("wrap", true));
    setHorizontalScrollBarEnabled(!forceWrap && !host.prefs.getBoolean("wrap", true));
    margins();
    setHint(host.editing ? "Начните писать…" : "Файл пуст");
    BaseInputConnection.removeComposingSpans(getText());
    setText(w.text, BufferType.EDITABLE);
    int local = host.clamp(anchor - base, 0, length());
    if (preserve && Math.min(a, z) >= base && Math.max(a, z) <= base + length())
      setSelection(a - base, z - base);
    else setSelection(local);
    changing = false;
    position(local, dy, x);
    if (host.editing && hasFocus()) {
      InputMethodManager im =
          (InputMethodManager) host.getSystemService(MainActivity.INPUT_METHOD_SERVICE);
      if (im != null) im.restartInput(this);
    }
  }

  int top() {
    Layout l = getLayout();
    return l == null ? 0 : l.getLineStart(l.getLineForVertical(Math.max(0, getScrollY())));
  }

  int absoluteTop() {
    return base + top();
  }

  int visibleEnd() {
    Layout l = getLayout();
    return l == null ? 0 : l.getLineEnd(l.getLineForVertical(getScrollY() + innerHeight()));
  }

  int innerHeight() {
    return Math.max(1, getHeight() - getTotalPaddingTop() - getTotalPaddingBottom());
  }

  int maxY() {
    Layout l = getLayout();
    return l == null ? 0 : Math.max(0, l.getHeight() - innerHeight());
  }

  int deltaY() {
    Layout l = getLayout();
    return l == null
        ? 0
        : getScrollY() - l.getLineTop(l.getLineForVertical(Math.max(0, getScrollY())));
  }

  int wrapStart(int absolute) {
    Layout l = getLayout();
    int index = absolute - base;
    if (l == null || index < 0 || index >= length()) return -1;
    return base + l.getLineStart(l.getLineForOffset(index));
  }

  boolean restoring() {
    return restoring != 0;
  }

  private int serial;

  void position(int local, int dy, int x) {
    final int ticket = restoring = ++serial;
    getViewTreeObserver()
        .addOnPreDrawListener(
            new ViewTreeObserver.OnPreDrawListener() {
              public boolean onPreDraw() {
                getViewTreeObserver().removeOnPreDrawListener(this);
                if (ticket != restoring || host.paper != Paper.this) return true;
                Layout l = getLayout();
                if (l != null) {
                  int line = l.getLineForOffset(host.clamp(local, 0, length()));
                  int y = host.clamp(l.getLineTop(line) + dy, 0, maxY());
                  scrollTo(x, y);
                }
                restoring = 0;
                host.pane.ready();
                return true;
              }
            });
    invalidate();
  }

  @Override
  public boolean bringPointIntoView(int offset) {
    if (changing
        || restoring != 0
        || host != null && (!host.editing || host.pane != null && host.pane.scrolling()))
      return false;
    return super.bringPointIntoView(offset);
  }

  @Override
  protected void onScrollChanged(int x, int y, int oldX, int oldY) {
    super.onScrollChanged(x, y, oldX, oldY);
    if (!changing && restoring == 0 && host != null && host.paper == this && host.pane != null)
      host.pane.moved();
  }

  void highlight(int a, int z) {
    getText().removeSpan(mark);
    if (z > a && z > 0 && a < length())
      getText()
          .setSpan(mark, Math.max(0, a), Math.min(z, length()), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
  }

  @Override
  public boolean onTouchEvent(MotionEvent e) {
    if (e.getActionMasked() == MotionEvent.ACTION_DOWN && host.all) host.cancelAll();
    return super.onTouchEvent(e);
  }

  @Override
  public boolean onTextContextMenuItem(int id) {
    if (id == android.R.id.selectAll) {
      host.selectWhole();
      return true;
    }
    if (id == android.R.id.copy && host.all) {
      host.copyWhole();
      return true;
    }
    if (id == android.R.id.undo || id == android.R.id.redo) {
      step(id == android.R.id.redo);
      return true;
    }
    if (id == android.R.id.paste || id == android.R.id.pasteAsPlainText) {
      if (host.editing) host.pasteText();
      return true;
    }
    if (id == android.R.id.cut && (!host.editing || host.all)) return true;
    return super.onTextContextMenuItem(id);
  }

  @Override
  public boolean onKeyShortcut(int key, KeyEvent e) {
    if (e.isCtrlPressed())
      switch (key) {
        case KeyEvent.KEYCODE_A:
          host.selectWhole();
          return true;
        case KeyEvent.KEYCODE_C:
          if (host.all) {
            host.copyWhole();
            return true;
          }
          break;
        case KeyEvent.KEYCODE_Z:
          step(e.isShiftPressed());
          return true;
        case KeyEvent.KEYCODE_Y:
          step(true);
          return true;
        case KeyEvent.KEYCODE_S:
          host.save(false);
          return true;
        case KeyEvent.KEYCODE_F:
          host.findBar(true);
          return true;
      }
    return super.onKeyShortcut(key, e);
  }

  @Override
  protected void onDraw(Canvas c) {
    super.onDraw(c);
    Layout l = getLayout();
    if (!numbers || l == null || getScrollX() != 0) return;
    int top = l.getLineForVertical(getScrollY()),
        last = l.getLineForVertical(getScrollY() + getHeight());
    Editable s = getText();
    if (breaks == null) {
      int[] tmp = new int[s.length() + 1];
      int n = 1;
      for (int i = 0; i < s.length(); i++) if (s.charAt(i) == '\n') tmp[n++] = i + 1;
      breaks = Arrays.copyOf(tmp, n);
    }
    for (int i = top; i <= last; i++) {
      int idx = Arrays.binarySearch(breaks, l.getLineStart(i));
      if (idx >= 0)
        c.drawText(
            Integer.toString(firstLine + idx),
            getPaddingLeft() - host.dp(14),
            getTotalPaddingTop() + l.getLineBaseline(i),
            ink);
    }
  }
}
