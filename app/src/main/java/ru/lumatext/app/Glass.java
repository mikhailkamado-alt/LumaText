package ru.lumatext.app;

import static android.view.ViewGroup.LayoutParams.*;

import android.animation.ValueAnimator;
import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.text.TextUtils;
import android.view.*;
import android.view.animation.PathInterpolator;
import android.widget.*;

abstract class Glass extends Activity {
  static final int W = MATCH_PARENT,
      H = WRAP_CONTENT,
      WHITE = 0xfff6f7fa,
      SILVER = 0xffb3b5bd,
      MUTED = 0xff93959e,
      ROW = 0xff151618,
      DARK = 0xff0c0d0f,
      CUT = 0x22ffffff;
  static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
  static final PathInterpolator CURVE = new PathInterpolator(.18f, .76f, .19f, 1);
  SharedPreferences prefs;

  int dp(float v) {
    return Math.round(v * getResources().getDisplayMetrics().density);
  }

  int clamp(int n, int a, int b) {
    return Math.max(a, Math.min(n, b));
  }

  boolean motion() {
    return prefs.getBoolean("motion", true) && ValueAnimator.areAnimatorsEnabled();
  }

  void appear(View v) {
    if (!motion()) return;
    v.setAlpha(.2f);
    v.setTranslationY(dp(10));
    v.animate().alpha(1).translationY(0).setDuration(220).setInterpolator(CURVE).start();
  }

  void pad(View v, int x, int y) {
    v.setPadding(dp(x), dp(y), dp(x), dp(y));
  }

  LinearLayout group(int orientation) {
    LinearLayout l = new LinearLayout(this);
    l.setOrientation(orientation);
    l.setGravity(Gravity.CENTER_VERTICAL);
    l.setBaselineAligned(false);
    return l;
  }

  LinearLayout col() {
    return group(LinearLayout.VERTICAL);
  }

  LinearLayout row() {
    return group(LinearLayout.HORIZONTAL);
  }

  <T extends View> T add(LinearLayout p, T v, int w, int h, float weight) {
    p.addView(v, new LinearLayout.LayoutParams(w < 0 ? w : dp(w), h < 0 ? h : dp(h), weight));
    return v;
  }

  <T extends View> T add(LinearLayout p, T v, int w, int h) {
    return add(p, v, w, h, 0);
  }

  <T extends View> T add(LinearLayout p, T v) {
    return add(p, v, W, H);
  }

  void gap(LinearLayout p, int size) {
    add(p, new Space(this), size, size);
  }

  TextView label(CharSequence t, float size, int color, boolean bold) {
    TextView v = new TextView(this);
    v.setText(t);
    v.setTextSize(size);
    v.setTextColor(color);
    v.setIncludeFontPadding(false);
    v.setGravity(Gravity.CENTER_VERTICAL);
    if (bold) v.setTypeface(MEDIUM);
    return v;
  }

  TextView one(CharSequence t, float size, int color, boolean bold) {
    TextView v = label(t, size, color, bold);
    v.setSingleLine(true);
    v.setEllipsize(TextUtils.TruncateAt.END);
    return v;
  }

  GradientDrawable solid(int color, int r, int border) {
    GradientDrawable g = new GradientDrawable();
    g.setColor(color);
    g.setCornerRadius(dp(r));
    if (border != 0) g.setStroke(Math.max(1, dp(.65f)), border);
    return g;
  }

  Drawable glass(int radius, boolean light) {
    GradientDrawable g =
        new GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            light
                ? new int[] {0xffffffff, 0xffeeeeef, 0xffd5d6da}
                : new int[] {0xf428292e, 0xe9141518, 0xea1a1b1e});
    g.setCornerRadius(dp(radius));
    g.setStroke(Math.max(1, dp(.65f)), light ? 0x99ffffff : 0x30ffffff);
    return g;
  }

  void touch(View v, Drawable bg, int radius, boolean light, Runnable action) {
    v.setBackground(
        new RippleDrawable(
            ColorStateList.valueOf(light ? 0x28000000 : 0x27ffffff), bg, solid(-1, radius, 0)));
    v.setFocusable(true);
    v.setOnClickListener(
        view -> {
          if (prefs.getBoolean("feedback", true))
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
          action.run();
        });
    v.setOnTouchListener(
        (view, e) -> {
          int a = e.getActionMasked();
          if (motion() && (a == 0 || a == 1 || a == 3)) {
            float k = a == 0 ? (view.getWidth() > dp(95) ? .976f : .91f) : 1;
            view.animate()
                .scaleX(k)
                .scaleY(k)
                .setDuration(a == 0 ? 95 : 175)
                .setInterpolator(CURVE)
                .start();
          }
          return false;
        });
  }

  View icon(String key, int size, int tint) {
    return new Icon(this, key, size, tint);
  }

  View circle(String key, String hint, boolean bg, Runnable onClick) {
    View v = icon(key, 22, WHITE);
    v.setContentDescription(hint);
    touch(v, bg ? glass(30, false) : null, 30, false, onClick);
    return v;
  }

  LinearLayout action(String key, String title, boolean light, Runnable onClick) {
    LinearLayout l = row();
    l.setGravity(Gravity.CENTER);
    l.setContentDescription(title);
    int color = light ? DARK : WHITE;
    if (key != null) {
      add(l, icon(key, 21, color), 24, 24);
      gap(l, 8);
    }
    TextView t = one(title, 15, color, true);
    t.setGravity(Gravity.CENTER);
    t.setAutoSizeTextTypeUniformWithConfiguration(11, 15, 1, 2);
    add(l, t, H, 28);
    pad(l, 9, 0);
    touch(l, glass(30, light), 30, light, onClick);
    return l;
  }

  void line(LinearLayout l) {
    View v = new View(this);
    v.setBackgroundColor(CUT);
    l.addView(v, new LinearLayout.LayoutParams(W, 1));
  }

  final class Sheet {
    final Dialog dialog = new Dialog(Glass.this, android.R.style.Theme_Material_Dialog_NoActionBar);
    final LinearLayout list = col();
    final View close;

    Sheet(String title) {
      dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
      ScrollView scroll = new ScrollView(Glass.this);
      scroll.setVerticalScrollBarEnabled(false);
      scroll.addView(list, new FrameLayout.LayoutParams(W, H));
      list.setPadding(dp(13), dp(10), dp(13), dp(22));
      list.setBackground(glass(27, false));
      FrameLayout box = new FrameLayout(Glass.this);
      box.setPadding(dp(10), dp(12), dp(10), dp(10));
      box.addView(scroll, new FrameLayout.LayoutParams(W, H));
      dialog.setContentView(box);
      Window w = dialog.getWindow();
      w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
      w.setDimAmount(.64f);
      w.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
      w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
      dialog.setCanceledOnTouchOutside(true);
      LinearLayout head = add(list, row(), W, 55);
      gap(head, 9);
      add(head, one(title, 20, WHITE, true), 0, 42, 1);
      close = add(head, circle("close", "Закрыть", false, this::dismiss), 44, 44);
    }

    void dismiss() {
      dialog.dismiss();
    }

    void note(String msg) {
      TextView t = label(msg, 15, SILVER, false);
      pad(t, 10, 9);
      t.setLineSpacing(dp(2), 1);
      add(list, t);
    }

    void option(String symbol, String title, Runnable run) {
      item(symbol, title, null, run);
    }

    void item(String symbol, String title, String desc, Runnable run) {
      LinearLayout l = add(list, row());
      pad(l, 10, 12);
      l.setMinimumHeight(dp(52));
      add(l, icon(symbol, 22, WHITE), 25, 25);
      gap(l, 14);
      LinearLayout text = add(l, col(), 0, H, 1);
      add(text, label(title, 16, WHITE, false));
      if (desc != null) {
        gap(text, 3);
        add(text, label(desc, 13, SILVER, false));
      }
      touch(
          l,
          null,
          16,
          false,
          () -> {
            dismiss();
            run.run();
          });
    }

    void toggle(String title, boolean state, CompoundButton.OnCheckedChangeListener listener) {
      LinearLayout l = add(list, row());
      pad(l, 10, 8);
      l.setMinimumHeight(dp(50));
      add(l, label(title, 15, WHITE, false), 0, H, 1);
      Switch sw = add(l, new Switch(Glass.this), H, H);
      sw.setContentDescription(title);
      sw.setChecked(state);
      sw.setOnCheckedChangeListener(listener);
      l.setOnClickListener(v -> sw.toggle());
    }

    void show() {
      if (isFinishing() || isDestroyed()) return;
      dialog.show();
      dialog
          .getWindow()
          .setLayout(Math.min(getResources().getDisplayMetrics().widthPixels, dp(540)), H);
      appear(list);
    }
  }

  void notice(String t, String msg) {
    Sheet s = new Sheet(t);
    s.note(msg);
    gap(s.list, 10);
    add(s.list, action(null, "Понятно", true, s::dismiss), W, 48);
    s.show();
  }

  void toast(String msg) {
    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
  }

  static final class Icon extends View {
    final Paint p = new Paint(1);
    final Path path = new Path();
    final float dim;

    Icon(Context c, String key, int size, int tint) {
      super(c);
      dim = size * c.getResources().getDisplayMetrics().density;
      p.setStyle(Paint.Style.STROKE);
      p.setColor(tint);
      p.setStrokeWidth(1.75f);
      p.setStrokeCap(Paint.Cap.ROUND);
      p.setStrokeJoin(Paint.Join.ROUND);
      switch (key) {
        case "open":
          stroke(2, 18, 2, 6, 3.5f, 4.5f, 9, 4.5f, 11.5f, 7, 19, 7, 20.5f, 8.5f, 20.5f, 10);
          stroke(2, 19, 5, 10, 22, 10, 19, 19.5f, 2, 19.5f);
          break;
        case "plus":
          stroke(5, 12, 19, 12);
          stroke(12, 5, 12, 19);
          break;
        case "paste":
          rect(8, 2, 16, 6, 1.7f);
          stroke(8, 4, 5, 4, 4, 5, 4, 20, 5, 21, 19, 21, 20, 20, 20, 5, 19, 4, 16, 4);
          stroke(8, 11, 16, 11);
          stroke(8, 15, 13, 15);
          break;
        case "recent":
          path.addArc(3, 3, 21, 21, 210, 298);
          stroke(3, 3.5f, 3, 9, 8.5f, 9);
          stroke(12, 7, 12, 12, 15.5f, 14);
          break;
        case "settings":
          stroke(3, 7, 6, 7);
          stroke(12, 7, 21, 7);
          stroke(3, 17, 12, 17);
          stroke(18, 17, 21, 17);
          ring(9, 7, 2.7f);
          ring(15, 17, 2.7f);
          break;
        case "copy":
          rect(8, 8, 21, 21, 3);
          stroke(4.7f, 15.5f, 3, 14, 3, 5, 5, 3, 14, 3, 15.5f, 4.7f);
          break;
        case "select":
          stroke(3, 8, 3, 4, 4, 3, 8, 3);
          stroke(16, 3, 20, 3, 21, 4, 21, 8);
          stroke(3, 16, 3, 20, 4, 21, 8, 21);
          stroke(16, 21, 20, 21, 21, 20, 21, 16);
          stroke(8, 10, 8, 8, 16, 8, 16, 10);
          stroke(12, 8, 12, 16);
          stroke(10, 16, 14, 16);
          break;
        case "back":
          stroke(19.5f, 12, 4, 12);
          stroke(11, 5, 4, 12, 11, 19);
          break;
        case "next":
          stroke(9, 5, 16, 12, 9, 19);
          break;
        case "prev":
          stroke(15, 5, 8, 12, 15, 19);
          break;
        case "up":
          stroke(6, 15, 12, 9, 18, 15);
          break;
        case "down":
          stroke(6, 9, 12, 15, 18, 9);
          break;
        case "find":
          ring(10.5f, 10.5f, 7.3f);
          stroke(16, 16, 21, 21);
          break;
        case "more":
          p.setStyle(Paint.Style.FILL);
          for (int x = 5; x < 22; x += 7) ring(x, 12, 1.65f);
          break;
        case "close":
          stroke(5.5f, 5.5f, 18.5f, 18.5f);
          stroke(5.5f, 18.5f, 18.5f, 5.5f);
          break;
        case "edit":
          stroke(4, 15.5f, 16.3f, 3.2f, 18, 3, 21, 6, 20.8f, 7.7f, 8.5f, 20, 3, 21, 4, 15.5f);
          stroke(14, 5.5f, 18.5f, 10);
          break;
        case "save":
          stroke(4, 4, 16, 4, 20, 8, 20, 20, 4, 20, 4, 4);
          stroke(8, 20, 8, 13, 16, 13, 16, 20);
          stroke(8, 4, 8, 9, 15, 9, 15, 4);
          break;
        case "check":
          stroke(4, 12, 9, 17, 20, 6);
          break;
        case "share":
          ring(18, 5, 3);
          ring(18, 19, 3);
          ring(5, 12, 3);
          stroke(8, 10.7f, 15, 6.5f);
          stroke(8, 13.3f, 15, 17.5f);
          break;
        case "undo":
        case "redo":
          stroke(9, 5, 3, 10, 9, 15);
          path.moveTo(3, 10);
          path.cubicTo(16, 9, 19, 11, 21, 18);
          if (key.equals("redo")) {
            Matrix m = new Matrix();
            m.setScale(-1, 1, 12, 12);
            path.transform(m);
          }
          break;
        case "trash":
          stroke(3, 6, 21, 6);
          stroke(9, 6, 9, 3, 15, 3, 15, 6);
          stroke(5, 6, 6, 21, 18, 21, 19, 6);
          stroke(10, 10, 10, 17);
          stroke(14, 10, 14, 17);
          break;
        case "info":
          ring(12, 12, 9);
          stroke(11, 11, 12, 11, 12, 16);
          stroke(12, 7, 12, 7.2f);
          break;
        case "lines":
          stroke(3, 6, 21, 6);
          stroke(3, 12, 21, 12);
          stroke(3, 18, 14, 18);
          break;
        case "type":
          stroke(3, 18, 8.5f, 5, 14, 18);
          stroke(5, 14, 12, 14);
          stroke(14, 10, 22, 10);
          stroke(18, 10, 18, 18);
          break;
        case "replace":
          stroke(3, 8, 19, 8, 15, 4);
          stroke(21, 16, 5, 16, 9, 20);
          break;
        default:
          stroke(5, 3, 14, 3, 19, 8, 19, 21, 5, 21, 5, 3);
          stroke(14, 3, 14, 8, 19, 8);
          stroke(9, 12, 15, 12);
          stroke(9, 16, 13, 16);
      }
    }

    void stroke(float... xy) {
      path.moveTo(xy[0], xy[1]);
      for (int i = 2; i < xy.length; i += 2) path.lineTo(xy[i], xy[i + 1]);
    }

    void rect(float l, float t, float r, float b, float radius) {
      path.addRoundRect(l, t, r, b, radius, radius, Path.Direction.CW);
    }

    void ring(float x, float y, float r) {
      path.addCircle(x, y, r, Path.Direction.CW);
    }

    protected void onDraw(Canvas c) {
      c.translate((getWidth() - dim) / 2f, (getHeight() - dim) / 2f);
      c.scale(dim / 24f, dim / 24f);
      c.drawPath(path, p);
    }
  }

  static final class Cover extends View {
    final Paint p = new Paint(1);
    final Path path = new Path();
    final Shader aura =
        new RadialGradient(
            170,
            103,
            159,
            new int[] {0xff484b51, 0xff1a1c21, 0x0009090a},
            new float[] {0, .58f, 1},
            Shader.TileMode.CLAMP);
    final Shader front =
        new LinearGradient(
            110,
            25,
            205,
            158,
            new int[] {0xff666970, 0xff323338, 0xff1a1b1d, 0xff303135},
            new float[] {0, .33f, .78f, 1},
            Shader.TileMode.CLAMP);
    final Shader edge =
        new LinearGradient(
            135,
            22,
            177,
            150,
            new int[] {0xffffffff, 0x40ffffff, 0x86ffffff},
            null,
            Shader.TileMode.CLAMP);
    final Shader foil =
        new LinearGradient(
            155,
            57,
            195,
            112,
            new int[] {0xffffffff, 0xffe6e7ea, 0xff9fa1a7},
            null,
            Shader.TileMode.CLAMP);
    final Shader under =
        new LinearGradient(
            137,
            19,
            160,
            156,
            new int[] {0xff85888e, 0xff37393d, 0xff131418},
            null,
            Shader.TileMode.CLAMP);
    final Typeface face = Typeface.create("serif", Typeface.NORMAL);

    Cover(Context c) {
      super(c);
      setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void paper(Canvas c, int tilt, int dx, int dy, Shader bg, boolean main) {
      c.save();
      c.translate(dx, dy);
      c.rotate(tilt, 170, 98);
      p.setStyle(Paint.Style.FILL);
      p.setShader(null);
      p.setColor(0x41000000);
      c.drawRoundRect(121, 33, 224, 164, 14, 14, p);
      p.setShader(bg);
      p.setAlpha(255);
      c.drawRoundRect(119, 28, 221, 158, 13, 13, p);
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(1.1f);
      p.setShader(edge);
      p.setAlpha(main ? 245 : 135);
      c.drawRoundRect(119, 28, 221, 158, 13, 13, p);
      p.setShader(null);
      p.setStyle(Paint.Style.FILL);
      if (main) {
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(face);
        p.setTextSize(51);
        p.setShader(foil);
        p.setAlpha(255);
        c.drawText("Aa", 169, 101, p);
        p.setShader(null);
        p.setColor(0x9fe5e6ed);
        c.drawRoundRect(139, 118, 199, 121, 2, 2, p);
        p.setColor(0x61e5e6ed);
        c.drawRoundRect(139, 129, 181, 132, 2, 2, p);
      }
      c.restore();
    }

    protected void onDraw(Canvas c) {
      float scale = Math.min(getWidth() / 320f, getHeight() / 195f);
      c.translate(getWidth() / 2f - 170 * scale, getHeight() / 2f - 97 * scale);
      c.scale(scale, scale);
      p.setStyle(Paint.Style.FILL);
      p.setShader(aura);
      p.setAlpha(255);
      c.drawRect(-120, -60, 460, 260, p);
      p.setShader(null);
      p.setStyle(Paint.Style.STROKE);
      p.setStrokeWidth(.7f);
      c.save();
      c.rotate(-13, 170, 102);
      for (int i = 0; i < 4; i++) {
        p.setColor((38 - i * 7) << 24 | 0xffffff);
        c.drawOval(26 - i * 28, 62 - i * 14, 314 + i * 28, 142 + i * 14, p);
      }
      c.restore();
      paper(c, -16, -24, 5, under, false);
      paper(c, 14, 23, 4, under, false);
      paper(c, -3, 0, -1, front, true);
      p.setColor(0xfff6f7fa);
      star(c, 69, 66, 5);
      star(c, 271, 124, 3.7f);
      p.setColor(0x99ffffff);
      star(c, 255, 42, 2.5f);
      c.drawCircle(45, 133, 1.4f, p);
      c.drawCircle(289, 80, 1.3f, p);
    }

    void star(Canvas c, float x, float y, float s) {
      path.rewind();
      path.moveTo(x - s, y);
      path.quadTo(x, y, x, y - s * 1.35f);
      path.quadTo(x, y, x + s, y);
      path.quadTo(x, y, x, y + s * 1.35f);
      path.quadTo(x, y, x - s, y);
      c.drawPath(path, p);
    }
  }
}
