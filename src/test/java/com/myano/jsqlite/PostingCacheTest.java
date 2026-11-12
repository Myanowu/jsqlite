package com.myano.jsqlite;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.myano.jsqlite.store.RatioAutoIndex;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Comparator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Ratio postings on sidecar tables persist to {@code {db}.ratio-idx/{Table}.{Column}.posting} and
 * replay across process restarts instead of rescanning the sidecar btree; mutation invalidates.
 */
class PostingCacheTest {
  private long savedRows;
  private int savedRatio;

  @BeforeEach
  void lowerThresholds() {
    savedRows = RatioAutoIndex.minRows;
    savedRatio = RatioAutoIndex.minRatio;
    RatioAutoIndex.configure(1_000, 10);
  }

  @AfterEach
  void restoreThresholds() {
    RatioAutoIndex.configure(savedRows, savedRatio);
  }

  @Test
  void multiEqualitySeekPrefersHighDistinctRatioWinner() throws Exception {
    Path file = Files.createTempFile("jsqlite-posting-multi", ".jsqlite");
    Files.deleteIfExists(file);
    Path metaDir = Path.of(file.toAbsolutePath().normalize() + ".ratio-idx");
    Path sidecarDir = Path.of(file.toAbsolutePath().normalize() + ".sidecars");
    try {
      try (Connection connection = DriverManager.getConnection("jdbc:jsqlite:" + file);
          Statement statement = connection.createStatement()) {
        statement.executeUpdate("CREATE TABLE t (id INTEGER PRIMARY KEY, grp TEXT, note TEXT)");
        connection.setAutoCommit(false);
        for (int i = 1; i <= 5000; i++) {
          // grp: 200 distinct (ratio 25, distinct >= 100 → preferred for multi-equality seeks)
          statement.executeUpdate(
              "INSERT INTO t (id, grp, note) VALUES ("
                  + i
                  + ", 'G"
                  + (i % 200)
                  + "', 'n"
                  + i
                  + "')");
        }
        connection.commit();
      }
      Database.splitTable(file, "t");
      try (Connection connection = DriverManager.getConnection("jdbc:jsqlite:" + file);
          Statement statement = connection.createStatement()) {
        statement.execute("PRAGMA jsqlite_analyze(t)");
      }

      // Fresh open: multi-equality must seek the high-distinct grp winner (persistable posting),
      // not build a throwaway composite auto-index.
      try (Connection connection = DriverManager.getConnection("jdbc:jsqlite:" + file);
          Statement statement = connection.createStatement();
          ResultSet rs =
              statement.executeQuery("SELECT id FROM t WHERE note = 'n3' AND grp = 'G3'")) {
        assertTrue(rs.next());
        assertEquals(3L, rs.getLong(1));
        assertFalse(rs.next());
      }
      assertTrue(
          Files.isRegularFile(metaDir.resolve("t.grp.posting")),
          "multi-equality seek should build + persist the single-column winner posting");
    } finally {
      deleteRecursive(metaDir);
      deleteRecursive(sidecarDir);
      Files.deleteIfExists(file);
    }
  }

  @Test
  void lowDistinctEqualitiesUsePersistentCompositePosting() throws Exception {
    Path file = Files.createTempFile("jsqlite-posting-composite", ".jsqlite");
    Files.deleteIfExists(file);
    Path metaDir = Path.of(file.toAbsolutePath().normalize() + ".ratio-idx");
    Path sidecarDir = Path.of(file.toAbsolutePath().normalize() + ".sidecars");
    try {
      try (Connection connection = DriverManager.getConnection("jdbc:jsqlite:" + file);
          Statement statement = connection.createStatement()) {
        statement.executeUpdate("CREATE TABLE t (id INTEGER PRIMARY KEY, flag INTEGER, note TEXT)");
        connection.setAutoCommit(false);
        for (int i = 1; i <= 5000; i++) {
          // flag: 2 distinct → ratio winner but below the seek-preference threshold (100),
          // so flag=?+note=? must use the composite auto-index, now persisted.
          statement.executeUpdate(
              "INSERT INTO t (id, flag, note) VALUES (" + i + ", " + (i % 2) + ", 'n" + i + "')");
        }
        connection.commit();
      }
      Database.splitTable(file, "t");
      try (Connection connection = DriverManager.getConnection("jdbc:jsqlite:" + file);
          Statement statement = connection.createStatement()) {
        statement.execute("PRAGMA jsqlite_analyze(t)");
      }

      Path posting = metaDir.resolve("t.flag+note.posting");
      try (Connection connection = DriverManager.getConnection("jdbc:jsqlite:" + file);
          Statement statement = connection.createStatement();
          ResultSet rs =
              statement.executeQuery("SELECT id FROM t WHERE flag = 0 AND note = 'n4'")) {
        assertTrue(rs.next());
        assertEquals(4L, rs.getLong(1));
        assertFalse(rs.next());
      }
      assertTrue(
          Files.isRegularFile(posting),
          "composite auto-index posting should persist to " + posting.getFileName());

      // Fresh open: composite replayed from disk must produce identical results.
      try (Connection connection = DriverManager.getConnection("jdbc:jsqlite:" + file);
          Statement statement = connection.createStatement();
          ResultSet rs =
              statement.executeQuery("SELECT COUNT(*) FROM t WHERE flag = 1 AND note = 'n7'")) {
        assertTrue(rs.next());
        assertEquals(1L, rs.getLong(1));
      }
    } finally {
      deleteRecursive(metaDir);
      deleteRecursive(sidecarDir);
      Files.deleteIfExists(file);
    }
  }

  @Test
  void indexSeekAppliesResidualRangeAcrossPosting() throws Exception {
    Path file = Files.createTempFile("jsqlite-posting-residual", ".jsqlite");
    Files.deleteIfExists(file);
    Path metaDir = Path.of(file.toAbsolutePath().normalize() + ".ratio-idx");
    Path sidecarDir = Path.of(file.toAbsolutePath().normalize() + ".sidecars");
    try {
      try (Connection connection = DriverManager.getConnection("jdbc:jsqlite:" + file);
          Statement statement = connection.createStatement()) {
        statement.executeUpdate("CREATE TABLE t (id INTEGER PRIMARY KEY, flag INTEGER, note TEXT)");
        connection.setAutoCommit(false);
        for (int i = 1; i <= 5000; i++) {
          statement.executeUpdate(
              "INSERT INTO t (id, flag, note) VALUES (" + i + ", " + (i % 2) + ", 'n" + i + "')");
        }
        connection.commit();
      }
      Database.splitTable(file, "t");
      try (Connection connection = DriverManager.getConnection("jdbc:jsqlite:" + file);
          Statement statement = connection.createStatement()) {
        statement.execute("PRAGMA jsqlite_analyze(t)");
      }

      try (Connection connection = DriverManager.getConnection("jdbc:jsqlite:" + file);
          Statement statement = connection.createStatement()) {
        // Winner seek (flag posting) + residual range: early posting entries fail `id > 4990`,
        // later ones match. A residual failure must advance the loop, not end the query
        // (regression: GLJrnHed Company+BookID seek with JEDate range returned 0 rows).
        try (ResultSet rs =
            statement.executeQuery("SELECT id FROM t WHERE flag = 0 AND id > 4990 ORDER BY id")) {
          long[] expected = {4992, 4994, 4996, 4998, 5000};
          for (long want : expected) {
            assertTrue(rs.next(), "expected row id=" + want);
            assertEquals(want, rs.getLong(1));
          }
          assertFalse(rs.next());
        }
        // Composite seek (flag+note) + residual range.
        try (ResultSet rs =
            statement.executeQuery("SELECT id FROM t WHERE flag = 0 AND note = 'n10' AND id > 5")) {
          assertTrue(rs.next());
          assertEquals(10L, rs.getLong(1));
          assertFalse(rs.next());
        }
        // Residual that matches nothing must still return cleanly.
        try (ResultSet rs =
            statement.executeQuery("SELECT id FROM t WHERE flag = 0 AND id > 5000")) {
          assertFalse(rs.next());
        }
      }
    } finally {
      deleteRecursive(metaDir);
      deleteRecursive(sidecarDir);
      Files.deleteIfExists(file);
    }
  }

  @Test
  void sidecarPostingPersistsAcrossOpensAndInvalidatesOnWrite() throws Exception {
    Path file = Files.createTempFile("jsqlite-posting-cache", ".jsqlite");
    Files.deleteIfExists(file);
    Path metaDir = Path.of(file.toAbsolutePath().normalize() + ".ratio-idx");
    Path sidecarDir = Path.of(file.toAbsolutePath().normalize() + ".sidecars");
    try {
      try (Connection connection = DriverManager.getConnection("jdbc:jsqlite:" + file);
          Statement statement = connection.createStatement()) {
        statement.executeUpdate("CREATE TABLE t (id INTEGER PRIMARY KEY, grp TEXT, note TEXT)");
        connection.setAutoCommit(false);
        for (int i = 1; i <= 5000; i++) {
          statement.executeUpdate(
              "INSERT INTO t (id, grp, note) VALUES (" + i + ", 'G" + (i % 5) + "', 'n" + i + "')");
        }
        connection.commit();
      }
      Database.splitTable(file, "t");

      // Session 1: analyze writes winner meta (.ratio-cols).
      try (Connection connection = DriverManager.getConnection("jdbc:jsqlite:" + file);
          Statement statement = connection.createStatement()) {
        statement.execute("PRAGMA jsqlite_analyze(t)");
      }

      // Session 2: first seek builds the posting from the sidecar and persists it.
      try (Connection connection = DriverManager.getConnection("jdbc:jsqlite:" + file);
          Statement statement = connection.createStatement();
          ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM t WHERE grp = 'G1'")) {
        assertTrue(rs.next());
        assertEquals(1000L, rs.getLong(1));
      }
      Path posting = metaDir.resolve("t.grp.posting");
      assertTrue(Files.isRegularFile(posting), "posting file should persist after first seek");

      // Session 3: replayed posting must produce identical results.
      try (Connection connection = DriverManager.getConnection("jdbc:jsqlite:" + file);
          Statement statement = connection.createStatement()) {
        try (ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM t WHERE grp = 'G1'")) {
          assertTrue(rs.next());
          assertEquals(1000L, rs.getLong(1));
        }
        // Mutation drops the persisted posting (row ordinals change on rewrite).
        statement.executeUpdate("INSERT INTO t (id, grp, note) VALUES (9001, 'G1', 'new')");
        try (ResultSet rs = statement.executeQuery("SELECT COUNT(*) FROM t WHERE grp = 'G1'")) {
          assertTrue(rs.next());
          assertEquals(1001L, rs.getLong(1));
        }
        assertFalse(Files.exists(posting), "mutation must invalidate the persisted posting");
      }
    } finally {
      deleteRecursive(metaDir);
      deleteRecursive(sidecarDir);
      Files.deleteIfExists(file);
    }
  }

  private static void deleteRecursive(Path dir) throws Exception {
    if (!Files.exists(dir)) {
      return;
    }
    try (var paths = Files.walk(dir)) {
      paths.sorted(Comparator.reverseOrder())
          .forEach(
              p -> {
                try {
                  Files.deleteIfExists(p);
                } catch (Exception ignored) {
                }
              });
    }
  }
}
