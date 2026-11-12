package com.myano.jsqlite.format;

import com.myano.jsqlite.SqlException;
import com.myano.jsqlite.store.Table;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compact overlay beside a large sidecar: dirty file-row replacements + append-only inserts.
 * Avoids rewriting multi-million-row GL tables on every small INSERT/UPDATE commit.
 */
public final class SidecarOverlay {
  private static final byte[] MAGIC = "JSQOVLY1".getBytes(StandardCharsets.US_ASCII);

  private SidecarOverlay() {}

  public static Path overlayPath(Path sidecar) {
    return Path.of(sidecar.toString() + ".ovl");
  }

  public static Path[] stage(Table table) {
    Path dest = overlayPath(table.sidecarPath());
    Path tmp = dest.resolveSibling(dest.getFileName().toString() + ".tmp");
    try {
      Files.createDirectories(dest.getParent());
      Files.deleteIfExists(tmp);
      try (OutputStream raw = Files.newOutputStream(tmp);
          DataOutputStream out = new DataOutputStream(raw)) {
        out.write(MAGIC);
        Map<Integer, Object[]> dirty = table.overlayDirtyRows();
        out.writeInt(dirty.size());
        for (Map.Entry<Integer, Object[]> e : dirty.entrySet()) {
          out.writeInt(e.getKey());
          writePayload(out, e.getValue());
        }
        List<Object[]> appends = table.overlayAppendRows();
        out.writeInt(appends.size());
        for (Object[] row : appends) {
          writePayload(out, row);
        }
      }
    } catch (IOException ex) {
      throw new SqlException("unable to write sidecar overlay " + tmp + ": " + ex.getMessage());
    }
    return new Path[] {tmp, dest};
  }

  public static void applyIfPresent(Table table) {
    Path sidecar = table.sidecarPath();
    if (sidecar == null) {
      return;
    }
    Path ovl = overlayPath(sidecar);
    if (!Files.isRegularFile(ovl)) {
      return;
    }
    try (InputStream raw = Files.newInputStream(ovl);
        DataInputStream in = new DataInputStream(raw)) {
      byte[] magic = in.readNBytes(MAGIC.length);
      if (magic.length != MAGIC.length || !java.util.Arrays.equals(magic, MAGIC)) {
        throw new SqlException("corrupt sidecar overlay: " + ovl);
      }
      int dirtyCount = in.readInt();
      Map<Integer, Object[]> dirty = new LinkedHashMap<>();
      for (int i = 0; i < dirtyCount; i++) {
        int ord = in.readInt();
        dirty.put(ord, readPayload(in, table.columns().size()));
      }
      int appendCount = in.readInt();
      List<Object[]> appends = new ArrayList<>(appendCount);
      for (int i = 0; i < appendCount; i++) {
        appends.add(readPayload(in, table.columns().size()));
      }
      table.loadPersistedOverlay(dirty, appends);
    } catch (IOException ex) {
      throw new SqlException("unable to read sidecar overlay " + ovl + ": " + ex.getMessage());
    }
  }

  public static void deleteIfPresent(Path sidecar) {
    if (sidecar == null) {
      return;
    }
    try {
      Files.deleteIfExists(overlayPath(sidecar));
      Files.deleteIfExists(Path.of(overlayPath(sidecar) + ".tmp"));
    } catch (IOException ignored) {
    }
  }

  private static void writePayload(DataOutputStream out, Object[] values) throws IOException {
    byte[] payload = RecordCodec.encodeRecord(normalize(values));
    out.writeInt(payload.length);
    out.write(payload);
  }

  private static Object[] readPayload(DataInputStream in, int columnCount) throws IOException {
    int len = in.readInt();
    if (len < 0 || len > 16 * 1024 * 1024) {
      throw new SqlException("overlay payload too large: " + len);
    }
    byte[] payload = in.readNBytes(len);
    if (payload.length != len) {
      throw new SqlException("truncated overlay payload");
    }
    List<Object> decoded = RecordCodec.decodeRecord(payload);
    Object[] row = new Object[columnCount];
    for (int i = 0; i < columnCount; i++) {
      row[i] = i < decoded.size() ? decoded.get(i) : null;
    }
    return row;
  }

  private static Object[] normalize(Object[] values) {
    Object[] out = values.clone();
    for (int i = 0; i < out.length; i++) {
      Object v = out[i];
      if (v instanceof Integer n) {
        out[i] = n.longValue();
      } else if (v instanceof Short n) {
        out[i] = n.longValue();
      } else if (v instanceof Byte n) {
        out[i] = n.longValue();
      } else if (v instanceof Boolean b) {
        out[i] = b ? 1L : 0L;
      } else if (v instanceof Float n) {
        out[i] = n.doubleValue();
      } else if (v instanceof java.math.BigDecimal n) {
        out[i] = n.doubleValue();
      } else if (v instanceof java.math.BigInteger n) {
        out[i] = n.longValue();
      } else if (v instanceof java.sql.Date d) {
        out[i] = d.toString();
      } else if (v instanceof java.sql.Timestamp t) {
        out[i] = t.toString();
      } else if (v instanceof java.time.LocalDate d) {
        out[i] = d.toString();
      } else if (v instanceof java.time.LocalDateTime t) {
        out[i] = t.toString();
      } else if (v != null
          && !(v instanceof Long
              || v instanceof Double
              || v instanceof String
              || v instanceof byte[])) {
        out[i] = String.valueOf(v);
      }
    }
    return out;
  }
}
