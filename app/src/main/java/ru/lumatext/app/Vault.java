package ru.lumatext.app;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.AtomicFile;
import java.io.*;

final class Vault {
  final ContentResolver resolver;
  final File dir;
  final AtomicFile draft;

  Vault(Context c) {
    resolver = c.getContentResolver();
    dir = new File(c.getNoBackupFilesDir(), "work");
    dir.mkdirs();
    draft = new AtomicFile(new File(dir, "current"));
  }

  static class Doc {
    Book book;
    String title;
    Uri uri;
    int page, pos;

    Doc(Book b, String t, Uri u, int p, int offset) {
      book = b;
      title = t;
      uri = u;
      page = p;
      pos = offset;
    }
  }

  static class Meta {
    String title = "Документ.txt";
    long bytes = -1;
  }

  Meta meta(Uri uri) {
    Meta m = new Meta();
    try (Cursor c =
        resolver.query(
            uri,
            new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
            null,
            null,
            null)) {
      if (c != null && c.moveToFirst()) {
        int name = c.getColumnIndex(OpenableColumns.DISPLAY_NAME),
            size = c.getColumnIndex(OpenableColumns.SIZE);
        if (name >= 0 && !c.isNull(name)) {
          String t =
              c.getString(name)
                  .replaceAll("[/\\\\\\p{Cntrl}\\u202A-\\u202E\\u2066-\\u2069]", "_")
                  .trim();
          if (!t.isEmpty())
            m.title =
                t.length() > 160 ? t.substring(0, 125) + "…" + t.substring(t.length() - 28) : t;
        }
        if (size >= 0 && !c.isNull(size)) m.bytes = c.getLong(size);
      }
    } catch (RuntimeException ignored) {
    }
    return m;
  }

  InputStream input(Uri uri) throws IOException {
    if (!"content".equals(uri.getScheme()))
      throw new IOException("Откройте документ через «Открыть файл».");
    InputStream in = resolver.openInputStream(uri);
    if (in == null) throw new FileNotFoundException();
    return in;
  }

  Doc open(Uri uri, String encoding, int page, int pos, Book.Progress progress) throws IOException {
    if (!"content".equals(uri.getScheme()))
      throw new IOException("Выберите документ в системном окне.");
    Meta m = meta(uri);
    if (m.bytes > Book.LIMIT) throw new IOException(Book.BIG);
    try (InputStream s = input(uri)) {
      return new Doc(Book.read(dir, s, m.bytes, encoding, progress), m.title, uri, page, pos);
    }
  }

  Doc create(String text, String name) throws IOException {
    byte[] bytes = text.getBytes("UTF-8");
    Book b = Book.read(dir, new ByteArrayInputStream(bytes), bytes.length, "UTF-8", null);
    b.hash = "";
    return new Doc(b, name, null, 0, 0);
  }

  void checkpoint(Doc state) throws IOException {
    FileOutputStream handle = draft.startWrite();
    try {
      DataOutputStream d = new DataOutputStream(new BufferedOutputStream(handle));
      d.writeInt(1);
      d.writeUTF(state.title);
      d.writeUTF(state.uri == null ? "" : state.uri.toString());
      d.writeInt(state.page);
      d.writeInt(state.pos);
      state.book.checkpoint(d);
      d.flush();
      draft.finishWrite(handle);
    } catch (IOException | RuntimeException e) {
      draft.failWrite(handle);
      throw e;
    }
  }

  boolean exists() {
    return draft.getBaseFile().exists() || new File(dir, "current.bak").exists();
  }

  Doc restore() throws IOException {
    try (DataInputStream d = new DataInputStream(new BufferedInputStream(draft.openRead()))) {
      if (d.readInt() != 1) throw new IOException("Неизвестная версия черновика");
      String title = d.readUTF(), uri = d.readUTF();
      int page = d.readInt(), pos = d.readInt();
      return new Doc(Book.recover(dir, d), title, uri.isEmpty() ? null : Uri.parse(uri), page, pos);
    }
  }

  void tidy(Book keep) {
    File[] files = dir.listFiles();
    if (files != null)
      for (File f : files)
        if (!f.getName().startsWith("current") && (keep == null || !keep.file.equals(f)))
          f.delete();
  }

  static class Conflict extends IOException {
    Conflict() {
      super("Оригинал изменился после открытия. Сохраните свою версию отдельно.");
    }
  }

  static class RestoreFailure extends IOException {
    RestoreFailure(Throwable cause) {
      super("Хранилище не подтвердило восстановление оригинала. Правки остались в редакторе и черновике. Сохраните копию.", cause);
    }
  }

  String write(Uri target, File file) throws IOException {
    try (InputStream s = new FileInputStream(file);
        OutputStream out = resolver.openOutputStream(target, "rwt")) {
      if (out == null) throw new IOException("Хранилище не разрешает запись.");
      return Book.copy(s, out, null);
    }
  }

  // Validate the encoding and compare the original before opening it for writing.
  String save(Book b, Uri target, boolean same, boolean utf) throws IOException {
    String encoding = utf ? "UTF-8" : b.enc;
    boolean bom = !utf && b.bom;
    File ready = File.createTempFile("save", ".tmp", dir), old = null;
    try {
      b.export(ready, encoding, bom, true);
      if (same) {
        old = File.createTempFile("backup", ".tmp", dir);
        try (InputStream s = input(target);
            OutputStream o = new FileOutputStream(old)) {
          if (!Book.copy(s, o, null).equals(b.hash)) throw new Conflict();
        }
      }
      String digest;
      try {
        digest = write(target, ready);
        try (InputStream check = input(target)) {
          if (!digest.equals(Book.copy(check, null, null)))
            throw new IOException("Запись не прошла проверку.");
        }
      } catch (IOException | RuntimeException e) {
        if (old != null)
          try {
            boolean restore;
            try (InputStream s = input(target)) {
              restore = !Book.copy(s, null, null).equals(b.hash);
            }
            if (restore) {
              write(target, old);
              try (InputStream check = input(target)) {
                if (!b.hash.equals(Book.copy(check, null, null))) throw new IOException("Rollback");
              }
            }
          } catch (Exception rollback) {
            // Keep the original in private storage if the provider refuses rollback.
            File recovery = new File(dir.getParentFile(), "recovery");
            if (recovery.isDirectory() || recovery.mkdirs()) {
              File backup = new File(recovery, old.getName());
              if (old.renameTo(backup)) old = null;
            }
            throw new RestoreFailure(rollback);
          }
        throw e;
      }
      b.hash = digest;
      b.bytes = ready.length();
      b.enc = encoding;
      b.bom = bom;
      return meta(target).title;
    } finally {
      ready.delete();
      if (old != null) old.delete();
    }
  }
}
