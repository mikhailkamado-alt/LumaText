package ru.lumatext.checks;

import android.app.*;
import android.content.*;
import android.os.*;
import android.text.TextUtils;
import android.util.Log;
import android.view.*;
import android.widget.*;
import java.util.concurrent.atomic.*;

/** Run only on a test emulator with no outstanding draft, same signing certificate. */
public final class Smoke extends Instrumentation {
  Activity activity;
  String mode;

  public void onCreate(Bundle args) {
    super.onCreate(args);
    mode = args == null ? "" : args.getString("mode", "");
    start();
  }

  interface Check {
    boolean ok();
  }

  void waitUntil(String name, Check check) throws Exception {
    long deadline = SystemClock.uptimeMillis() + 45000;
    while (SystemClock.uptimeMillis() < deadline) {
      AtomicBoolean pass = new AtomicBoolean();
      runOnMainSync(() -> pass.set(check.ok()));
      if (pass.get()) {
        Bundle msg = new Bundle();
        msg.putString("stream", "\nOK " + name);
        sendStatus(0, msg);
        Log.i("TextCheck", name);
        return;
      }
      SystemClock.sleep(500);
    }
    throw new AssertionError("Timeout " + name);
  }

  View find(View v, String what) {
    if (!v.isShown()) return null;
    if (what.equals("paper") && v instanceof EditText) return v;
    if (what.equals(String.valueOf(v.getContentDescription()))) return v;
    if (v instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) v;
      for (int i = 0; i < group.getChildCount(); i++) {
        View out = find(group.getChildAt(i), what);
        if (out != null) return out;
      }
    }
    return null;
  }

  View find(String what) {
    return find(activity.getWindow().getDecorView(), what);
  }

  EditText paper() {
    return (EditText) find("paper");
  }

  void press(String title) throws Exception {
    waitUntil("control " + title, () -> find(title) != null);
    runOnMainSync(() -> find(title).performClick());
  }

  boolean clip(String expected) {
    ClipboardManager cb = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
    ClipData c = cb.getPrimaryClip();
    return c != null
        && c.getItemCount() > 0
        && TextUtils.equals(expected, c.getItemAt(0).getText());
  }

  String body() {
    return paper().getText().toString();
  }

  int top() {
    EditText p = paper();
    return p.getLayout().getLineStart(p.getLayout().getLineForVertical(p.getScrollY()));
  }

  String visible() {
    String s = body();
    int offset = Math.min(top(), s.length());
    return s.substring(offset, Math.min(s.length(), offset + 120));
  }

  void finger(View v, long t, int delay, int event, float x, float y) {
    MotionEvent e = MotionEvent.obtain(t, t + delay, event, x, y, 0);
    v.dispatchTouchEvent(e);
    e.recycle();
  }

  void scrub(float fraction) throws Exception {
    runOnMainSync(
        () -> {
          View pane = (View) paper().getParent();
          float x = pane.getWidth() - 3, y = pane.getHeight() * fraction;
          long t = SystemClock.uptimeMillis();
          finger(pane, t, 0, MotionEvent.ACTION_DOWN, x, pane.getHeight() * .24f);
          finger(pane, t, 90, MotionEvent.ACTION_MOVE, x, pane.getHeight() * .7f);
          finger(pane, t, 160, MotionEvent.ACTION_MOVE, x, y);
          finger(pane, t, 230, MotionEvent.ACTION_UP, x, y);
        });
  }

  void verifyCopy(String label, String expected) throws Exception {
    runOnMainSync(
        () ->
            ((ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE))
                .setPrimaryClip(ClipData.newPlainText("test", "old")));
    press("Скопировать всё");
    waitUntil(
        "full clipboard " + label + " (" + expected.length() + " UTF-16 units)",
        () -> clip(expected));
    SystemClock.sleep(650);
  }

  private void large() throws Exception {
    Context ctx = getTargetContext();
    java.io.File dir = new java.io.File(ctx.getCacheDir(), "outgoing");
    dir.mkdirs();
    String key = java.util.UUID.randomUUID().toString() + ".txt";
    java.io.File file = new java.io.File(dir, key);
    try {
      try (java.io.OutputStream dest =
          new java.io.BufferedOutputStream(new java.io.FileOutputStream(file))) {
        byte[] row = new byte[64];
        java.util.Arrays.fill(row, (byte) 'x');
        row[63] = 10;
        for (int i = 0; i < 8000; i++) {
          byte[] number = Integer.toString(10000 + i).getBytes("US-ASCII");
          System.arraycopy(number, 0, row, 0, 5);
          dest.write(row);
        }
      }
      android.net.Uri uri =
          new android.net.Uri.Builder()
              .scheme("content")
              .authority(ctx.getPackageName() + ".export")
              .appendPath(key)
              .appendPath("500KB.txt")
              .build();
      Intent view =
          new Intent(Intent.ACTION_VIEW)
              .setClassName(ctx, "ru.lumatext.app.MainActivity")
              .setDataAndType(uri, "text/plain")
              .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
      activity = startActivitySync(view);
      waitUntil(
          "real file 500 KiB opened",
          () -> paper() != null && body().startsWith("10000") && activity.hasWindowFocus());
      scrub(.5f);
      waitUntil("thumb near row 4000", () -> body().contains("14000xx"));
      scrub(1);
      waitUntil(
          "last row 7999 on screen",
          () -> body().contains("17999xx") && !paper().canScrollVertically(1));
      runOnMainSync(
          () ->
              ((ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE))
                  .setPrimaryClip(ClipData.newPlainText("test", "old-value")));
      press("Скопировать всё");
      waitUntil(
          "copy fallback dialog, previous clipboard intact",
          () -> !activity.hasWindowFocus() && clip("old-value"));
      UiAutomation automation = getUiAutomation();
      long end = SystemClock.uptimeMillis() + 20000;
      do {
        android.view.accessibility.AccessibilityNodeInfo node = automation.getRootInActiveWindow();
        if (node != null
            && !node.findAccessibilityNodeInfosByText("Копировать по частям").isEmpty()
            && !node.findAccessibilityNodeInfosByText("Поделиться файлом").isEmpty()) return;
        SystemClock.sleep(300);
      } while (SystemClock.uptimeMillis() < end);
      throw new AssertionError("Missing large-file choices");
    } finally {
      file.delete();
    }
  }

  public void onStart() {
    Bundle out = new Bundle();
    int code = Activity.RESULT_OK;
    try {
      if ("large".equals(mode)) {
        large();
        out.putString(
            "stream", "\nOK file sharing and chunk options available\nAll scenarios passed\n");
        finish(code, out);
        return;
      }
      StringBuilder b = new StringBuilder("Начало документа 🌍\r\n");
      for (int n = 0; n < 2400; n++) b.append("Line ").append(n).append(" /\r\n");
      final String all = b.append("Конец документа 🌃").toString();
      Context context = getTargetContext();
      Intent open =
          new Intent(Intent.ACTION_SEND)
              .setClassName(context, "ru.lumatext.app.MainActivity")
              .setType("text/plain")
              .putExtra(Intent.EXTRA_TEXT, all)
              .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
      activity = startActivitySync(open);
      waitUntil(
          "read-only, bounded text window, no paging controls",
          () ->
              paper() != null
                  && body().startsWith("Начало")
                  && paper().length() < all.length() - 3000
                  && paper().getKeyListener() == null
                  && activity.hasWindowFocus()
                  && find("Следующая страница") == null
                  && find("Выделить всё") == null);
      verifyCopy("start", all);

      runOnMainSync(
          () -> {
            View p = (View) paper().getParent();
            float x = p.getWidth() / 2f, y = p.getHeight() * .8f;
            long t = SystemClock.uptimeMillis();
            finger(p, t, 0, MotionEvent.ACTION_DOWN, x, y);
            finger(p, t, 80, MotionEvent.ACTION_MOVE, x, y - 100);
            finger(p, t, 160, MotionEvent.ACTION_MOVE, x, y - 205);
            finger(p, t, 180, MotionEvent.ACTION_UP, x, y - 205);
          });
      waitUntil("vertical swipe moves text", () -> paper().getScrollY() > 50);
      SystemClock.sleep(1100);
      String[] anchor = new String[1];
      runOnMainSync(
          () -> {
            EditText p = paper();
            int at = p.getLayout().getLineForOffset(p.length() - 1500);
            p.scrollTo(0, p.getLayout().getLineTop(at) + 2);
            anchor[0] = visible();
          });
      waitUntil(
          "scroll across window keeps first visible line",
          () -> !body().startsWith("Начало") && visible().equals(anchor[0]));
      scrub(.5f);
      waitUntil("thumb near midpoint", () -> visible().matches("(?s).*Line 1[12][0-9][0-9] /.*"));
      verifyCopy("middle", all);
      scrub(1);
      waitUntil(
          "thumb at end, last line visible",
          () -> body().endsWith("Конец документа 🌃") && !paper().canScrollVertically(1));
      verifyCopy("end", all);
      runOnMainSync(() -> paper().onTextContextMenuItem(android.R.id.selectAll));
      waitUntil("native select all", () -> find("Снять выделение") != null);
      verifyCopy("select all at end", all);
      waitUntil("return to reading", () -> find("Редактировать") != null);
      press("Редактировать");
      waitUntil("typing enabled", () -> paper().getKeyListener() != null);
      runOnMainSync(() -> paper().getText().append("#END#"));
      waitUntil("insert at end", () -> body().endsWith("#END#"));
      scrub(.5f);
      waitUntil(
          "move to middle in edit mode",
          () ->
              body().contains("Line 1200 /")
                  && !body().endsWith("#END#")
                  && !body().startsWith("Начало"));
      runOnMainSync(() -> paper().getText().insert(body().indexOf("Line 1200 /"), "#MID#"));
      waitUntil("middle edit", () -> body().contains("#MID#Line"));
      scrub(0);
      waitUntil("thumb at start", () -> body().startsWith("Начало") && paper().getScrollY() == 0);
      runOnMainSync(() -> paper().getText().insert(0, "#BEGIN#"));
      waitUntil("start edit", () -> body().startsWith("#BEGIN#"));
      press("Отменить правку");
      waitUntil("undo first edit", () -> body().startsWith("Начало"));
      press("Отменить правку");
      waitUntil(
          "undo across windows", () -> !body().contains("#MID#") && body().contains("Line 1200 /"));
      scrub(0);
      waitUntil("first row before distant undo", () -> body().startsWith("Начало"));
      press("Отменить правку");
      waitUntil("undo outside loaded range", () -> body().endsWith("Конец документа 🌃"));
      press("Повторить правку");
      waitUntil("redo last edit", () -> body().endsWith("#END#"));
      press("Повторить правку");
      waitUntil("redo middle edit", () -> body().contains("#MID#Line"));
      press("Повторить правку");
      waitUntil("redo across windows", () -> body().startsWith("#BEGIN#"));
      String modified = "#BEGIN#" + all.replace("Line 1200 /", "#MID#Line 1200 /") + "#END#";
      verifyCopy("all three unsaved edits including CRLF and emoji", modified);
      press("Режим чтения");
      scrub(1);
      waitUntil("edit at end retained", () -> body().endsWith("#END#"));
      SystemClock.sleep(2200);
      out.putString("stream", "\nAll scenarios passed\n");
    } catch (Throwable failure) {
      code = Activity.RESULT_CANCELED;
      out.putString("stream", "\n" + Log.getStackTraceString(failure));
    }
    finish(code, out);
  }
}
