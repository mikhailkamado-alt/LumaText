package ru.lumatext.app;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.*;
import java.nio.charset.*;
import java.security.*;
import java.util.*;

/** Disk-backed, append-only document with a sparse index of UTF-16 offsets. */
final class Book {
  static final int LIMIT = 100 * 1024 * 1024, PAGE = 24576, CLIP = 440000, MAX_EDIT = 98304;
  static final String BIG = "Файлы размером более 100 МБ не поддерживаются.",
      BINARY = "Файл не похож на текстовый. Выберите TXT или другой текстовый документ.";
  static final String[] ENCODINGS = {
    "UTF-8", "windows-1251", "UTF-16LE", "UTF-16BE", "KOI8-R", "ISO-8859-1"
  };

  static final class Part {
    long at;
    int bytes, raw, length, lines, base, first;

    Part(long a, int b, int c, int l, int n) {
      at = a;
      bytes = b;
      raw = c;
      length = l;
      lines = n;
    }
  }

  final File file;
  final ArrayList<Part> parts = new ArrayList<>();
  String enc = "UTF-8", eol = "\n", hash = "";
  boolean bom;
  long bytes;
  int chars, length, lines;

  Book(File file) {
    this.file = file;
  }

  void delete() {
    file.delete();
  }

  int size() {
    return parts.size();
  }

  // Random access uses the normalized offsets seen by Android. The snapshot still
  // carries the exact line endings, including when a single file mixes LF and CRLF.
  static final int WINDOW = 16384, SLACK = 2048;

  int start(int i) {
    return i == size() ? length : parts.get(i).base;
  }

  int first(int i) {
    return i == size() ? lines : parts.get(i).first;
  }

  int pageOf(int offset) {
    int lo = 0, hi = size();
    while (lo + 1 < hi) {
      int mid = (lo + hi) >>> 1;
      if (parts.get(mid).base <= offset) lo = mid;
      else hi = mid;
    }
    return lo;
  }

  private final LinkedHashMap<Part, String> cache =
      new LinkedHashMap<Part, String>(5, .75f, true) {
        protected boolean removeEldestEntry(Map.Entry<Part, String> e) {
          return size() > 4;
        }
      };

  private String block(RandomAccessFile f, int i) throws IOException {
    Part p = parts.get(i);
    String s = cache.get(p);
    if (s == null) {
      s = raw(f, i);
      cache.put(p, s);
    }
    return s;
  }

  String range(int from, int to) throws IOException {
    if (from < 0 || from > to || to > length)
      throw new IOException("Неверное положение в документе.");
    StringBuilder out = new StringBuilder(to - from);
    try (RandomAccessFile f = new RandomAccessFile(file, "r")) {
      for (int i = pageOf(from); i < size() && start(i) < to; i++) {
        String s = block(f, i);
        int a = Math.max(0, from - start(i)), z = Math.min(parts.get(i).length, to - start(i));
        out.append(
            s, a == 0 ? 0 : offset(s, a), z == parts.get(i).length ? s.length() : offset(s, z));
      }
    }
    return out.toString();
  }

  static final class Window {
    final int base, total, line, target;
    final String raw, text;
    final boolean partial;

    Window(int base, int total, int line, int target, String raw, boolean partial) {
      this.base = base;
      this.total = total;
      this.line = line;
      this.target = target;
      this.raw = raw;
      text = normal(raw);
      this.partial = partial;
    }
  }

  Window window(int at) throws IOException {
    return window(at, -1);
  }

  // Include text beyond each side of the viewport. Prefer a real line boundary.
  Window window(int at, int visualStart) throws IOException {
    at = Math.max(0, Math.min(length, at));
    int a = Math.max(0, Math.min(at - WINDOW / 2, length - WINDOW));
    int z = Math.min(length, a + WINDOW);
    int left = Math.max(0, a - SLACK - 1), right = Math.min(length, z + SLACK + 1);
    String context = range(left, right), text = normal(context);
    if (a > 0) {
      int nl = text.lastIndexOf('\n', a - left - 1);
      if (nl >= 0) a = left + nl + 1;
      else if (visualStart >= left && visualStart <= a) a = visualStart;
      else if (Character.isLowSurrogate(text.charAt(a - left))) a--;
    }
    if (z < length && text.charAt(z - left - 1) != '\n') {
      int nl = text.indexOf('\n', z - left);
      if (nl >= 0) z = left + nl + 1;
      else if (Character.isLowSurrogate(text.charAt(z - left))) z++;
    }
    int i = pageOf(a), line = first(i);
    if (a > start(i)) {
      String prefix = normal(range(start(i), a));
      for (int k = 0; k < prefix.length(); k++) if (prefix.charAt(k) == '\n') line++;
    }
    boolean partial =
        (a > 0 && (a == left || text.charAt(a - left - 1) != '\n'))
            || (z < length && text.charAt(z - left - 1) != '\n');
    return new Window(
        a,
        length,
        line,
        at,
        context.substring(offset(context, a - left), offset(context, z - left)),
        partial);
  }

  // A newer snapshot can be taken while an older one is queued for autosave.
  // Compute the previous span using the unchanged suffix, on the serialized I/O thread.
  static final class Snapshot {
    final int base, suffix;
    final String raw;

    Snapshot(int base, int total, int visible, String raw) {
      this.base = base;
      this.suffix = total - base - visible;
      this.raw = raw;
    }

    void apply(Book b) throws IOException {
      int end = b.length - suffix;
      if (!b.range(base, end).equals(raw)) b.splice(base, end, raw);
    }
  }

  // [from,to) are logical offsets. Only change the index after all bytes are written.
  void splice(int from, int to, String value) throws IOException {
    if (from < 0 || from > to || to > length) throw new IOException("Не удалось применить правку.");
    int i = pageOf(from), j = pageOf(Math.max(from, to - 1));
    try (RandomAccessFile f = new RandomAccessFile(file, "rw")) {
      String l = block(f, i), r = block(f, j);
      String data =
          l.substring(0, offset(l, from - start(i)))
              + value
              + r.substring(offset(r, to - start(j)));
      int newCount = chars + data.length();
      for (int k = i; k <= j; k++) newCount -= parts.get(k).raw;
      if (newCount > LIMIT + MAX_EDIT) throw new IOException(BIG);
      // Avoid damaged surrogate pairs when an IME sends an incomplete character.
      if (!UTF_8.newEncoder().canEncode(data))
        throw new IOException("Не удалось записать незавершённый символ.");
      ArrayList<Part> replacement = new ArrayList<>();
      f.seek(f.length());
      for (int k = 0; k < data.length(); ) {
        int end = Math.min(data.length(), k + PAGE);
        if (end < data.length()
            && (Character.isHighSurrogate(data.charAt(end - 1))
                || data.charAt(end - 1) == '\r' && data.charAt(end) == '\n')) end--;
        replacement.add(append(f, data.substring(k, end), null));
        k = end;
      }
      if (data.isEmpty() && i == 0 && j == size() - 1) replacement.add(append(f, "", null));
      for (int k = i; k <= j; k++) cache.remove(parts.get(k));
      parts.subList(i, j + 1).clear();
      parts.addAll(i, replacement);
      count();
    }
  }

  // Do not mistake a successfully copied prefix for the entire document.
  String whole() throws IOException {
    if (chars > CLIP) return null;
    String value = clip(0, chars);
    if (value.length() != chars || !matches(value))
      throw new IOException("Не удалось собрать весь текст.");
    return value;
  }

  boolean matches(CharSequence value) throws IOException {
    if (value == null || value.length() != chars) return false;
    int pos = 0;
    try (RandomAccessFile f = new RandomAccessFile(file, "r")) {
      for (int i = 0; i < size(); i++) {
        String r = raw(f, i);
        for (int k = 0; k < r.length(); k++) if (value.charAt(pos++) != r.charAt(k)) return false;
      }
    }
    return pos == chars;
  }

  int lineOffset(int line) throws IOException {
    if (line <= 1) return 0;
    if (line > lines) return length;
    int lo = 0, hi = size() - 1;
    while (lo < hi) {
      int mid = (lo + hi) >>> 1;
      Part p = parts.get(mid);
      if (p.first + p.lines >= line) hi = mid;
      else lo = mid + 1;
    }
    Part p = parts.get(lo);
    int n = line - p.first, k = 0;
    if (n == 0) return p.base;
    String text = page(lo);
    while (n-- > 0) k = text.indexOf('\n', k) + 1;
    return p.base + k;
  }

  interface Progress {
    void update(long bytes) throws IOException;
  }

  static String copy(InputStream src, OutputStream dest, Progress progress) throws IOException {
    MessageDigest md;
    try {
      md = MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new AssertionError(e);
    }
    byte[] buf = new byte[65536];
    long size = 0;
    for (int n; (n = src.read(buf)) >= 0; ) {
      size += n;
      if (size > LIMIT) throw new IOException(BIG);
      if (dest != null) dest.write(buf, 0, n);
      md.update(buf, 0, n);
      if (progress != null) progress.update(size);
    }
    StringBuilder s = new StringBuilder();
    for (byte v : md.digest()) s.append(Integer.toHexString((v & 255) + 256).substring(1));
    return s.toString();
  }

  static Book read(File dir, InputStream in, long hint, String chosen, Progress progress)
      throws IOException {
    if (hint > LIMIT) throw new IOException(BIG);
    File raw = File.createTempFile("source", ".tmp", dir);
    try {
      String digest;
      try (OutputStream out = new FileOutputStream(raw)) {
        digest = copy(in, out, progress);
      }
      byte[] probe = new byte[8192];
      int n;
      try (InputStream s = new FileInputStream(raw)) {
        n = s.read(probe);
      }
      String guess = "UTF-8";
      int skip = 0;
      if (n >= 3 && probe[0] == -17 && probe[1] == -69 && probe[2] == -65) skip = 3;
      else if (n >= 2 && probe[0] == -1 && probe[1] == -2) {
        guess = "UTF-16LE";
        skip = 2;
      } else if (n >= 2 && probe[0] == -2 && probe[1] == -1) {
        guess = "UTF-16BE";
        skip = 2;
      } else {
        String h = new String(probe, 0, Math.max(0, Math.min(n, 6)), UTF_8);
        if (h.startsWith("%PDF")
            || h.startsWith("PK\003\004")
            || h.startsWith("GIF8")
            || (n > 2 && probe[0] == -1 && probe[1] == -40)) throw new IOException(BINARY);
        int even = 0, odd = 0;
        for (int i = 0; i < n; i++)
          if (probe[i] == 0) {
            if ((i & 1) == 0) even++;
            else odd++;
          }
        if (n >= 4 && raw.length() % 2 == 0) {
          if (odd > n / 6 && even <= odd / 4) guess = "UTF-16LE";
          else if (even > n / 6 && odd <= even / 4) guess = "UTF-16BE";
        }
      }
      if (chosen != null && !chosen.equalsIgnoreCase(guess)) {
        guess = chosen;
        skip = 0;
      }
      Book b;
      try {
        b = parse(dir, raw, guess, skip, progress);
      } catch (CharacterCodingException e) {
        if (skip > 0 || chosen != null || !"UTF-8".equals(guess)) throw e;
        b = parse(dir, raw, "windows-1251", 0, progress);
      }
      b.hash = digest;
      b.bytes = raw.length();
      return b;
    } finally {
      raw.delete();
    }
  }

  private static Book parse(File dir, File raw, String enc, int skip, Progress progress)
      throws IOException {
    Book b = new Book(File.createTempFile("pages", ".dat", dir));
    b.enc = enc;
    b.bom = skip > 0;
    boolean ok = false;
    try (InputStream in = new BufferedInputStream(new FileInputStream(raw));
        RandomAccessFile f = new RandomAccessFile(b.file, "rw")) {
      for (int i = 0; i < skip; i++) in.read();
      int[] endings = new int[3];
      try (Reader r = new InputStreamReader(in, Charset.forName(enc).newDecoder())) {
        char[] buf = new char[16384];
        StringBuilder s = new StringBuilder(PAGE + buf.length);
        for (int n; (n = r.read(buf)) != -1; ) {
          if (progress != null) progress.update(-1);
          for (int i = 0; i < n; i++) if (buf[i] < 8) throw new IOException(BINARY);
          s.append(buf, 0, n);
          while (s.length() > PAGE) {
            int end = PAGE, ln = s.lastIndexOf("\n", end - 1);
            if (ln > PAGE * 3 / 4) end = ln + 1;
            if (Character.isHighSurrogate(s.charAt(end - 1))
                || (s.charAt(end - 1) == '\r' && s.charAt(end) == '\n')) end--;
            b.parts.add(append(f, s.substring(0, end), endings));
            s.delete(0, end);
          }
        }
        if (s.length() > 0 || b.parts.isEmpty()) b.parts.add(append(f, s.toString(), endings));
      }
      if (endings[1] > 0 && endings[1] >= Math.max(endings[0], endings[2])) b.eol = "\r\n";
      else if (endings[2] > endings[0] && endings[2] > endings[1]) b.eol = "\r";
      b.count();
      ok = true;
      return b;
    } finally {
      if (!ok) b.delete();
    }
  }

  static Part append(RandomAccessFile f, String s, int[] e) throws IOException {
    int n = 0, pairs = 0;
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c != '\r' && c != '\n') continue;
      int t = 0;
      if (c == '\r') {
        if (i + 1 < s.length() && s.charAt(i + 1) == '\n') {
          i++;
          pairs++;
          t = 1;
        } else t = 2;
      }
      n++;
      if (e != null) e[t]++;
    }
    byte[] raw = s.getBytes(UTF_8);
    long start = f.getFilePointer();
    f.write(raw);
    return new Part(start, raw.length, s.length(), s.length() - pairs, n);
  }

  void count() {
    chars = length = 0;
    lines = 1;
    for (Part p : parts) {
      p.base = length;
      p.first = lines;
      chars += p.raw;
      length += p.length;
      lines += p.lines;
    }
  }

  String raw(RandomAccessFile f, int i) throws IOException {
    Part p = parts.get(i);
    byte[] buf = new byte[p.bytes];
    f.seek(p.at);
    f.readFully(buf);
    return new String(buf, UTF_8);
  }

  static String normal(String s) {
    return s.indexOf('\r') < 0 ? s : s.replace("\r\n", "\n").replace('\r', '\n');
  }

  String page(int i) throws IOException {
    try (RandomAccessFile f = new RandomAccessFile(file, "r")) {
      return normal(raw(f, i));
    }
  }

  static int offset(CharSequence raw, int n) {
    if (raw instanceof String && ((String) raw).indexOf('\r') < 0) return n;
    if (raw instanceof StringBuilder && ((StringBuilder) raw).indexOf("\r") < 0) return n;
    int i = 0;
    while (n-- > 0 && i < raw.length()) {
      if (raw.charAt(i++) == '\r' && i < raw.length() && raw.charAt(i) == '\n') i++;
    }
    return i;
  }

  void edit(int page, String text) throws IOException {
    text = normal(text);
    try (RandomAccessFile f = new RandomAccessFile(file, "rw")) {
      String orig = raw(f, page), old = normal(orig);
      if (text.equals(old)) return;
      int a = 0, z = 0, m = Math.min(text.length(), old.length());
      while (a < m && text.charAt(a) == old.charAt(a)) a++;
      while (z < m - a && text.charAt(text.length() - 1 - z) == old.charAt(old.length() - 1 - z))
        z++;
      String s =
          orig.substring(0, offset(orig, a))
              + text.substring(a, text.length() - z).replace("\n", eol)
              + orig.substring(offset(orig, old.length() - z));
      if (chars - orig.length() + s.length() > LIMIT) throw new IOException(BIG);
      f.seek(f.length());
      parts.set(page, append(f, s, null));
      count();
    }
  }

  // Cursor for copying uses original code units, including CRLF pairs.
  String clip(int pos, int max) throws IOException {
    if (max > CLIP) throw new IOException("Слишком большой фрагмент.");
    StringBuilder s = new StringBuilder();
    try (RandomAccessFile f = new RandomAccessFile(file, "r")) {
      for (int i = 0; i < size() && s.length() < max; i++) {
        int len = parts.get(i).raw;
        if (pos >= len) {
          pos -= len;
          continue;
        }
        String r = raw(f, i);
        int end = Math.min(r.length(), pos + max - s.length());
        if (end < r.length()
            && end > pos
            && (Character.isHighSurrogate(r.charAt(end - 1))
                || (r.charAt(end - 1) == '\r' && r.charAt(end) == '\n'))) {
          s.append(r, pos, end - 1);
          break;
        }
        s.append(r, pos, end);
        pos = 0;
      }
    }
    return s.toString();
  }

  static class Hit {
    int count, at = -1, index;
  }

  static int find(String s, String q, int from, boolean exact) {
    if (exact) return s.indexOf(q, from);
    int limit = s.length() - q.length();
    char u = Character.toUpperCase(q.charAt(0)), l = Character.toLowerCase(u);
    for (int i = from; i <= limit; i++) {
      char c = s.charAt(i);
      if ((c == l || c == u || Character.toLowerCase(Character.toUpperCase(c)) == l)
          && s.regionMatches(true, i, q, 0, q.length())) return i;
    }
    return -1;
  }

  // Carry at most query.length()-1 characters across page boundaries.
  Hit search(String q, boolean exact, int from, boolean back) throws IOException {
    Hit h = new Hit();
    if (q.isEmpty()) return h;
    int first = -1, last = -1, base = 0;
    String tail = "";
    try (RandomAccessFile f = new RandomAccessFile(file, "r")) {
      for (int i = 0; i < size(); i++) {
        String s = tail + normal(raw(f, i));
        int end = s.length() - q.length() + 1, cursor = 0;
        while (cursor < end) {
          int k = find(s, q, cursor, exact);
          if (k < 0) break;
          h.count++;
          last = base + k;
          if (first < 0) first = last;
          if (back ? last < from : last >= from && h.at < 0) {
            h.at = last;
            h.index = h.count;
          }
          cursor = k + q.length();
        }
        int used = Math.max(cursor, end);
        base += used;
        tail = s.substring(used);
      }
    }
    if (h.at < 0 && h.count > 0) {
      h.at = back ? last : first;
      h.index = back ? h.count : 1;
    }
    return h;
  }

  Book replace(String q, String value, boolean exact, int onlyAt) throws IOException {
    if (q.isEmpty()) throw new IOException("Укажите строку для поиска.");
    File dir = file.getParentFile(), tmp = File.createTempFile("replace", ".tmp", dir);
    try {
      int base = 0;
      String tail = "";
      try (Writer w =
              new BufferedWriter(
                  new OutputStreamWriter(
                      new Limited(new FileOutputStream(tmp), 3L * LIMIT), UTF_8));
          RandomAccessFile f = new RandomAccessFile(file, "r")) {
        for (int i = 0; i < size(); i++) {
          String s = tail + raw(f, i);
          int cursor = 0, end = s.length() - q.length() + 1;
          while (cursor < end) {
            int k = find(s, q, cursor, exact);
            if (k < 0) break;
            w.write(s, cursor, k - cursor);
            if (onlyAt < 0 || onlyAt == base + k) w.write(value);
            else w.write(s, k, q.length());
            cursor = k + q.length();
          }
          int used = Math.max(cursor, end);
          w.write(s, cursor, used - cursor);
          tail = s.substring(used);
          base += used;
        }
        w.write(tail);
      }
      Book b = parse(dir, tmp, "UTF-8", 0, null);
      b.enc = enc;
      b.bom = bom;
      b.hash = hash;
      b.bytes = bytes;
      if (b.chars > LIMIT) {
        b.delete();
        throw new IOException(BIG);
      }
      return b;
    } finally {
      tmp.delete();
    }
  }

  int originalOffset(int pos) throws IOException {
    int at = 0;
    for (int i = 0; i < size(); i++) {
      Part p = parts.get(i);
      if (pos <= p.length) {
        try (RandomAccessFile f = new RandomAccessFile(file, "r")) {
          return at + offset(raw(f, i), pos);
        }
      }
      pos -= p.length;
      at += p.raw;
    }
    return chars;
  }

  static class Limited extends FilterOutputStream {
    long left;

    Limited(OutputStream o, long n) {
      super(o);
      left = n;
    }

    public void write(int a) throws IOException {
      if (--left < 0) throw new IOException(BIG);
      out.write(a);
    }

    public void write(byte[] b, int at, int len) throws IOException {
      if ((left -= len) < 0) throw new IOException(BIG);
      out.write(b, at, len);
    }
  }

  void export(File target, String cs, boolean withBom, boolean limit) throws IOException {
    try (RandomAccessFile f = new RandomAccessFile(file, "r");
        OutputStream raw = new BufferedOutputStream(new FileOutputStream(target));
        Writer w =
            new OutputStreamWriter(
                new Limited(raw, limit ? LIMIT : 3L * LIMIT), Charset.forName(cs).newEncoder())) {
      if (withBom && cs.startsWith("UTF-")) w.write('\ufeff');
      for (int i = 0; i < size(); i++) w.write(raw(f, i));
    }
  }

  void checkpoint(DataOutputStream o) throws IOException {
    o.writeUTF(file.getName());
    o.writeUTF(enc);
    o.writeUTF(eol);
    o.writeUTF(hash);
    o.writeBoolean(bom);
    o.writeLong(bytes);
    o.writeInt(size());
    for (Part p : parts) {
      o.writeLong(p.at);
      o.writeInt(p.bytes);
      o.writeInt(p.raw);
      o.writeInt(p.length);
      o.writeInt(p.lines);
    }
  }

  static Book recover(File dir, DataInputStream in) throws IOException {
    String name = in.readUTF();
    if (!name.matches("pages[a-zA-Z0-9_-]+\\.dat")) throw new IOException("Повреждён черновик");
    Book b = new Book(new File(dir, name));
    long end = b.file.length();
    b.enc = in.readUTF();
    b.eol = in.readUTF();
    b.hash = in.readUTF();
    b.bom = in.readBoolean();
    b.bytes = in.readLong();
    int n = in.readInt();
    if (n < 1 || n > 15000 || !b.file.isFile())
      throw new IOException("Не удалось восстановить документ.");
    for (int i = 0; i < n; i++) {
      Part p = new Part(in.readLong(), in.readInt(), in.readInt(), in.readInt(), in.readInt());
      if (p.at < 0 || p.bytes < 0 || p.bytes > 1000000 || p.at + p.bytes > end)
        throw new IOException("Повреждён черновик");
      b.parts.add(p);
    }
    b.count();
    return b;
  }
}
