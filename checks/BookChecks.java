package ru.lumatext.app;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.*;
import java.util.*;

public final class BookChecks {
  static File dir;
  static int checks;

  static void expect(boolean v) {
    if (!v) throw new AssertionError("Check " + (checks + 1));
    checks++;
  }

  static Book doc(String s, String enc) throws Exception {
    return Book.read(dir, new ByteArrayInputStream(s.getBytes(enc)), -1, null, null);
  }

  static class Fake extends InputStream {
    long remaining;

    Fake(long n) {
      remaining = n;
    }

    public int read() {
      return remaining-- > 0 ? 65 : -1;
    }

    public int read(byte[] b, int at, int len) {
      if (remaining == 0) return -1;
      int n = (int) Math.min(remaining, len);
      Arrays.fill(b, at, at + n, (byte) 65);
      remaining -= n;
      return n;
    }
  }

  static void rejected(InputStream stream, long hint, String why) throws Exception {
    try {
      Book.read(dir, stream, hint, null, null);
      throw new AssertionError("Accepted invalid input");
    } catch (IOException e) {
      expect(why.equals(e.getMessage()));
    }
  }

  // A 128-byte row where the two final bytes are CRLF.
  static final byte[] pattern = new byte[128];

  static {
    for (int i = 0; i < 126; i++) pattern[i] = (byte) ('!' + i % 87);
    pattern[126] = 13;
    pattern[127] = 10;
  }

  static final class Rows extends InputStream {
    int pos, len;

    Rows(int size) {
      len = size;
    }

    public int read() {
      return pos >= len ? -1 : pattern[(pos++) & 127];
    }

    public int read(byte[] b, int at, int max) {
      if (pos == len) return -1;
      int n = Math.min(len - pos, max);
      for (int i = 0; i < n; i++) b[at + i] = pattern[(pos + i) & 127];
      pos += n;
      return n;
    }
  }

  static void sizes() throws Exception {
    for (int kib : new int[] {1, 100, 500, 1024, 5120, 10240, 51200, 102400}) {
      int bytes = kib * 1024;
      Book b = Book.read(dir, new Rows(bytes), bytes, null, null);
      try {
        expect(b.chars == bytes && b.length == bytes / 128 * 127 && b.lines == 1 + bytes / 128);
        for (int p :
            new int[] {0, b.length / 4, b.length / 2, 3 * b.length / 4, b.length - 1, b.length}) {
          Book.Window w = b.window(p);
          expect(
              w.base <= p
                  && w.base + w.text.length() >= p
                  && w.text.length() <= Book.WINDOW + 2 * Book.SLACK + 2);
          expect(w.line == 1 + w.base / 127 && w.target == p);
          for (int i = 0; i < w.text.length(); i++) {
            int index = (w.base + i) % 127;
            if (w.text.charAt(i) != (index == 126 ? '\n' : pattern[index]))
              throw new AssertionError("window mismatch " + p);
          }
          if (p == 0 || p == b.length / 2 || p == b.length) {
            String result = b.whole();
            if (bytes > Book.CLIP) expect(result == null);
            else
              expect(
                  result.length() == bytes && b.matches(result) && !b.matches(result.substring(1)));
          }
        }
        // Check every character of the transfer, including CRLF at boundaries.
        int at = 0, pieces = 0;
        while (at < bytes) {
          String part = b.clip(at, 119999);
          if (part.isEmpty() || part.endsWith("\r") || part.startsWith("\n"))
            throw new AssertionError("boundary " + at);
          for (int i = 0; i < part.length(); i++)
            if (part.charAt(i) != pattern[(at + i) & 127])
              throw new AssertionError("clipboard " + at);
          at += part.length();
          pieces++;
        }
        expect(at == bytes);
        for (int p : new int[] {0, b.length / 2, b.length - 3}) b.splice(p, p + 1, "~");
        expect(b.window(0).text.startsWith("~"));
        expect(b.range(b.length / 2, b.length / 2 + 1).equals("~"));
        expect(b.range(b.length - 3, b.length - 2).equals("~"));
        ByteArrayOutputStream bytesOut = new ByteArrayOutputStream();
        b.checkpoint(new DataOutputStream(bytesOut));
        Book restored =
            Book.recover(
                dir, new DataInputStream(new ByteArrayInputStream(bytesOut.toByteArray())));
        expect(
            restored.range(0, 1).equals("~")
                && restored.range(b.length / 2, b.length / 2 + 1).equals("~")
                && restored.range(b.length - 3, b.length - 2).equals("~"));
        File export = new File(dir, "saved.txt");
        restored.export(export, "UTF-8", false, true);
        expect(export.length() == bytes);
        try (RandomAccessFile saved = new RandomAccessFile(export, "r")) {
          for (int p : new int[] {0, bytes / 2, bytes - 4}) {
            saved.seek(p);
            expect(saved.readByte() == '~');
          }
        }
        export.delete();
        System.out.println(
            "OK "
                + kib
                + " KiB | first, middle, last | "
                + (bytes > Book.CLIP ? "fallback" : "full")
                + " | "
                + pieces
                + " verified chunks | edit, recover, save");
      } finally {
        b.delete();
      }
    }
  }

  static void rebasing() throws Exception {
    StringBuilder seed = new StringBuilder("Начало 🌙\n");
    for (int k = 0; k < 4700; k++)
      seed.append(k).append(" 🌃 Текст").append(k % 3 == 0 ? "\n" : k % 3 == 1 ? "\r" : "\r\n");
    String raw = seed.append("Финиш").toString();
    Book b = doc(raw, "UTF-8");
    Random random = new Random(8);
    for (int step = 0; step < 90; step++) {
      String normalized = Book.normal(raw);
      int target = random.nextInt(b.length + 1);
      Book.Window w = b.window(target);
      expect(w.text.equals(normalized.substring(w.base, w.base + w.text.length())));
      expect(
          w.raw.equals(
              raw.substring(Book.offset(raw, w.base), Book.offset(raw, w.base + w.text.length()))));
      int local = target - w.base;
      if (local < w.text.length() && Character.isLowSurrogate(w.text.charAt(local))) local--;
      int pos = Book.offset(w.raw, local);
      String inserted = " · " + step + "💡\r\n";
      String part = w.raw.substring(0, pos) + inserted + w.raw.substring(pos);
      String latest = part + "?";
      Book.Snapshot first =
          new Book.Snapshot(
              w.base, w.total + Book.normal(inserted).length(), Book.normal(part).length(), part);
      Book.Snapshot second =
          new Book.Snapshot(
              w.base,
              w.total + Book.normal(inserted).length() + 1,
              Book.normal(latest).length(),
              latest);
      first.apply(b);
      second.apply(b);
      second.apply(b);
      raw =
          raw.substring(0, Book.offset(raw, w.base))
              + latest
              + raw.substring(Book.offset(raw, w.base + w.text.length()));
      expect(b.whole().equals(raw));
    }
    int cut = b.start(1);
    int left = cut - 20, right = cut + 18;
    String norm = Book.normal(raw);
    if (Character.isLowSurrogate(norm.charAt(left))) left--;
    if (Character.isLowSurrogate(norm.charAt(right))) right++;
    b.splice(left, right, "🔥\r\n**");
    String changed =
        raw.substring(0, Book.offset(raw, left))
            + "🔥\r\n**"
            + raw.substring(Book.offset(raw, right));
    expect(b.whole().equals(changed) && !b.matches(raw));
    File t = new File(dir, "roundtrip.txt");
    b.export(t, "UTF-8", false, true);
    Book read = Book.read(dir, new FileInputStream(t), t.length(), null, null);
    expect(read.whole().equals(changed));
    t.delete();
    read.delete();
    b.splice(0, b.length, "");
    expect(b.window(0).text.isEmpty() && b.length == 0 && b.lines == 1);
    b.splice(0, 0, "✓");
    expect(b.whole().equals("✓"));
    b.delete();
    System.out.println(
        "OK mixed LF/CRLF/CR, emoji, 90 overlapping edits, crossing boundaries, reopen");
  }

  static void lineIndex() throws Exception {
    StringBuilder source = new StringBuilder();
    for (int i = 0; i < 25000; i++) {
      source.append("строка ").append(i).append(i % 3 == 0 ? "\r\n" : i % 3 == 1 ? "\r" : "\n");
    }
    source.append("tail");
    Book b = doc(source.toString(), "UTF-8");
    try {
      String normalized = Book.normal(source.toString());
      int at = 0;
      for (int line = 1; line <= b.lines; line++) {
        if (line % 27 == 0 || line == 1 || line == b.lines) expect(b.lineOffset(line) == at);
        at = normalized.indexOf('\n', at) + 1;
      }
      expect(b.lineOffset(b.lines + 1) == b.length);
    } finally { b.delete(); }
    System.out.println("OK binary line index on 25,001 lines with mixed endings");
  }

  public static void main(String[] args) throws Exception {
    dir = new File(args[0]);
    File out = new File(dir, "out");
    lineIndex();
    rebasing();
    sizes();
    for (String enc : new String[] {"UTF-8", "UTF-16LE", "UTF-16BE", "windows-1251"}) {
      String start = enc.startsWith("UTF-16") ? "\ufeff" : "", s = "Москва\r\nтекст\nещё\rстрока";
      Book b = doc(start + s, enc);
      expect(b.enc.equals(enc));
      expect(b.lines == 4);
      expect(b.lineOffset(3) == 13);
      b.export(out, enc, b.bom, true);
      expect(
          Arrays.equals((start + s).getBytes(enc), java.nio.file.Files.readAllBytes(out.toPath())));
      expect(b.clip(0, 200).equals(s));
      b.edit(0, b.page(0) + "!");
      expect(b.clip(0, 200).equals(s + "!"));
      b.delete();
    }
    Book empty = doc("", "UTF-8");
    expect(empty.size() == 1 && empty.page(0).isEmpty());
    empty.delete();
    char[] a = new char[Book.PAGE - 1];
    Arrays.fill(a, 'a');
    String s = new String(a) + "🌃Мир\r\nи мир!\n";
    Book b = doc(s, "UTF-8");
    expect(b.size() == 2);
    expect(b.page(0).length() == Book.PAGE - 1);
    expect(b.clip(0, Book.CLIP).equals(s));
    expect(b.search("a🌃Ми", false, 0, false).at == Book.PAGE - 2);
    expect(b.search("МИР", false, 0, false).count == 2);
    expect(b.search("мир", true, 0, false).count == 1);
    expect(b.search("мир", false, 0, true).index == 2);
    expect(b.search("мир", false, b.length, false).index == 1);
    expect(b.clip(0, Book.PAGE).length() == Book.PAGE - 1);
    StringBuilder chunks = new StringBuilder();
    while (chunks.length() < b.chars) chunks.append(b.clip(chunks.length(), 679));
    expect(s.contentEquals(chunks));
    Book x = b.replace("a🌃Ми", "Пи", true, -1);
    expect(x.clip(0, Book.CLIP).equals(s.replace("a🌃Ми", "Пи")));
    x.delete();
    Book y = b.replace("мир", "текст", false, b.originalOffset(b.search("мир", false, 0, true).at));
    expect(y.clip(0, Book.CLIP).equals(s.replace("мир", "текст")));
    y.delete();
    b.edit(1, "123\n456");
    expect(b.page(1).equals("123\n456"));
    ByteArrayOutputStream data = new ByteArrayOutputStream();
    b.checkpoint(new DataOutputStream(data));
    Book c = Book.recover(dir, new DataInputStream(new ByteArrayInputStream(data.toByteArray())));
    expect(c.clip(0, Book.CLIP).equals(b.clip(0, Book.CLIP)));
    b.delete();
    Book cp = doc("Привет", "windows-1251");
    cp.edit(0, "Привет 💫");
    try {
      cp.export(out, cp.enc, false, true);
      throw new AssertionError();
    } catch (java.nio.charset.CharacterCodingException expected) {
      expect(true);
    }
    cp.delete();
    rejected(new Fake(1), Book.LIMIT + 1, Book.BIG);
    rejected(new ByteArrayInputStream(new byte[] {80, 75, 3, 4, 0}), -1, Book.BINARY);
    rejected(new Fake(Book.LIMIT + 1), -1, Book.BIG);
    Book large = Book.read(dir, new Fake(Book.LIMIT), -1, null, null);
    expect(large.chars == Book.LIMIT);
    expect(large.lines == 1);
    for (int at : new int[] {0, Book.LIMIT / 2, Book.LIMIT}) {
      Book.Window window = large.window(at);
      expect(window.text.length() == Book.WINDOW && window.partial);
      expect(window.base <= at && at <= window.base + window.text.length());
    }
    int last = large.size() - 1;
    expect(last == Book.LIMIT / Book.PAGE);
    expect(large.page(last).length() == Book.LIMIT % Book.PAGE);
    large.edit(last, "последний фрагмент");
    expect(large.search("фрагмент", true, 0, false).count == 1);
    large.export(out, "UTF-8", false, true);
    expect(out.length() == last * Book.PAGE + "последний фрагмент".getBytes(UTF_8).length);
    System.out.println("100 MiB, pages: " + large.size() + ". OK: " + checks + " checks");
    large.delete();
    out.delete();
  }
}
