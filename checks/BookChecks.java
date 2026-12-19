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

  public static void main(String[] args) throws Exception {
    dir = new File(args[0]);
    File out = new File(dir, "out");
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
