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
  private final BackgroundColorSpan mark = new BackgroundColorSpan(0x865b75b4);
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

  Paper(MainActivity a) {
    super(a);
    host = a;
    setBackground(null);
    setHintTextColor(Glass.MUTED);
    setTextColor(0xffe6e7ea);
    setHighlightColor(0x806887c8);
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
    setVerticalScrollBarEnabled(true);
    setScrollBarStyle(SCROLLBARS_INSIDE_OVERLAY);
    setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
    setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
    setFilters(
        new InputFilter[] {
          (src, start, end, dest, lo, hi) -> {
            if (changing) return null;
            if (!host.editing || host.all || host.busy) return dest.subSequence(lo, hi);
            if (dest.length() - (hi - lo) + (end - start) > Book.MAX_EDIT) {
              host.toast(
                  "Фрагмент слишком длинный. Откройте текст через «Из буфера» на главном экране.");
              return dest.subSequence(lo, hi);
            }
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
            Change step = new Change(at, before, after);
            undo.addLast(step);
            redo.clear();
            cost += step.size();
            while (undo.size() > 200 || cost > 450000) cost -= undo.removeFirst().size();
            host.changed();
          }

          public void afterTextChanged(Editable s) {}
        });
    ink.setTextAlign(Paint.Align.RIGHT);
    ink.setColor(0xff797c84);
  }

  void style() {
    numbers = host.prefs.getBoolean("numbers", false);
    setTypeface(host.prefs.getBoolean("mono", false) ? Typeface.MONOSPACE : Typeface.DEFAULT);
    setTextSize(host.prefs.getInt("size", 17));
    ink.setTextSize(getTextSize() * .7f);
    setHorizontallyScrolling(!host.prefs.getBoolean("wrap", true));
    setHorizontalScrollBarEnabled(!host.prefs.getBoolean("wrap", true));
    margins();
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

  void load(String text, int line, int position) {
    changing = true;
    undo.clear();
    redo.clear();
    cost = 0;
    firstLine = line;
    margins();
    setText(text, BufferType.EDITABLE);
    setSelection(host.clamp(position, 0, length()));
    scrollTo(0, 0);
    changing = false;
    scrollAt(position);
  }

  int top() {
    Layout l = getLayout();
    return l == null ? 0 : l.getLineStart(l.getLineForVertical(Math.max(0, getScrollY())));
  }

  void scrollAt(int pos) {
    post(
        () -> {
          Layout l = getLayout();
          if (l == null) return;
          int k = host.clamp(pos, 0, length());
          int y = l.getLineTop(l.getLineForOffset(k)),
              end =
                  Math.max(
                      0,
                      l.getHeight() - getHeight() + getTotalPaddingTop() + getTotalPaddingBottom());
          scrollTo(0, Math.min(y, end));
          if (k != 0) bringPointIntoView(k);
        });
  }

  void highlight(int a, int z) {
    getText().removeSpan(mark);
    if (z > a && a >= 0 && a < length())
      getText().setSpan(mark, a, Math.min(z, length()), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
  }

  void step(boolean forward) {
    if (!host.editing || host.all || host.busy) return;
    ArrayDeque<Change> from = forward ? redo : undo;
    if (from.isEmpty()) {
      host.toast(forward ? "Нечего повторить" : "На этой странице пока нет правок");
      return;
    }
    Change c = from.removeLast();
    String before = forward ? c.pre : c.post, after = forward ? c.post : c.pre;
    if (c.at + before.length() > length()
        || !getText().subSequence(c.at, c.at + before.length()).toString().equals(before)) {
      undo.clear();
      redo.clear();
      cost = 0;
      return;
    }
    changing = true;
    BaseInputConnection.removeComposingSpans(getText());
    getText().replace(c.at, c.at + before.length(), after);
    setSelection(c.at + after.length());
    changing = false;
    if (forward) {
      undo.addLast(c);
      cost += c.size();
    } else {
      redo.addLast(c);
      cost -= c.size();
    }
    host.changed();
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
    if (id == android.R.id.copy
        && (host.all
            || Math.min(getSelectionStart(), getSelectionEnd()) == 0
                && Math.max(getSelectionStart(), getSelectionEnd()) == length())) {
      host.copyWhole();
      return true;
    }
    if (id == android.R.id.undo || id == android.R.id.redo) {
      step(id == android.R.id.redo);
      return true;
    }
    if (id == android.R.id.paste || id == android.R.id.pasteAsPlainText) {
      if (host.editing) host.pasteIntoPage();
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
