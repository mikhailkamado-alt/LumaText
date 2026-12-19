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

  public void onCreate(Bundle args) {
    super.onCreate(args);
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

  public void onStart() {
    Bundle out = new Bundle();
    int code = Activity.RESULT_OK;
    try {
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
          "read-only page 1",
          () ->
              paper() != null
                  && paper().getText().toString().startsWith("Начало")
                  && paper().length() < all.length()
                  && paper().getKeyListener() == null
                  && activity.hasWindowFocus());
      press("Скопировать всё");
      waitUntil("clipboard equals " + all.length() + " UTF-16 units", () -> clip(all));
      SystemClock.sleep(750);
      press("Следующая страница");
      waitUntil(
          "navigation to page 2",
          () -> paper().length() > 2000 && !paper().getText().toString().contains("Начало"));
      runOnMainSync(() -> paper().onTextContextMenuItem(android.R.id.selectAll));
      press("Скопировать весь текст");
      waitUntil("selection across pages", () -> find("Редактировать") != null && clip(all));
      press("Редактировать");
      waitUntil("typing enabled", () -> paper().getKeyListener() != null);
      String[] part = new String[1];
      runOnMainSync(
          () -> {
            part[0] = paper().getText().toString();
            paper().getText().insert(0, "#EDIT#");
          });
      press("Отменить правку");
      waitUntil("undo", () -> TextUtils.equals(paper().getText(), part[0]));
      press("Повторить правку");
      waitUntil("redo", () -> paper().getText().toString().startsWith("#EDIT#"));
      press("Скопировать всё");
      int idx = all.indexOf(part[0].substring(0, 100).replace("\n", "\r\n"));
      String modified = all.substring(0, idx) + "#EDIT#" + all.substring(idx);
      waitUntil("copy after edit keeps CRLF, beginning and end", () -> clip(modified));
      SystemClock.sleep(750);
      press("Режим чтения");
      press("Предыдущая страница");
      waitUntil("first page preserved", () -> paper().getText().toString().startsWith("Начало"));
      SystemClock.sleep(750);
      press("Следующая страница");
      waitUntil("edit preserved", () -> paper().getText().toString().startsWith("#EDIT#"));
      out.putString("stream", "\nAll scenarios passed\n");
    } catch (Throwable failure) {
      code = Activity.RESULT_CANCELED;
      out.putString("stream", "\n" + Log.getStackTraceString(failure));
    }
    finish(code, out);
  }
}
