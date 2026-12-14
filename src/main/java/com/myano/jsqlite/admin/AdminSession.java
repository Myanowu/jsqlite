package com.myano.jsqlite.admin;

import com.myano.jsqlite.Database;
import com.myano.jsqlite.Row;
import com.myano.jsqlite.SqlException;
import com.myano.jsqlite.format.SqliteReader;
import com.myano.jsqlite.sql.Ast.Compound;
import com.myano.jsqlite.sql.Ast.Join;
import com.myano.jsqlite.sql.Ast.Pragma;
import com.myano.jsqlite.sql.Ast.Select;
import com.myano.jsqlite.sql.Ast.SelectItem;
import com.myano.jsqlite.sql.Ast.Star;
import com.myano.jsqlite.sql.Ast.Statement;
import com.myano.jsqlite.sql.Labels;
import com.myano.jsqlite.sql.Parser;
import com.myano.jsqlite.store.Column;
import com.myano.jsqlite.store.IndexDef;
import com.myano.jsqlite.store.RatioAutoIndex;
import com.myano.jsqlite.store.TableInfo;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class AdminSession implements AutoCloseable {
  private final Parser parser = new Parser();
  private final Map<Path, Database> kept = new LinkedHashMap<>();
  /** Sqlite files opened this run, most recent first. Flushed when admin exits. */
  private final List<Path> openedFiles = new ArrayList<>();
  private Database database;

  public void create(Path path) {
    Objects.requireNonNull(path, "path");
    if (kept.containsKey(path)) {
      throw new SqlException("資料庫已經存在：" + path);
    }
    if (SqliteReader.isDatabase(path)) {
      throw new SqlException("這個 sqlite3 檔已經存在，請用「打開資料庫」：" + path);
    }
    Database created = Database.open(path);
    kept.put(path, created);
    database = created;
    touchFile(path);
  }

  public void open(Path path) {
    Objects.requireNonNull(path, "path");
    if (SqliteReader.isDatabase(path)) {
      Database opened = Database.open(path);
      Database previous = kept.put(path, opened);
      if (previous != null) {
        previous.close();
      }
      database = opened;
      touchFile(path);
      return;
    }
    Database existing = kept.get(path);
    if (existing == null) {
      throw new SqlException("找不到資料庫 " + path + "。這個階段的資料只在這次執行的記憶體裡，還不能從檔案讀回來。");
    }
    database = existing;
  }

  public boolean readOnly() {
    return database != null && database.readOnly();
  }

  public List<Path> databases() {
    return List.copyOf(kept.keySet());
  }

  /** Sqlite files opened this run, most recent first. */
  public List<Path> recentFiles() {
    return List.copyOf(openedFiles);
  }

  public boolean isOpen() {
    return database != null;
  }

  public Path path() {
    return require().path();
  }

  public List<TableInfo> tables() {
    return require().tables();
  }

  /** Live row count (file-backed tables included). Prefer this over {@link TableInfo#rowCount()}. */
  public int rowCount(String tableName) {
    return require().rowCount(tableName);
  }

  /** Distinct counts for ratio-index winner columns; empty when the table has none. */
  public java.util.Map<String, Integer> ratioGroupCounts(String tableName) {
    return require().ratioGroupCounts(tableName);
  }

  public List<IndexDef> indexes() {
    return require().indexes();
  }

  public String createTable(String name, List<Column> columns) {
    String sql = SqlForms.createTable(name, columns);
    run(sql);
    return sql;
  }

  public String insertRow(String table, List<Object> values) {
    String sql = SqlForms.insert(table, values);
    run(sql);
    return sql;
  }

  public void redefineTable(
      String table,
      String newName,
      List<Column> columns,
      int[] source,
      List<String> primaryKey) {
    String sql = SqlForms.create(new TableInfo(newName, columns, 0, null, primaryKey));
    require().redefineTable(table, newName, columns, source, primaryKey, sql);
  }

  public void updateRow(String table, List<Object> original, List<Object> values) {
    require().updateRow(table, original, values);
  }

  public void deleteRows(String table, List<List<Object>> rows) {
    require().deleteRows(table, rows);
  }

  public ScriptResult run(String sql) {
    Database current = require();
    if (sql == null || sql.isBlank()) {
      throw new SqlException("empty SQL");
    }
    Statement statement = parser.parse(sql);
    if (statement instanceof Select || statement instanceof Compound) {
      List<Row> rows = current.query(sql);
      Select heading = statement instanceof Select select
          ? select
          : ((Compound) statement).arms().get(0);
      List<String> columns = rows.isEmpty() ? outputColumns(current, heading) : rows.get(0).columns();
      return ScriptResult.query(columns, rows);
    }
    if (statement instanceof Pragma) {
      Database.Outcome outcome = current.run(sql);
      if (outcome.updateCount() < 0) {
        return ScriptResult.query(outcome.columns(), outcome.rows());
      }
      return ScriptResult.executed();
    }
    current.execute(sql);
    return ScriptResult.executed();
  }

  public String journalMode() {
    return require().journalMode();
  }

  public long busyTimeout() {
    return require().busyTimeout();
  }

  public boolean foreignKeys() {
    return require().foreignKeys();
  }

  public boolean bulkLoad() {
    return require().bulkLoad();
  }

  public long ratioMinRows() {
    return RatioAutoIndex.minRows;
  }

  public int ratioMinRatio() {
    return RatioAutoIndex.minRatio;
  }

  public void applySettings(
      String journalMode,
      long busyTimeout,
      boolean foreignKeys,
      boolean bulkLoad,
      long ratioMinRows,
      int ratioMinRatio) {
    Database current = require();
    // In-memory libraries start as journal_mode=memory; PRAGMA only accepts delete/wal.
    if (journalMode != null && !"memory".equalsIgnoreCase(journalMode)) {
      current.run("PRAGMA journal_mode=" + journalMode);
    }
    current.run("PRAGMA busy_timeout=" + busyTimeout);
    current.run("PRAGMA foreign_keys=" + (foreignKeys ? "ON" : "OFF"));
    current.run("PRAGMA bulk_load=" + (bulkLoad ? "ON" : "OFF"));
    current.run("PRAGMA jsqlite_ratio_index(" + ratioMinRows + ")=" + ratioMinRatio);
  }

  public ScriptResult walCheckpoint(String mode) {
    return run("PRAGMA wal_checkpoint(" + mode + ")");
  }

  public void closeDatabase() {
    database = null;
  }

  @Override
  public void close() {
    database = null;
    for (Database stored : kept.values()) {
      stored.close();
    }
    kept.clear();
  }

  private void touchFile(Path path) {
    if (path == null || !Files.isRegularFile(path)) {
      return;
    }
    Path key = path.toAbsolutePath().normalize();
    openedFiles.remove(key);
    openedFiles.add(0, key);
  }

  private Database require() {
    if (database == null) {
      throw new IllegalStateException("尚未開啟資料庫");
    }
    return database;
  }

  private List<String> outputColumns(Database current, Select select) {
    if (select.items().size() == 1 && select.items().get(0) instanceof Star) {
      List<String> names = new ArrayList<>();
      addStar(current, names, select.table());
      for (Join join : select.joins()) {
        addStar(current, names, join.table());
      }
      return names;
    }
    List<String> names = new ArrayList<>();
    for (SelectItem item : select.items()) {
      names.add(Labels.item(item));
    }
    return names;
  }

  private void addStar(Database current, List<String> names, String tableName) {
    if (tableName == null) {
      return;
    }
    for (TableInfo table : current.tables()) {
      if (table.name().equalsIgnoreCase(tableName)) {
        for (Column column : table.columns()) {
          names.add(column.name());
        }
        return;
      }
    }
  }
}
