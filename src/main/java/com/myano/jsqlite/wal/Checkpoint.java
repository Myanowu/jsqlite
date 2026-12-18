package com.myano.jsqlite.wal;

import com.myano.jsqlite.SqlException;
import com.myano.jsqlite.format.Pager;
import com.myano.jsqlite.format.SqliteHeader;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;

/** 把已提交 WAL 幀寫回主庫。失敗不刪 -wal。 */
public final class Checkpoint {
  private Checkpoint() {}

  public static void run(Path database) {
    Path wal = WalReader.pathFor(database);
    if (!Files.isRegularFile(wal)) {
      return;
    }
    byte[][] pages;
    try (RandomAccessFile in = new RandomAccessFile(database.toFile(), "r")) {
      long len = in.length();
      if (len < Pager.PAGE_SIZE) {
        throw new SqlException("unable to read " + database + ": database header too short");
      }
      byte[] first = new byte[Pager.PAGE_SIZE];
      in.readFully(first);
      int pageCount = SqliteHeader.pageCount(first);
      pages = new byte[pageCount][];
      if (pageCount > 0) {
        pages[0] = first;
      }
      for (int i = 1; i < pageCount; i++) {
        pages[i] = new byte[Pager.PAGE_SIZE];
        in.readFully(pages[i]);
      }
    } catch (IOException ex) {
      throw new SqlException("unable to read " + database + ": " + ex.getMessage());
    }
    byte[][] merged = WalReader.apply(database, pages);
    try (RandomAccessFile out = new RandomAccessFile(database.toFile(), "rw")) {
      out.setLength((long) merged.length * Pager.PAGE_SIZE);
      for (int i = 0; i < merged.length; i++) {
        out.seek((long) i * Pager.PAGE_SIZE);
        out.write(merged[i]);
      }
      out.getFD().sync();
    } catch (IOException ex) {
      throw new SqlException("unable to checkpoint " + database + ": " + ex.getMessage());
    }
    try {
      Files.write(wal, WalFormat.newHeader(Pager.PAGE_SIZE));
    } catch (IOException ex) {
      throw new SqlException("unable to reset WAL " + wal + ": " + ex.getMessage());
    }
  }
}
