package com.myano.jsqlite.admin;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecentDatabasesTest {
  @TempDir
  Path dir;

  @Test
  void exitKeepsNewestOpenedFilesAndDropsMissingOnes() throws Exception {
    Path older = dir.resolve("catalog.db");
    Path newer = dir.resolve("day.db");
    Path gone = dir.resolve("missing.db");
    Files.writeString(older, "");
    Files.writeString(newer, "");
    Files.writeString(gone, "");

    Path store = dir.resolve("recent-databases.txt");
    RecentDatabases.write(store, List.of(older, gone));
    Files.delete(gone);
    RecentDatabases.write(store, List.of(newer));

    List<Path> saved = RecentDatabases.read(store);
    assertEquals(List.of(newer.toAbsolutePath().normalize(), older.toAbsolutePath().normalize()), saved);
    assertTrue(saved.stream().noneMatch(path -> path.endsWith("missing.db")));
  }
}
