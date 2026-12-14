package com.myano.jsqlite.admin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Paths of sqlite files opened in DbAdmin, kept across exits. Newest first. */
final class RecentDatabases {
  static final int LIMIT = 20;

  private RecentDatabases() {}

  static Path file() {
    return Path.of(System.getProperty("user.home"), ".jsqlite", "recent-databases.txt");
  }

  static List<Path> load() {
    return read(file());
  }

  /** Merge this run's files in front of the saved list and write them. */
  static void save(List<Path> openedThisSession) {
    write(file(), openedThisSession);
  }

  /** Recent files, then any in-memory databases from this run. */
  static List<Path> choices(AdminSession session) {
    LinkedHashMap<Path, Path> order = new LinkedHashMap<>();
    for (Path path : session.recentFiles()) {
      addFile(order, path);
    }
    for (Path path : load()) {
      addFile(order, path);
    }
    for (Path path : session.databases()) {
      if (!Files.isRegularFile(path)) {
        order.putIfAbsent(path, path);
      }
    }
    return List.copyOf(order.values());
  }

  static List<Path> read(Path store) {
    if (store == null || !Files.isRegularFile(store)) {
      return List.of();
    }
    try {
      List<Path> paths = new ArrayList<>();
      for (String line : Files.readAllLines(store, StandardCharsets.UTF_8)) {
        String text = line.trim();
        if (text.isEmpty() || text.startsWith("#")) {
          continue;
        }
        try {
          Path path = Path.of(text).toAbsolutePath().normalize();
          if (Files.isRegularFile(path) && !paths.contains(path)) {
            paths.add(path);
          }
        } catch (InvalidPathException ignored) {
          // Skip a corrupt line.
        }
      }
      return paths;
    } catch (IOException ex) {
      return List.of();
    }
  }

  static void write(Path store, List<Path> openedThisSession) {
    if (store == null) {
      return;
    }
    LinkedHashMap<Path, Path> order = new LinkedHashMap<>();
    if (openedThisSession != null) {
      for (Path path : openedThisSession) {
        addFile(order, path);
      }
    }
    for (Path path : read(store)) {
      addFile(order, path);
    }
    try {
      Path parent = store.getParent();
      if (parent != null) {
        Files.createDirectories(parent);
      }
      StringBuilder body = new StringBuilder();
      int kept = 0;
      for (Path path : order.values()) {
        if (kept >= LIMIT) {
          break;
        }
        body.append(path.toString()).append('\n');
        kept++;
      }
      Files.writeString(store, body.toString(), StandardCharsets.UTF_8);
    } catch (IOException ignored) {
      // Recent list is best-effort; closing admin still proceeds.
    }
  }

  private static void addFile(Map<Path, Path> order, Path path) {
    if (path == null || !Files.isRegularFile(path)) {
      return;
    }
    Path key = path.toAbsolutePath().normalize();
    order.putIfAbsent(key, key);
  }
}
