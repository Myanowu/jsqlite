package com.myano.jsqlite;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WalTest {
  @Test
  void walModeKeepsSidecarAndRowsSurviveReopen() throws Exception {
    Path file = Files.createTempFile("jsqlite-wal-mode", ".sqlite");
    Files.deleteIfExists(file);
    try (Connection connection = DriverManager.getConnection("jdbc:jsqlite:" + file);
        Statement statement = connection.createStatement()) {
      try (ResultSet mode = statement.executeQuery("PRAGMA journal_mode=WAL")) {
        assertTrue(mode.next());
        assertEquals("wal", mode.getString(1));
      }
      statement.executeUpdate("CREATE TABLE t (id INTEGER PRIMARY KEY, name TEXT)");
      statement.executeUpdate("INSERT INTO t (id, name) VALUES (1, 'wal-row')");
    }
    assertTrue(Files.isRegularFile(Path.of(file.toString() + "-wal")));
    try (Connection again = DriverManager.getConnection("jdbc:jsqlite:" + file);
        Statement statement = again.createStatement();
        ResultSet result = statement.executeQuery("SELECT name FROM t WHERE id = 1")) {
      assertTrue(result.next());
      assertEquals("wal-row", result.getString(1));
    }
    Files.deleteIfExists(Path.of(file.toString() + "-wal"));
    Files.deleteIfExists(Path.of(file.toString() + "-shm"));
    Files.deleteIfExists(file);
  }

  @Test
  void secondStatementSurvivesUncheckpointedWal() throws Exception {
    Path file = Files.createTempFile("jsqlite-wal-reattach", ".sqlite");
    Files.deleteIfExists(file);
    Path savedMain = Files.createTempFile("jsqlite-wal-reattach-main", ".sqlite");
    Path savedWal = Files.createTempFile("jsqlite-wal-reattach-wal", ".bin");
    Files.deleteIfExists(savedMain);
    Files.deleteIfExists(savedWal);
    try (Connection connection = DriverManager.getConnection("jdbc:jsqlite:" + file + "?journal_mode=WAL");
        Statement statement = connection.createStatement()) {
      statement.executeUpdate("CREATE TABLE t (id INTEGER PRIMARY KEY, name TEXT)");
      statement.executeUpdate("INSERT INTO t (id, name) VALUES (1, 'kept')");
      assertEquals(4096, Files.size(file));
      Files.copy(file, savedMain);
      Files.copy(Path.of(file.toString() + "-wal"), savedWal);
    }
    Files.copy(savedMain, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    Files.copy(savedWal, Path.of(file.toString() + "-wal"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    try (Connection again = DriverManager.getConnection("jdbc:jsqlite:" + file + "?journal_mode=WAL");
        Statement statement = again.createStatement()) {
      statement.executeUpdate("CREATE TABLE IF NOT EXISTS t (id INTEGER PRIMARY KEY, name TEXT)");
      statement.executeUpdate("CREATE TABLE IF NOT EXISTS u (id INTEGER PRIMARY KEY)");
      try (ResultSet result = statement.executeQuery("SELECT name FROM t WHERE id = 1")) {
        assertTrue(result.next());
        assertEquals("kept", result.getString(1));
      }
    }
    Files.deleteIfExists(Path.of(file.toString() + "-wal"));
    Files.deleteIfExists(Path.of(file.toString() + "-shm"));
    Files.deleteIfExists(file);
    Files.deleteIfExists(savedMain);
    Files.deleteIfExists(savedWal);
  }

  @Test
  void secondWriterTimesOutWithBusyTimeout() throws Exception {
    Path file = Files.createTempFile("jsqlite-wal-lock", ".sqlite");
    Files.deleteIfExists(file);
    com.myano.jsqlite.format.Pager.create(file);
    try (Database first = Database.open(file)) {
      first.run("PRAGMA journal_mode=WAL");
      first.run("PRAGMA busy_timeout=50");
      first.execute("CREATE TABLE t (id INTEGER PRIMARY KEY)");
      first.execute("INSERT INTO t (id) VALUES (1)");
      first.setAutoCommit(false);
      first.execute("INSERT INTO t (id) VALUES (2)");
      try (var write = com.myano.jsqlite.wal.LockFile.acquireWrite(file, 0)) {
        SqlException locked = assertThrows(SqlException.class, () -> {
          try (Database second = Database.open(file)) {
            second.run("PRAGMA journal_mode=WAL");
            second.run("PRAGMA busy_timeout=50");
            second.execute("INSERT INTO t (id) VALUES (3)");
          }
        });
        assertTrue(locked.getMessage().contains("database is locked"), locked.getMessage());
      }
      first.commit();
    }
    try (Database again = Database.open(file)) {
      assertEquals(2L, again.query("SELECT COUNT(*) FROM t").get(0).values().get(0));
    }
    Files.deleteIfExists(Path.of(file.toString() + "-wal"));
    Files.deleteIfExists(Path.of(file.toString() + "-shm"));
    Files.deleteIfExists(file);
  }

  @Test
  void checkpointCopiesCommittedRows() throws Exception {
    Assumptions.assumeTrue(xerialPresent(), "本机没有 xerial");
    Path file = Files.createTempFile("jsqlite-wal-ckpt", ".sqlite");
    Files.deleteIfExists(file);
    try (Connection connection = DriverManager.getConnection("jdbc:jsqlite:" + file);
        Statement statement = connection.createStatement()) {
      try (ResultSet mode = statement.executeQuery("PRAGMA journal_mode=WAL")) {
        assertTrue(mode.next());
        assertEquals("wal", mode.getString(1));
      }
      statement.executeUpdate("CREATE TABLE t (id INTEGER PRIMARY KEY, name TEXT)");
      statement.executeUpdate("INSERT INTO t (id, name) VALUES (1, 'ckpt')");
    }
    Path copy = Files.createTempFile("jsqlite-wal-main", ".sqlite");
    Files.copy(file, copy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    Class.forName("org.sqlite.JDBC");
    var source = new org.sqlite.SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + copy);
    try (Connection xerial = source.getConnection();
        Statement statement = xerial.createStatement();
        ResultSet result = statement.executeQuery("SELECT name FROM t WHERE id = 1")) {
      assertTrue(result.next());
      assertEquals("ckpt", result.getString(1));
    }
    Files.deleteIfExists(Path.of(file.toString() + "-wal"));
    Files.deleteIfExists(Path.of(file.toString() + "-shm"));
    Files.deleteIfExists(file);
    Files.deleteIfExists(copy);
  }

  @Test
  void walAutoCheckpointBoundsWalFileSize() throws Exception {
    Path file = Files.createTempFile("jsqlite-wal-autockpt", ".sqlite");
    Files.deleteIfExists(file);
    try (Connection connection = DriverManager.getConnection("jdbc:jsqlite:" + file + "?journal_mode=WAL");
        Statement statement = connection.createStatement()) {
      statement.execute("PRAGMA wal_autocheckpoint = 10");
      try (ResultSet rs = statement.executeQuery("PRAGMA wal_autocheckpoint")) {
        assertTrue(rs.next());
        assertEquals(10L, rs.getLong(1));
      }
      statement.executeUpdate("CREATE TABLE t (id INTEGER PRIMARY KEY, v INTEGER)");
      for (int i = 1; i <= 30; i++) {
        statement.executeUpdate("INSERT INTO t (id, v) VALUES (" + i + ", " + i + ")");
      }
      long walSize = Files.size(Path.of(file.toString() + "-wal"));
      assertTrue(walSize < 100_000, "WAL should stay bounded after auto-checkpoint, was " + walSize);
    }
    try (Connection again = DriverManager.getConnection("jdbc:jsqlite:" + file + "?journal_mode=WAL");
        Statement statement = again.createStatement();
        ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM t")) {
      assertTrue(rs.next());
      assertEquals(30L, rs.getLong(1));
    }
    Files.deleteIfExists(Path.of(file.toString() + "-wal"));
    Files.deleteIfExists(Path.of(file.toString() + "-shm"));
    Files.deleteIfExists(file);
  }

  @Test
  void compositeUniqueIndexSurvivesDeletesAndReopen() throws Exception {
    Path file = Files.createTempFile("jsqlite-uniq-del", ".sqlite");
    Files.deleteIfExists(file);
    try (Connection conn = DriverManager.getConnection("jdbc:jsqlite:" + file + "?journal_mode=WAL");
        Statement st = conn.createStatement()) {
      st.executeUpdate("CREATE TABLE care_link (caregiver_id INTEGER NOT NULL, user_id INTEGER NOT NULL, UNIQUE (caregiver_id, user_id))");
      st.executeUpdate("INSERT INTO care_link VALUES (1, 10)");
      st.executeUpdate("INSERT INTO care_link VALUES (1, 20)");
      st.executeUpdate("INSERT INTO care_link VALUES (1, 30)");
      st.executeUpdate("INSERT INTO care_link VALUES (2, 10)");
    }
    try (Connection conn = DriverManager.getConnection("jdbc:jsqlite:" + file + "?journal_mode=WAL");
        Statement st = conn.createStatement()) {
      // Re-inserting existing pair must still be blocked / ignored after reopen
      st.executeUpdate("INSERT OR IGNORE INTO care_link VALUES (1, 20)");
      try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM care_link")) {
        assertTrue(rs.next());
        assertEquals(4L, rs.getLong(1));
      }
      // Multi-row delete via indexed column
      st.executeUpdate("DELETE FROM care_link WHERE caregiver_id = 1");
      try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM care_link")) {
        assertTrue(rs.next());
        assertEquals(1L, rs.getLong(1));
      }
      // Re-inserting previously deleted pair must succeed, and duplicate must fail
      st.executeUpdate("INSERT INTO care_link VALUES (1, 20)");
      assertThrows(java.sql.SQLException.class, () -> st.executeUpdate("INSERT INTO care_link VALUES (1, 20)"));
    }
    Files.deleteIfExists(Path.of(file.toString() + "-wal"));
    Files.deleteIfExists(Path.of(file.toString() + "-shm"));
    Files.deleteIfExists(file);
  }

  private static boolean xerialPresent() {
    try {
      Class.forName("org.sqlite.JDBC");
      return true;
    } catch (ClassNotFoundException ex) {
      return false;
    }
  }
}
