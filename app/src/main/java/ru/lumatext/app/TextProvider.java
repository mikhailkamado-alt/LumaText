package ru.lumatext.app;

import android.content.*;
import android.database.*;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.*;
import java.util.UUID;

/** Temporary read-only text snapshots with single-URI grants. */
public final class TextProvider extends ContentProvider {
  public boolean onCreate() {
    return true;
  }

  static Uri make(Context context, Book book, String title) throws IOException {
    File root = new File(context.getCacheDir(), "outgoing");
    if (!root.isDirectory() && !root.mkdirs())
      throw new IOException("Не удалось создать временный файл.");
    File[] old = root.listFiles();
    if (old != null)
      for (File f : old) if (System.currentTimeMillis() - f.lastModified() > 86400000L) f.delete();
    File file = new File(root, UUID.randomUUID().toString() + ".txt");
    try {
      book.export(file, "UTF-8", false, false);
    } catch (IOException e) {
      file.delete();
      throw e;
    }
    return new Uri.Builder()
        .scheme("content")
        .authority(context.getPackageName() + ".export")
        .appendPath(file.getName())
        .appendPath(title)
        .build();
  }

  private File file(Uri uri) {
    if (uri.getPathSegments().size() != 2) throw new IllegalArgumentException();
    String id = uri.getPathSegments().get(0);
    if (!id.matches("[0-9a-f-]{36}\\.txt")) throw new IllegalArgumentException();
    return new File(new File(getContext().getCacheDir(), "outgoing"), id);
  }

  @Override
  public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
    if (!"r".equals(mode)) throw new FileNotFoundException();
    return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY);
  }

  @Override
  public String getType(Uri uri) {
    return "text/plain";
  }

  @Override
  public Cursor query(Uri uri, String[] columns, String selection, String[] args, String order) {
    File f = file(uri);
    if (columns == null)
      columns = new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
    MatrixCursor c = new MatrixCursor(columns, 1);
    if (f.isFile()) {
      MatrixCursor.RowBuilder row = c.newRow();
      for (String col : columns) {
        if (OpenableColumns.SIZE.equals(col)) row.add(f.length());
        else if (OpenableColumns.DISPLAY_NAME.equals(col)) row.add(uri.getLastPathSegment());
        else row.add(null);
      }
    }
    return c;
  }

  @Override
  public Uri insert(Uri u, ContentValues v) {
    throw new UnsupportedOperationException();
  }

  @Override
  public int delete(Uri u, String s, String[] a) {
    throw new UnsupportedOperationException();
  }

  @Override
  public int update(Uri u, ContentValues v, String s, String[] a) {
    throw new UnsupportedOperationException();
  }
}
