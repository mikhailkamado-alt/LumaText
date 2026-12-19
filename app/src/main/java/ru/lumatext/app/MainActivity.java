package ru.lumatext.app;

import static android.content.Intent.*;

import android.content.*;
import android.content.ClipboardManager;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.text.style.*;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public final class MainActivity extends Glass {
  static final int PICK = 20, SAVE = 21;
  final ExecutorService worker = Executors.newSingleThreadExecutor();
  final Handler ui = new Handler(Looper.getMainLooper());
  Vault vault;
  Book book, previous;
  String title;
  Uri uri;
  boolean editing, all, busy;
  boolean dirty, pageChanged, searching, canCancel, utfSave, failedDraft;
  int page, previousPage, hit = -1, copyAt, chunk;
  String previousText = "", lastQuery = "";
  boolean matchCase;
  FrameLayout root, content, cover;
  LinearLayout editView, strip, pager, find, partsRow;
  TextView name, sub, progress, status, partLabel, matchStatus;
  SeekBar seek;
  EditText query;
  Paper paper;
  volatile boolean cancelled;
  Runnable afterSave;
  Intent incoming;
  ClipboardManager clipboard;
  JSONArray recent;
  final Runnable autoDraft = this::quickDraft;

  @Override
  public void onCreate(Bundle state) {
    super.onCreate(state);
    prefs = getSharedPreferences("options", MODE_PRIVATE);
    vault = new Vault(this);
    clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
    try {
      recent = new JSONArray(prefs.getString("recent", "[]"));
    } catch (Exception e) {
      recent = new JSONArray();
    }
    root = new FrameLayout(this);
    root.setBackgroundColor(Color.BLACK);
    if (Build.VERSION.SDK_INT >= 30) {
      getWindow().setDecorFitsSystemWindows(false);
      root.setOnApplyWindowInsetsListener(
          (v, insets) -> {
            android.graphics.Insets a =
                insets.getInsets(
                    WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout()
                        | WindowInsets.Type.ime());
            v.setPadding(a.left, a.top, a.right, a.bottom);
            return insets;
          });
    }
    content = new FrameLayout(this);
    root.addView(content, new FrameLayout.LayoutParams(W, W));
    cover = new FrameLayout(this);
    cover.setClickable(true);
    cover.setVisibility(View.GONE);
    cover.setBackgroundColor(0x94000000);
    LinearLayout box = col();
    box.setGravity(Gravity.CENTER);
    box.setBackground(glass(27, false));
    pad(box, 26, 22);
    add(box, new ProgressBar(this), 34, 34);
    gap(box, 14);
    progress = add(box, label("", 15, WHITE, true), H, H);
    cover.addView(box, new FrameLayout.LayoutParams(H, H, Gravity.CENTER));
    root.addView(cover, new FrameLayout.LayoutParams(W, W));
    setContentView(root);
    home();
    if (vault.exists()) recoverDialog();
    else {
      worker.execute(() -> vault.tidy(null));
      receive(getIntent());
    }
  }

  void recoverDialog() {
    Sheet s = new Sheet("Остался черновик");
    s.dialog.setCancelable(false);
    s.close.setVisibility(View.GONE);
    s.note("В прошлый раз документ остался несохранённым. Можно продолжить с места остановки.");
    s.option(
        "edit",
        "Продолжить работу",
        () -> job("Восстановление", vault::restore, open -> display(open, true, true)));
    s.option(
        "trash",
        "Удалить черновик",
        () -> {
          worker.execute(
              () -> {
                vault.draft.delete();
                vault.tidy(null);
              });
          receive(getIntent());
        });
    s.show();
  }

  @Override
  protected void onNewIntent(Intent i) {
    super.onNewIntent(i);
    if (ACTION_MAIN.equals(i.getAction())) return;
    if (busy) {
      incoming = i;
      return;
    }
    leave(
        () -> {
          home();
          receive(i);
        });
  }

  @Override
  protected void onPause() {
    ui.removeCallbacks(autoDraft);
    quickDraft();
    rememberPosition();
    super.onPause();
  }

  @Override
  protected void onDestroy() {
    ui.removeCallbacks(autoDraft);
    worker.shutdown();
    clips.shutdownNow();
    super.onDestroy();
  }

  @Override
  public void onBackPressed() {
    if (busy) {
      if (canCancel) {
        cancelled = true;
        progress.setText("Отмена…");
      }
      return;
    }
    if (all) {
      cancelAll();
      return;
    }
    if (searching) {
      findBar(false);
      return;
    }
    if (book != null) {
      leave(this::home);
      return;
    }
    super.onBackPressed();
  }

  void receive(Intent i) {
    if (i == null) return;
    String a = i.getAction();
    if (ACTION_VIEW.equals(a) || ACTION_EDIT.equals(a)) {
      if (i.getData() != null) openFile(i.getData(), 0, 0, null);
    } else if (ACTION_SEND.equals(a)) {
      try {
        Uri u = i.getParcelableExtra(EXTRA_STREAM);
        CharSequence t = i.getCharSequenceExtra(EXTRA_TEXT);
        if (u != null) openFile(u, 0, 0, null);
        else if (t != null) newText(t.toString(), "Полученный текст.txt", false);
        else toast("Нет текста для открытия");
      } catch (RuntimeException e) {
        toast("Не удалось получить текст");
      }
    }
    setIntent(new Intent(ACTION_MAIN));
  }

  void screen(View v) {
    content.removeAllViews();
    content.addView(
        v,
        new FrameLayout.LayoutParams(
            Math.min(getResources().getDisplayMetrics().widthPixels, dp(book == null ? 590 : 960)),
            W,
            Gravity.CENTER_HORIZONTAL));
    appear(v);
  }

  @Override
  public void onConfigurationChanged(android.content.res.Configuration c) {
    super.onConfigurationChanged(c);
    if (book == null) home();
    else if (editView != null) {
      editView.getLayoutParams().width =
          Math.min(getResources().getDisplayMetrics().widthPixels, dp(960));
      editView.requestLayout();
    }
  }

  interface Done<T> {
    void accept(T result);
  }

  <T> void job(String label, Callable<T> work, Done<T> done) {
    if (busy || isDestroyed()) return;
    busy = true;
    cancelled = false;
    canCancel = label.equals("Открытие");
    ui.removeCallbacks(autoDraft);
    progress.setText(label + "…");
    cover.setAlpha(0f);
    cover.setVisibility(View.VISIBLE);
    Runnable spinner =
        () -> {
          if (busy) cover.setAlpha(1f);
        };
    ui.postDelayed(spinner, 190);
    Book owner = book;
    int p = page;
    String text = pageChanged && paper != null ? paper.getText().toString() : null;
    worker.execute(
        () -> {
          try {
            if (text != null && owner != null) owner.edit(p, text);
            T value = work.call();
            ui.post(
                () -> {
                  if (isDestroyed()) return;
                  ui.removeCallbacks(spinner);
                  cover.setVisibility(View.GONE);
                  busy = false;
                  pageChanged = false;
                  done.accept(value);
                  afterWork();
                });
          } catch (Exception e) {
            ui.post(
                () -> {
                  if (isDestroyed()) return;
                  ui.removeCallbacks(spinner);
                  cover.setVisibility(View.GONE);
                  busy = false;
                  afterSave = null;
                  if (!cancelled) failure(label, e);
                  afterWork();
                });
          }
        });
  }

  void afterWork() {
    if (!busy && dirty) {
      ui.removeCallbacks(autoDraft);
      ui.postDelayed(autoDraft, 650);
    }
    if (!busy && incoming != null) {
      Intent i = incoming;
      incoming = null;
      onNewIntent(i);
    }
  }

  void failure(String action, Exception e) {
    if (action.equals("Сохранение")) {
      Sheet s = new Sheet("Не удалось сохранить");
      if (e instanceof CharacterCodingException)
        s.note(
            "В исходной кодировке нет некоторых символов. Сохраните копию в UTF-8, чтобы не"
                + " потерять их.");
      else if (e instanceof Vault.Conflict || Book.BIG.equals(e.getMessage()))
        s.note(e.getMessage());
      else
        s.note(
            "Не удалось подтвердить запись. Проверьте доступ и свободное место. Ваши правки"
                + " остались в редакторе.");
      s.option("save", "Сохранить копию в UTF-8", () -> chooseTarget(true));
      s.show();
      return;
    }
    if (e instanceof CharacterCodingException) {
      notice("Ошибка кодировки", "Не удалось прочитать все символы в выбранной кодировке.");
      return;
    }
    if (e instanceof SecurityException || e instanceof FileNotFoundException) {
      Sheet s = new Sheet("Нет доступа к файлу");
      s.note("Возможно, файл переместили или доступ к нему закончился.");
      if (book == null) s.option("open", "Выбрать файл заново", this::pick);
      s.show();
      return;
    }
    String msg = e instanceof IOException ? e.getMessage() : null;
    if (msg == null || msg.length() > 175 || !msg.matches(".*[А-Яа-яЁё].*"))
      msg = "Не удалось выполнить операцию. Проверьте файл и свободное место на устройстве.";
    notice(action, msg);
  }

  void quickDraft() {
    if (!dirty || book == null || busy || isDestroyed()) return;
    Book owner = book;
    Vault.Doc state = new Vault.Doc(book, title, uri, page, paper.top());
    String text = pageChanged ? paper.getText().toString() : null;
    worker.execute(
        () -> {
          try {
            if (text != null) owner.edit(state.page, text);
            vault.checkpoint(state);
          } catch (Exception e) {
            ui.post(
                () -> {
                  if (book == owner && !failedDraft) {
                    failedDraft = true;
                    toast("Не удалось записать черновик. Сохраните файл вручную.");
                  }
                });
          }
        });
  }

  String bytes(long n) {
    if (n < 1024) return n + " Б";
    if (n < 1048576) return String.format(Locale.getDefault(), "%.1f КБ", n / 1024f);
    return String.format(Locale.getDefault(), "%.1f МБ", n / 1048576f);
  }

  String number(int n) {
    return String.format(new Locale("ru"), "%,d", n);
  }

  void keyboard(View v, boolean show) {
    InputMethodManager im = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
    if (show) {
      v.requestFocus();
      v.postDelayed(
          () -> {
            if (v.hasFocus() && v.isAttachedToWindow()) im.showSoftInput(v, 0);
          },
          80);
    } else im.hideSoftInputFromWindow(root.getWindowToken(), 0);
  }

  void home() {
    LinearLayout l = col();
    l.setGravity(Gravity.TOP);
    l.setPadding(dp(20), dp(12), dp(20), dp(32));
    ScrollView scroll = new ScrollView(this);
    scroll.setVerticalScrollBarEnabled(false);
    scroll.addView(l, new FrameLayout.LayoutParams(W, H));
    LinearLayout header = add(l, row(), W, 54);
    SpannableString word = new SpannableString("LumaText");
    word.setSpan(new ForegroundColorSpan(SILVER), 4, 8, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    TextView logo = add(header, label(word, 27, WHITE, true), 0, 44, 1);
    logo.setLetterSpacing(-.04f);
    add(header, circle("settings", "Настройки", true, this::settings), 44, 44);
    gap(l, 13);
    LinearLayout hero = add(l, col());
    hero.setBackground(glass(30, false));
    hero.setClipToOutline(true);
    int height = clamp(getResources().getConfiguration().screenHeightDp / 4, 144, 210);
    add(hero, new Cover(this), W, height);
    LinearLayout area = add(hero, col());
    area.setPadding(dp(15), 0, dp(15), dp(16));
    add(area, action("open", "Открыть файл", true, this::pick), W, 54);
    gap(area, 13);
    add(area, label("TXT и другие текстовые файлы до 100 МБ", 12.5f, SILVER, false))
        .setGravity(Gravity.CENTER);
    gap(l, 12);
    LinearLayout buttons = add(l, row());
    add(buttons, tile("plus", "Создать", () -> newText("", "Новый документ.txt", true)), 0, 72, 1);
    gap(buttons, 12);
    add(buttons, tile("paste", "Из буфера", this::clipboardNew), 0, 72, 1);
    gap(l, 23);
    LinearLayout caption = add(l, row(), W, 46);
    add(caption, label("Недавние", 20, WHITE, true), 0, 42, 1);
    if (recent.length() > 0) {
      TextView clear = add(caption, label("Очистить", 14, SILVER, false), H, 44);
      pad(clear, 8, 0);
      touch(
          clear,
          null,
          14,
          false,
          () -> {
            Sheet s = new Sheet("Очистить историю?");
            s.note("Документы останутся на устройстве.");
            s.option(
                "trash",
                "Очистить список",
                () -> {
                  clearRecent();
                  home();
                });
            s.show();
          });
    }
    gap(l, 4);
    if (recent.length() == 0) {
      LinearLayout empty = add(l, col());
      empty.setGravity(Gravity.CENTER);
      pad(empty, 8, 22);
      add(empty, icon("recent", 29, MUTED), 38, 38);
      gap(empty, 8);
      add(
              empty,
              label(
                  prefs.getBoolean("history", true)
                      ? "Здесь появятся открытые файлы"
                      : "История отключена",
                  14,
                  MUTED,
                  false))
          .setGravity(Gravity.CENTER);
    }
    for (int i = 0; i < recent.length(); i++) {
      JSONObject o = recent.optJSONObject(i);
      if (o == null) continue;
      Uri u = Uri.parse(o.optString("uri"));
      LinearLayout item = add(l, row(), W, 74);
      add(item, icon("file", 22, WHITE), 43, 46).setBackground(solid(ROW, 13, CUT));
      gap(item, 13);
      LinearLayout body = add(item, col(), 0, H, 1);
      add(body, one(o.optString("title"), 16, WHITE, true));
      gap(body, 6);
      add(body, one(bytes(o.optLong("bytes")) + "   ·   " + o.optString("enc"), 13, MUTED, false));
      Runnable open = () -> openFile(u, o.optInt("page"), o.optInt("pos"), null);
      add(
          item,
          circle(
              "more",
              "Действия с файлом",
              false,
              () -> {
                Sheet s = new Sheet(o.optString("title"));
                s.option("open", "Открыть", open);
                s.option(
                    "close",
                    "Убрать из недавних",
                    () -> {
                      removeRecent(u, true);
                      saveRecent();
                      home();
                    });
                s.show();
              }),
          44,
          44);
      touch(item, null, 17, false, open);
      if (i + 1 < recent.length()) line(l);
    }
    screen(scroll);
  }

  View tile(String symbol, String text, Runnable run) {
    LinearLayout l = row();
    l.setGravity(Gravity.CENTER);
    l.setContentDescription(text);
    add(l, icon(symbol, 21, WHITE), 24, 24);
    gap(l, 8);
    add(l, one(text, 15, WHITE, true), H, 32)
        .setAutoSizeTextTypeUniformWithConfiguration(11, 15, 1, 2);
    touch(l, glass(22, false), 22, false, run);
    return l;
  }

  void saveRecent() {
    prefs.edit().putString("recent", recent.toString()).apply();
  }

  void release(Uri u) {
    worker.execute(
        () -> {
          try {
            getContentResolver().releasePersistableUriPermission(u, 3);
          } catch (RuntimeException ignored) {
          }
        });
  }

  void removeRecent(Uri u, boolean drop) {
    for (int i = recent.length() - 1; i >= 0; i--)
      if (u.toString().equals(recent.optJSONObject(i).optString("uri"))) {
        recent.remove(i);
        if (drop) release(u);
      }
  }

  void clearRecent() {
    for (int i = 0; i < recent.length(); i++)
      release(Uri.parse(recent.optJSONObject(i).optString("uri")));
    recent = new JSONArray();
    saveRecent();
  }

  void rememberPosition() {
    if (uri == null || paper == null || book == null || !prefs.getBoolean("history", true)) return;
    for (int i = 0; i < recent.length(); i++) {
      JSONObject o = recent.optJSONObject(i);
      if (!uri.toString().equals(o.optString("uri"))) continue;
      try {
        o.put("page", page).put("pos", paper.top());
        saveRecent();
      } catch (JSONException ignored) {
      }
    }
  }

  void remember() {
    if (uri == null || !prefs.getBoolean("history", true)) return;
    Uri u = uri;
    removeRecent(u, false);
    JSONArray next = new JSONArray();
    try {
      next.put(
          new JSONObject()
              .put("uri", u.toString())
              .put("title", title)
              .put("bytes", book.bytes)
              .put("enc", book.enc)
              .put("page", page));
    } catch (JSONException ignored) {
      return;
    }
    for (int i = 0; i < recent.length(); i++) {
      if (next.length() < 12) next.put(recent.optJSONObject(i));
      else release(Uri.parse(recent.optJSONObject(i).optString("uri")));
    }
    recent = next;
    saveRecent();
    worker.execute(
        () -> {
          try {
            getContentResolver().takePersistableUriPermission(u, 3);
          } catch (RuntimeException e) {
            try {
              getContentResolver().takePersistableUriPermission(u, 1);
            } catch (RuntimeException ignored) {
            }
          }
        });
  }

  void pick() {
    Intent i = new Intent(ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(CATEGORY_OPENABLE);
    i.addFlags(
        FLAG_GRANT_READ_URI_PERMISSION
            | FLAG_GRANT_WRITE_URI_PERMISSION
            | FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
    try {
      startActivityForResult(i, PICK);
    } catch (ActivityNotFoundException e) {
      notice("Нет файлового менеджера", "Включите системное приложение «Файлы».");
    }
  }

  void openFile(Uri u, int p, int pos, String charset) {
    job(
        "Открытие",
        () ->
            vault.open(
                u,
                charset,
                p,
                pos,
                n -> {
                  if (cancelled) throw new InterruptedIOException();
                  if (n > 0 && n % 1048576 == 0)
                    ui.post(
                        () -> {
                          if (busy && !cancelled) progress.setText("Прочитано " + bytes(n));
                        });
                }),
        o -> {
          if (cancelled) {
            worker.execute(o.book::delete);
            return;
          }
          display(o, false, false);
        });
  }

  void newText(String t, String name, boolean edit) {
    job("Новый документ", () -> vault.create(t, name), o -> display(o, !t.isEmpty(), edit));
  }

  void display(Vault.Doc o, boolean modified, boolean edit) {
    book = o.book;
    uri = o.uri;
    title = o.title;
    dirty = modified;
    editing = edit;
    pageChanged = false;
    all = false;
    searching = false;
    failedDraft = false;
    hit = -1;
    previous = null;
    lastQuery = "";
    page = clamp(o.page, 0, book.size() - 1);
    editor();
    remember();
    job(
        "Подготовка текста",
        () -> {
          if (!modified) vault.draft.delete();
          vault.tidy(book);
          return book.page(page);
        },
        s -> {
          load(s, o.pos);
          if (edit && o.uri == null && s.isEmpty()) keyboard(paper, true);
        });
  }

  void leave(Runnable next) {
    if (book == null) {
      next.run();
      return;
    }
    if (!dirty) {
      close(next);
      return;
    }
    Sheet s = new Sheet("Сохранить изменения?");
    s.note(title);
    s.option(
        "save",
        "Сохранить",
        () -> {
          afterSave = () -> close(next);
          save(false);
        });
    s.option("trash", "Закрыть без сохранения", () -> close(next));
    s.option("edit", "Продолжить работу", () -> {});
    s.show();
  }

  void close(Runnable next) {
    keyboard(root, false);
    ui.removeCallbacks(autoDraft);
    rememberPosition();
    worker.execute(
        () -> {
          vault.draft.delete();
          vault.tidy(null);
        });
    book = null;
    previous = null;
    paper = null;
    editView = null;
    uri = null;
    dirty = false;
    pageChanged = false;
    editing = false;
    all = false;
    searching = false;
    afterSave = null;
    next.run();
  }

  void save(boolean as) {
    if (busy || book == null) return;
    if (as || uri == null) chooseTarget(false);
    else commit(uri, true, false);
  }

  void chooseTarget(boolean utf) {
    utfSave = utf;
    Intent i =
        new Intent(ACTION_CREATE_DOCUMENT)
            .setType("text/plain")
            .addCategory(CATEGORY_OPENABLE)
            .putExtra(EXTRA_TITLE, title);
    i.addFlags(
        FLAG_GRANT_READ_URI_PERMISSION
            | FLAG_GRANT_WRITE_URI_PERMISSION
            | FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
    try {
      startActivityForResult(i, SAVE);
    } catch (ActivityNotFoundException e) {
      afterSave = null;
      toast("Файловый менеджер недоступен");
    }
  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    if (result != RESULT_OK || data == null || data.getData() == null) {
      afterSave = null;
      return;
    }
    Uri u = data.getData();
    if (request == PICK) openFile(u, 0, 0, null);
    if (request == SAVE && book != null) commit(u, u.equals(uri), utfSave);
  }

  void commit(Uri target, boolean same, boolean utf) {
    job(
        "Сохранение",
        () -> vault.save(book, target, same, utf),
        saved -> {
          uri = target;
          title = saved;
          dirty = false;
          pageChanged = false;
          Book keep = book;
          worker.execute(
              () -> {
                vault.draft.delete();
                vault.tidy(keep);
              });
          previous = null;
          remember();
          refresh();
          toast("Сохранено");
          Runnable done = afterSave;
          afterSave = null;
          if (done != null) done.run();
        });
  }

  void editor() {
    editView = col();
    editView.setGravity(Gravity.TOP);
    LinearLayout top = add(editView, row(), W, 61);
    pad(top, 6, 0);
    add(top, circle("back", "Назад", false, this::onBackPressed), 46, 46);
    LinearLayout caption = add(top, col(), 0, 54, 1);
    name = add(caption, one(title, 16, WHITE, true));
    gap(caption, 4);
    sub = add(caption, one("", 12, SILVER, false));
    touch(caption, null, 10, false, this::details);
    add(top, circle("find", "Найти и заменить", false, () -> findBar(!searching)), 46, 46);
    add(top, circle("more", "Меню документа", false, this::menu), 46, 46);
    find = add(editView, row(), W, 54);
    pad(find, 8, 2);
    find.setVisibility(View.GONE);
    query = add(find, entry("Найти в файле"), 0, 46, 1);
    query.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
    query.setOnEditorActionListener(
        (v, id, e) -> {
          if (e == null || e.getAction() == KeyEvent.ACTION_DOWN) search(false);
          return true;
        });
    matchStatus = add(find, one("", 12, SILVER, false), H, 40);
    matchStatus.setMaxWidth(dp(85));
    pad(matchStatus, 4, 0);
    add(find, circle("up", "Предыдущее совпадение", false, () -> search(true)), 39, 44);
    add(find, circle("down", "Следующее совпадение", false, () -> search(false)), 39, 44);
    add(find, circle("replace", "Параметры поиска и замена", false, this::replaceDialog), 39, 44);
    add(find, circle("close", "Закрыть поиск", false, () -> findBar(false)), 39, 44);
    line(editView);
    paper = add(editView, new Paper(this), W, 0, 1);
    paper.style();
    paper.mode();
    paper.setHint("");
    partsRow = add(editView, row(), W, 52);
    pad(partsRow, 10, 0);
    partsRow.setBackgroundColor(ROW);
    partsRow.setVisibility(View.GONE);
    partLabel = add(partsRow, one("", 13, SILVER, false), 0, 44, 1);
    add(partsRow, action("copy", "Следующая", false, this::nextClip), H, 40);
    add(
        partsRow,
        circle("close", "Завершить копирование", false, () -> partsRow.setVisibility(View.GONE)),
        42,
        44);
    pager = add(editView, row(), W, 43);
    pad(pager, 8, 0);
    add(pager, circle("prev", "Предыдущая страница", false, () -> toPage(page - 1, 0)), 44, 42);
    seek = add(pager, new SeekBar(this), 0, 40, 1);
    status = add(pager, one("", 13, SILVER, false), H, 42);
    pad(status, 6, 0);
    touch(status, null, 10, false, this::goTo);
    add(pager, circle("next", "Следующая страница", false, () -> toPage(page + 1, 0)), 44, 42);
    seek.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          public void onStartTrackingTouch(SeekBar s) {}

          public void onProgressChanged(SeekBar s, int v, boolean user) {
            if (user) status.setText((v + 1) + " / " + book.size());
          }

          public void onStopTrackingTouch(SeekBar s) {
            toPage(s.getProgress(), 0);
          }
        });
    strip = add(editView, row(), W, 78);
    strip.setPadding(dp(13), dp(10), dp(13), dp(14));
    strip.setBackground(solid(0xff0a0a0c, 24, 0x18ffffff));
    screen(editView);
    bar();
    refresh();
  }

  void bar() {
    strip.removeAllViews();
    if (all) {
      add(strip, circle("close", "Снять выделение", true, this::cancelAll), 48, 48);
      gap(strip, 10);
      add(strip, action("copy", "Скопировать весь текст", true, this::copyWhole), 0, 50, 1);
    } else if (!editing) {
      add(strip, circle("select", "Выделить всё", true, this::selectWhole), 48, 48);
      gap(strip, 9);
      add(strip, action("copy", "Скопировать всё", true, this::copyWhole), 0, 50, 1);
      gap(strip, 9);
      add(strip, circle("edit", "Редактировать", true, () -> setEdit(true)), 48, 48);
    } else {
      add(strip, circle("undo", "Отменить правку", false, () -> paper.step(false)), 43, 48);
      add(strip, circle("redo", "Повторить правку", false, () -> paper.step(true)), 43, 48);
      add(strip, circle("copy", "Скопировать всё", false, this::copyWhole), 43, 48);
      gap(strip, 4);
      add(strip, action(null, "Сохранить", true, () -> save(false)), 0, 48, 1);
      gap(strip, 7);
      add(strip, circle("check", "Режим чтения", true, () -> setEdit(false)), 46, 46);
    }
    appear(strip);
  }

  void setEdit(boolean value) {
    if (all) cancelAll();
    editing = value;
    paper.mode();
    bar();
    refresh();
    if (value && paper.getSelectionStart() < paper.top()) paper.setSelection(paper.top());
    keyboard(paper, value);
  }

  void refresh() {
    name.setText((dirty ? "•  " : "") + title);
    sub.setText(
        all
            ? "Выделен весь файл"
            : (editing ? "Правка" : "Чтение")
                + "   ·   "
                + book.enc
                + (dirty ? "   ·   Изменён" : "   ·   " + bytes(book.bytes)));
    pager.setVisibility(book.size() > 1 ? View.VISIBLE : View.GONE);
    seek.setMax(Math.max(0, book.size() - 1));
    seek.setProgress(page);
    status.setText((page + 1) + " / " + book.size());
  }

  void changed() {
    if (!dirty) {
      dirty = true;
      refresh();
    }
    pageChanged = true;
    hit = -1;
    matchStatus.setText("");
    paper.highlight(0, 0);
    partsRow.setVisibility(View.GONE);
    ui.removeCallbacks(autoDraft);
    ui.postDelayed(autoDraft, 1400);
  }

  void load(String text, int position) {
    paper.setHint(editing ? "Начните писать…" : "Файл пуст");
    paper.load(text, book.first(page), position);
    if (all) paper.highlight(0, paper.length());
    pageChanged = false;
    refresh();
  }

  void toPage(int i, int pos) {
    if (i < 0 || i >= book.size() || busy) return;
    if (page == i) {
      paper.setSelection(clamp(pos, 0, paper.length()));
      paper.scrollAt(pos);
      refresh();
      return;
    }
    job(
        "Загрузка",
        () -> book.page(i),
        s -> {
          page = i;
          load(s, pos);
          appear(paper);
        });
  }

  void selectWhole() {
    if (busy || book == null) return;
    if (book.size() == 1 && paper.length() == 0) {
      toast("Файл пуст");
      return;
    }
    if (searching) findBar(false);
    keyboard(root, false);
    all = true;
    paper.mode();
    paper.highlight(0, paper.length());
    bar();
    refresh();
    paper.announceForAccessibility("Выделен весь документ");
  }

  void cancelAll() {
    if (!all) return;
    all = false;
    paper.highlight(0, 0);
    paper.mode();
    bar();
    refresh();
  }

  EditText entry(String hint) {
    EditText e = new EditText(this);
    e.setSingleLine(true);
    e.setTextSize(15);
    e.setTextColor(WHITE);
    e.setHintTextColor(MUTED);
    e.setHint(hint);
    e.setBackground(solid(0xff101114, 15, CUT));
    pad(e, 13, 0);
    e.setSaveEnabled(false);
    e.setFilters(new InputFilter[] {new InputFilter.LengthFilter(2048)});
    return e;
  }

  void findBar(boolean show) {
    searching = show;
    find.setVisibility(show ? View.VISIBLE : View.GONE);
    if (show) {
      cancelAll();
      keyboard(query, true);
      appear(find);
    } else {
      keyboard(root, false);
      hit = -1;
      matchStatus.setText("");
      paper.highlight(0, 0);
    }
  }

  void search(boolean back) {
    String q = query.getText().toString();
    if (q.isEmpty()) {
      toast("Введите текст для поиска");
      return;
    }
    int here = book.start(page) + paper.top(),
        from = hit < 0 || !q.equals(lastQuery) ? here : hit + (back ? 0 : q.length());
    keyboard(root, false);
    job(
        "Поиск",
        () -> book.search(q, matchCase, from, back),
        result -> {
          hit = result.at;
          lastQuery = q;
          if (hit < 0) {
            paper.highlight(0, 0);
            matchStatus.setText("0");
            toast("Совпадений нет");
            return;
          }
          matchStatus.setText(result.index + "/" + result.count);
          int i = book.pageOf(hit), local = hit - book.start(i);
          Runnable focus =
              () -> {
                paper.highlight(local, local + q.length());
                paper.scrollAt(local);
              };
          if (i == page) focus.run();
          else
            job(
                "Загрузка",
                () -> book.page(i),
                s -> {
                  page = i;
                  load(s, local);
                  focus.run();
                });
        });
  }

  void replaceDialog() {
    Sheet s = new Sheet("Поиск и замена");
    EditText q = add(s.list, entry("Что найти"), W, 50);
    q.setText(query.getText());
    gap(s.list, 10);
    EditText v = add(s.list, entry("Чем заменить"), W, 50);
    v.setText(previousText);
    s.toggle(
        "Учитывать регистр",
        matchCase,
        (button, on) -> {
          matchCase = on;
          hit = -1;
        });
    s.option(
        "find",
        "Найти",
        () -> {
          query.setText(q.getText());
          search(false);
        });
    s.option(
        "replace",
        "Заменить одно",
        () -> replace(q.getText().toString(), v.getText().toString(), false));
    s.option(
        "replace",
        "Заменить все",
        () -> replace(q.getText().toString(), v.getText().toString(), true));
    s.show();
  }

  void replace(String q, String v, boolean every) {
    if (q.isEmpty()) {
      toast("Введите текст для поиска");
      return;
    }
    query.setText(q);
    previousText = v;
    int which = q.equals(lastQuery) ? hit : -1;
    int from = book.start(page) + paper.top();
    job(
        "Поиск",
        () -> book.search(q, matchCase, which >= 0 ? which : from, false),
        found -> {
          if (found.count < 1) {
            toast("Совпадений нет");
            return;
          }
          Runnable replace =
              () -> {
                Book old = book;
                int oldPage = page;
                job(
                    "Замена",
                    () -> old.replace(q, v, matchCase, every ? -1 : old.originalOffset(found.at)),
                    newBook -> {
                      if (previous != null) worker.execute(previous::delete);
                      previous = old;
                      previousPage = oldPage;
                      book = newBook;
                      dirty = true;
                      int position =
                          every
                              ? Math.min(from, book.length)
                              : Math.min(found.at + v.length(), book.length);
                      page = book.pageOf(position);
                      hit = -1;
                      matchStatus.setText("");
                      editing = true;
                      paper.mode();
                      bar();
                      int local = position - book.start(page);
                      job(
                          "Загрузка",
                          () -> book.page(page),
                          t -> {
                            load(t, local);
                            toast("Заменено: " + (every ? found.count : 1));
                          });
                    });
              };
          if (!every) {
            replace.run();
            return;
          }
          Sheet confirm = new Sheet("Заменить все совпадения?");
          confirm.note(
              "Найдено "
                  + number(found.count)
                  + ". До сохранения можно отменить замену в меню документа.");
          confirm.option("replace", "Заменить", replace);
          confirm.show();
        });
  }

  ClipData.Item clipItem() {
    try {
      ClipData data = clipboard.getPrimaryClip();
      if (data != null && data.getItemCount() > 0) return data.getItemAt(0);
    } catch (RuntimeException ignored) {
    }
    toast("Буфер обмена пуст или недоступен");
    return null;
  }

  void clipboardNew() {
    ClipData.Item item = clipItem();
    if (item == null) return;
    if (!TextUtils.isEmpty(item.getText()))
      newText(item.getText().toString(), "Из буфера.txt", true);
    else if (item.getUri() != null) openFile(item.getUri(), 0, 0, null);
    else toast("В буфере обмена нет текста");
  }

  void pasteIntoPage() {
    ClipData.Item item = clipItem();
    if (item == null) return;
    if (item.getText() == null) {
      toast("Откройте содержимое буфера с главного экрана");
      return;
    }
    int left = Math.max(0, Math.min(paper.getSelectionStart(), paper.getSelectionEnd()));
    int right = Math.max(left, Math.max(paper.getSelectionStart(), paper.getSelectionEnd()));
    String value = Book.normal(item.getText().toString());
    if (paper.length() - right + left + value.length() > Book.MAX_EDIT) {
      toast("Текст не поместится на странице. Откройте его через «Из буфера».");
      return;
    }
    paper.getText().replace(left, right, value);
    paper.setSelection(Math.min(paper.length(), left + value.length()));
  }

  private final ExecutorService clips = Executors.newSingleThreadExecutor();

  // Clipboard services on some devices may block. Do not hold the main thread.
  boolean plain(String value) {
    Future<Boolean> result = clips.submit(() -> writeClip(value));
    try {
      return result.get(6, TimeUnit.SECONDS);
    } catch (Exception e) {
      result.cancel(true);
      return false;
    }
  }

  boolean writeClip(String value) {
    try {
      clipboard.setPrimaryClip(ClipData.newPlainText("LumaText", value));
      ClipData check = clipboard.getPrimaryClip();
      return check != null
          && check.getItemCount() > 0
          && TextUtils.equals(value, check.getItemAt(0).getText());
    } catch (RuntimeException e) {
      return false;
    }
  }

  void copyWhole() {
    if (busy || book == null) return;
    job(
        "Копирование",
        () -> {
          if (book.chars == 0) return 0;
          if (book.chars > Book.CLIP) return 1;
          return plain(book.clip(0, Book.CLIP)) ? 3 : 2;
        },
        result -> {
          if (result == 0) {
            toast("Файл пуст");
            return;
          }
          if (result < 3) {
            largeCopy(result == 2);
            return;
          }
          if (Build.VERSION.SDK_INT < 33) toast("Весь текст скопирован");
          cancelAll();
        });
  }

  void largeCopy(boolean failed) {
    Sheet s = new Sheet(failed ? "Буфер не принял текст" : "Большой текст");
    s.note(
        "В документе "
            + number(book.chars)
            + " знаков. Для обычной вставки копируйте текст частями. Весь документ можно передать"
            + " как файл.");
    s.item(
        "copy",
        "Копировать по частям",
        "После вставки вернитесь за следующей частью",
        () -> {
          cancelAll();
          copyAt = 0;
          chunk = failed ? Math.max(4, Math.min(60000, book.chars / 2)) : 120000;
          nextClip();
        });
    s.item(
        "file",
        "Весь файл в буфер",
        "Вставка доступна в приложениях, которые принимают файлы",
        () -> share(true));
    s.option("share", "Поделиться файлом", () -> share(false));
    s.show();
  }

  void nextClip() {
    if (copyAt >= book.chars) {
      partsRow.setVisibility(View.GONE);
      return;
    }
    int start = copyAt;
    job(
        "Копирование",
        () -> {
          String value = book.clip(start, chunk);
          return !value.isEmpty() && plain(value) ? value.length() : 0;
        },
        copied -> {
          if (copied == 0) {
            if (chunk > 4000) {
              chunk /= 2;
              nextClip();
            } else
              notice(
                  "Ошибка копирования", "Буфер обмена недоступен. Попробуйте поделиться файлом.");
            return;
          }
          copyAt = start + copied;
          if (copyAt >= book.chars) {
            partsRow.setVisibility(View.GONE);
            toast("Последняя часть в буфере");
          } else {
            partsRow.setVisibility(View.VISIBLE);
            partLabel.setText("Скопировано " + (int) (100L * copyAt / book.chars) + " %");
            partLabel.setContentDescription(
                "Скопирован фрагмент до " + number(copyAt) + " из " + number(book.chars));
            if (Build.VERSION.SDK_INT < 33) toast("Часть скопирована");
          }
        });
  }

  void share(boolean asClip) {
    job(
        "Подготовка файла",
        () -> TextProvider.make(this, book, title),
        out -> {
          ClipData data = ClipData.newUri(getContentResolver(), title, out);
          if (asClip) {
            try {
              clipboard.setPrimaryClip(data);
              ClipData check = clipboard.getPrimaryClip();
              if (check == null
                  || check.getItemCount() == 0
                  || !out.equals(check.getItemAt(0).getUri())) throw new IllegalStateException();
              toast("В буфере файл UTF-8");
              cancelAll();
            } catch (RuntimeException e) {
              toast("Android не принял файл в буфер");
            }
          } else {
            Intent send =
                new Intent(ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(EXTRA_STREAM, out)
                    .addFlags(FLAG_GRANT_READ_URI_PERMISSION);
            send.setClipData(data);
            try {
              startActivity(Intent.createChooser(send, "Поделиться файлом"));
            } catch (ActivityNotFoundException e) {
              toast("Нет приложений для отправки");
            }
          }
        });
  }

  void menu() {
    Sheet s = new Sheet("Документ");
    s.option("select", "Выделить всё", this::selectWhole);
    s.option("copy", "Скопировать весь текст", this::copyWhole);
    s.option(
        editing ? "check" : "edit",
        editing ? "Режим чтения" : "Редактировать",
        () -> setEdit(!editing));
    s.option("find", "Найти и заменить", () -> findBar(true));
    if (previous != null) s.option("undo", "Отменить замену", this::undoReplace);
    s.option("lines", "Перейти к строке", this::goTo);
    if (dirty) s.option("save", "Сохранить", () -> save(false));
    s.option("save", "Сохранить как…", () -> save(true));
    s.option("share", "Поделиться файлом", () -> share(false));
    s.option("info", "Сведения и кодировка", this::details);
    s.option("settings", "Настройки", this::settings);
    s.show();
  }

  void undoReplace() {
    Sheet s = new Sheet("Вернуть прежний текст?");
    s.note("Отменится последняя замена и все правки после неё.");
    s.option(
        "undo",
        "Вернуть",
        () -> {
          Book discarded = book;
          book = previous;
          previous = null;
          page = previousPage;
          pageChanged = false;
          dirty = true;
          cancelAll();
          hit = -1;
          job(
              "Отмена",
              () -> book.page(page),
              t -> {
                load(t, 0);
                quickDraft();
                worker.execute(discarded::delete);
              });
        });
    s.show();
  }

  void goTo() {
    job(
        "Подсчёт строк",
        () -> book.lines,
        total -> {
          Sheet s = new Sheet("Перейти к строке");
          EditText field = add(s.list, entry("От 1 до " + number(total)), W, 52);
          field.setInputType(InputType.TYPE_CLASS_NUMBER);
          Runnable go =
              () -> {
                try {
                  int line = Integer.parseInt(field.getText().toString());
                  if (line < 1 || line > total) throw new NumberFormatException();
                  s.dismiss();
                  cancelAll();
                  keyboard(root, false);
                  job(
                      "Переход",
                      () -> book.lineOffset(line),
                      offset -> {
                        int target = book.pageOf(offset);
                        toPage(target, offset - book.start(target));
                      });
                } catch (NumberFormatException e) {
                  field.setError("Введите число от 1 до " + number(total));
                }
              };
          gap(s.list, 12);
          add(s.list, action(null, "Перейти", true, go), W, 48);
          field.setOnEditorActionListener(
              (v, id, e) -> {
                go.run();
                return true;
              });
          s.show();
          keyboard(field, true);
        });
  }

  void details() {
    job(
        "Сведения",
        () -> book.lines,
        n -> {
          Sheet s = new Sheet("Сведения о файле");
          s.note(title);
          s.note(
              (uri == null
                      ? "Новый документ"
                      : (dirty ? "Размер оригинала  " : "Размер  ") + bytes(book.bytes))
                  + "\nСтрок  "
                  + number(book.lines)
                  + "\nЗнаков UTF-16  "
                  + number(book.chars)
                  + "\nСтраниц  "
                  + number(book.size())
                  + "\nКодировка  "
                  + book.enc
                  + (book.bom ? " с BOM" : "")
                  + "\nПереносы  "
                  + (book.eol.equals("\r\n") ? "CRLF" : book.eol.equals("\r") ? "CR" : "LF"));
          if (uri != null && !dirty) s.option("type", "Открыть в другой кодировке", this::encoding);
          s.option("save", "Сохранить копию в UTF-8", () -> chooseTarget(true));
          s.show();
        });
  }

  void encoding() {
    Sheet s = new Sheet("Кодировка");
    for (String enc : Book.ENCODINGS)
      s.option(enc.equals(book.enc) ? "check" : "type", enc, () -> openFile(uri, page, 0, enc));
    s.show();
  }

  void option(Sheet s, String title, String key, boolean def) {
    s.toggle(
        title,
        prefs.getBoolean(key, def),
        (b, on) -> {
          prefs.edit().putBoolean(key, on).apply();
          if (key.equals("history") && !on) clearRecent();
          if (paper != null) paper.style();
        });
  }

  void settings() {
    Sheet s = new Sheet("Настройки");
    LinearLayout l = add(s.list, row(), W, 51);
    pad(l, 10, 0);
    add(l, label("Размер текста", 15, WHITE, false), 0, 44, 1);
    TextView value = add(l, label(prefs.getInt("size", 17) + " sp", 15, SILVER, false), H, 44);
    SeekBar adjust = add(s.list, new SeekBar(this), W, 43);
    adjust.setMax(20);
    adjust.setProgress(prefs.getInt("size", 17) - 12);
    adjust.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          public void onStartTrackingTouch(SeekBar s) {}

          public void onStopTrackingTouch(SeekBar s) {
            if (paper != null) paper.style();
          }

          public void onProgressChanged(SeekBar s, int i, boolean user) {
            prefs.edit().putInt("size", 12 + i).apply();
            value.setText((12 + i) + " sp");
          }
        });
    option(s, "Моноширинный шрифт", "mono", false);
    option(s, "Перенос по ширине", "wrap", true);
    option(s, "Номера строк", "numbers", false);
    line(s.list);
    option(s, "Плавные анимации", "motion", true);
    option(s, "Виброотклик", "feedback", true);
    option(s, "Запоминать недавние файлы", "history", true);
    line(s.list);
    s.item(
        "info",
        "LumaText 1.0",
        "О приложении и хранении данных",
        () ->
            notice(
                "LumaText 1.0",
                "Редактор работает без доступа к интернету. Открывайте текстовые документы до 100"
                    + " МБ. Длинные файлы разбиваются на страницы.\n\n"
                    + "Черновик хранится на устройстве до сохранения или закрытия без сохранения."
                    + " Отключение истории очищает список недавних файлов.\n\n"
                    + "Копирование всего текста включает все страницы. Для больших документов"
                    + " доступны копирование частями и отправка файлом UTF-8."));
    s.dialog.setOnDismissListener(
        d -> {
          if (book == null) home();
          else if (paper != null) paper.style();
        });
    s.show();
  }
}
