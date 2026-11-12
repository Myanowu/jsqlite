package com.myano.jsqlite.store;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/**
 * Persistent posting lists (key → row ordinals) for equality-seek indexes on clean file-backed
 * tables: single-column {@link RatioAutoIndex} winner postings (raw value key) and multi-column
 * composite auto-index postings (immutable {@code List} key). Without this cache every process
 * restart pays a full scan of the source btree (tens of seconds on multi-million-row sidecars)
 * before the first {@code SeekIdx} hits.
 *
 * <p>File: {@code {metaDir}/{Table}.{Col1[+Col2…]}.posting}, stamped with row count plus source
 * file size/mtime; a mismatched stamp (table rewritten or externally modified) drops the file and
 * falls back to the usual scan. Any mutation of the table deletes {@code {Table}.*.posting}.
 */
final class PostingCache {
  private static final int MAGIC = 0x4A53_5150; // "JSQP"
  private static final int VERSION = 2;
  private static final byte T_LONG = 1;
  private static final byte T_DOUBLE = 2;
  private static final byte T_STRING = 3;
  private static final byte T_BYTES = 4;

  private PostingCache() {}

  static Path file(Path metaDir, String table, String column) {
    return metaDir.resolve(table + "." + column + ".posting");
  }

  /** {@code null} when the file is missing, stale, or unreadable (stale files are deleted). */
  static Map<Object, ArrayList<Integer>> load(Path file, int rowCount, long srcSize, long srcMtime) {
    if (file == null || !Files.isRegularFile(file)) {
      return null;
    }
    try (DataInputStream in =
        new DataInputStream(new BufferedInputStream(Files.newInputStream(file), 1 << 16))) {
      if (in.readInt() != MAGIC || in.readInt() != VERSION) {
        return deleteAndNull(file);
      }
      if (in.readInt() != rowCount || in.readLong() != srcSize || in.readLong() != srcMtime) {
        return deleteAndNull(file);
      }
      int entries = in.readInt();
      if (entries < 0) {
        return deleteAndNull(file);
      }
      HashMap<Object, ArrayList<Integer>> map = new HashMap<>(Math.max(16, entries * 2));
      for (int e = 0; e < entries; e++) {
        int arity = in.readByte();
        if (arity < 1 || arity > 64) {
          return deleteAndNull(file);
        }
        Object key;
        if (arity == 1) {
          key = readKey(in);
        } else {
          Object[] parts = new Object[arity];
          for (int i = 0; i < arity; i++) {
            parts[i] = readKey(in);
          }
          key = java.util.List.of(parts);
        }
        int hits = in.readInt();
        if (hits < 0 || hits > rowCount) {
          return deleteAndNull(file);
        }
        ArrayList<Integer> list = new ArrayList<>(hits);
        for (int i = 0; i < hits; i++) {
          list.add(in.readInt());
        }
        map.put(key, list);
      }
      return map;
    } catch (IOException | RuntimeException ex) {
      return deleteAndNull(file);
    }
  }

  /** Best-effort; unsupported key types abort the save silently. */
  static void save(
      Path file, Map<Object, ArrayList<Integer>> posting, int rowCount, long srcSize, long srcMtime) {
    if (file == null || posting == null || posting.isEmpty()) {
      return;
    }
    for (Object key : posting.keySet()) {
      if (key instanceof java.util.List<?> parts) {
        if (parts.isEmpty() || parts.size() > 64) {
          return;
        }
        for (Object part : parts) {
          if (!supportedScalar(part)) {
            return;
          }
        }
      } else if (!supportedScalar(key)) {
        return;
      }
    }
    Path tmp = null;
    try {
      Files.createDirectories(file.getParent());
      tmp = Files.createTempFile(file.getParent(), file.getFileName().toString(), ".tmp");
      try (DataOutputStream out =
          new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp), 1 << 16))) {
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        out.writeInt(rowCount);
        out.writeLong(srcSize);
        out.writeLong(srcMtime);
        out.writeInt(posting.size());
        for (Map.Entry<Object, ArrayList<Integer>> entry : posting.entrySet()) {
          Object key = entry.getKey();
          if (key instanceof java.util.List<?> parts) {
            out.writeByte(parts.size());
            for (Object part : parts) {
              writeKey(out, part);
            }
          } else {
            out.writeByte(1);
            writeKey(out, key);
          }
          ArrayList<Integer> hits = entry.getValue();
          out.writeInt(hits.size());
          for (int i = 0; i < hits.size(); i++) {
            out.writeInt(hits.get(i));
          }
        }
      }
      try {
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException ex) {
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
      }
      tmp = null;
    } catch (IOException ignored) {
      // cache only — scans still work
    } finally {
      if (tmp != null) {
        try {
          Files.deleteIfExists(tmp);
        } catch (IOException ignored) {
        }
      }
    }
  }

  /** Delete all persisted postings for a table (on mutation / re-analyze). */
  static void invalidate(Path metaDir, String table) {
    if (metaDir == null || table == null || !Files.isDirectory(metaDir)) {
      return;
    }
    try (DirectoryStream<Path> dir = Files.newDirectoryStream(metaDir, table + ".*.posting")) {
      for (Path p : dir) {
        Files.deleteIfExists(p);
      }
    } catch (IOException ignored) {
    }
  }

  private static boolean supportedScalar(Object value) {
    return value instanceof Long
        || value instanceof Double
        || value instanceof String
        || value instanceof byte[];
  }

  private static Object readKey(DataInputStream in) throws IOException {
    byte type = in.readByte();
    switch (type) {
      case T_LONG:
        return in.readLong();
      case T_DOUBLE:
        return in.readDouble();
      case T_STRING: {
        int len = in.readInt();
        if (len < 0) {
          throw new IOException("bad string length");
        }
        byte[] raw = new byte[len];
        in.readFully(raw);
        return new String(raw, StandardCharsets.UTF_8);
      }
      case T_BYTES: {
        int len = in.readInt();
        if (len < 0) {
          throw new IOException("bad blob length");
        }
        byte[] raw = new byte[len];
        in.readFully(raw);
        return raw;
      }
      default:
        throw new IOException("unknown key type " + type);
    }
  }

  private static void writeKey(DataOutputStream out, Object key) throws IOException {
    if (key instanceof Long number) {
      out.writeByte(T_LONG);
      out.writeLong(number);
    } else if (key instanceof Double number) {
      out.writeByte(T_DOUBLE);
      out.writeDouble(number);
    } else if (key instanceof String text) {
      byte[] raw = text.getBytes(StandardCharsets.UTF_8);
      out.writeByte(T_STRING);
      out.writeInt(raw.length);
      out.write(raw);
    } else if (key instanceof byte[] raw) {
      out.writeByte(T_BYTES);
      out.writeInt(raw.length);
      out.write(raw);
    } else {
      throw new IOException("unsupported key type " + key.getClass());
    }
  }

  private static Map<Object, ArrayList<Integer>> deleteAndNull(Path file) {
    try {
      Files.deleteIfExists(file);
    } catch (IOException ignored) {
    }
    return null;
  }
}
