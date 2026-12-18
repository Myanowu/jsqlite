package com.myano.jsqlite.wal;

import com.myano.jsqlite.SqlException;
import com.myano.jsqlite.format.Pager;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** 建立 -wal，提交時把髒頁追加成已提交幀。 */
public final class WalWriter {
  private WalWriter() {}

  public static void ensure(Path database) {
    Path wal = WalReader.pathFor(database);
    if (Files.isRegularFile(wal) && fileSize(wal) >= WalFormat.HEADER) {
      return;
    }
    try {
      Files.write(wal, WalFormat.newHeader(Pager.PAGE_SIZE));
    } catch (IOException ex) {
      throw new SqlException("unable to create WAL " + wal + ": " + ex.getMessage());
    }
  }

  /** Appends one committed image to {@code -wal} and returns the total WAL frame count. */
  public static long commit(Path database, byte[][] pages) {
    ensure(database);
    Path wal = WalReader.pathFor(database);
    int frameBytes = WalFormat.FRAME_HEADER + Pager.PAGE_SIZE;
    try (FileChannel channel = FileChannel.open(wal, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
      WalFormat.Tail tail = WalFormat.scan(channel);
      if (tail.validEndPos() < channel.size()) {
        channel.truncate(tail.validEndPos());
      }
      channel.position(tail.validEndPos());
      int[] running = new int[] {tail.running0(), tail.running1()};
      ByteBuffer out = ByteBuffer.allocate(pages.length * frameBytes);
      byte[] header = new byte[WalFormat.FRAME_HEADER];
      for (int i = 0; i < pages.length; i++) {
        int dbSize = i == pages.length - 1 ? pages.length : 0;
        WalFormat.putBe(header, 0, i + 1);
        WalFormat.putBe(header, 4, dbSize);
        WalFormat.putBe(header, 8, tail.salt1());
        WalFormat.putBe(header, 12, tail.salt2());
        running = WalFormat.checksum(tail.little(), running, header, 0, 8);
        running = WalFormat.checksum(tail.little(), running, pages[i], 0, pages[i].length);
        WalFormat.putBe(header, 16, running[0]);
        WalFormat.putBe(header, 20, running[1]);
        out.put(header);
        out.put(pages[i]);
      }
      out.flip();
      while (out.hasRemaining()) {
        channel.write(out);
      }
      return tail.validFrames() + pages.length;
    } catch (IOException ex) {
      throw new SqlException("unable to write WAL " + wal + ": " + ex.getMessage());
    }
  }

  private static long fileSize(Path path) {
    try {
      return Files.size(path);
    } catch (IOException ex) {
      return 0;
    }
  }
}
