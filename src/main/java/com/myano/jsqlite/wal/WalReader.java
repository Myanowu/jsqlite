package com.myano.jsqlite.wal;

import com.myano.jsqlite.SqlException;
import com.myano.jsqlite.format.Pager;
import com.myano.jsqlite.format.SqliteHeader;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

/** 讀 -wal 已提交幀，蓋過主庫對應頁。 */
public final class WalReader {
  private WalReader() {}

  public static Path pathFor(Path database) {
    return Path.of(database.toString() + "-wal");
  }

  public static byte[][] apply(Path database, byte[][] pages) {
    Path wal = pathFor(database);
    if (!Files.isRegularFile(wal)) {
      return pages;
    }
    try (FileChannel channel = FileChannel.open(wal, StandardOpenOption.READ)) {
      if (channel.size() == 0) {
        return pages;
      }
      WalFormat.Tail tail = WalFormat.scan(channel);
      if (tail.commitEndPos() <= WalFormat.HEADER) {
        return pages;
      }
      int dbSize = tail.commitDbSize() >= 1 ? tail.commitDbSize() : pages.length;
      byte[][] merged = new byte[dbSize][];
      for (int i = 0; i < dbSize; i++) {
        if (i < pages.length) {
          merged[i] = Arrays.copyOf(pages[i], Pager.PAGE_SIZE);
        } else {
          merged[i] = new byte[Pager.PAGE_SIZE];
        }
      }
      int frameBytes = WalFormat.FRAME_HEADER + Pager.PAGE_SIZE;
      byte[] buf = new byte[frameBytes];
      ByteBuffer frameBuf = ByteBuffer.wrap(buf);
      channel.position(WalFormat.HEADER);
      long pos = WalFormat.HEADER;
      while (pos + frameBytes <= tail.commitEndPos()) {
        frameBuf.clear();
        WalFormat.readFully(channel, frameBuf);
        int pageNumber = WalFormat.getBe(buf, 0);
        if (pageNumber >= 1 && pageNumber <= dbSize) {
          System.arraycopy(buf, WalFormat.FRAME_HEADER, merged[pageNumber - 1], 0, Pager.PAGE_SIZE);
        }
        pos += frameBytes;
      }
      SqliteHeader.putU32(merged[0], 28, dbSize);
      return merged;
    } catch (IOException ex) {
      throw new SqlException("unable to read WAL " + wal + ": " + ex.getMessage());
    }
  }
}
