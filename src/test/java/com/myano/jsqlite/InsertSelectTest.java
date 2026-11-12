package com.myano.jsqlite;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.myano.jsqlite.sql.Ast.ExpressionItem;
import com.myano.jsqlite.sql.Ast.Insert;
import com.myano.jsqlite.sql.Ast.LeftExpr;
import com.myano.jsqlite.sql.Ast.Now;
import com.myano.jsqlite.sql.Ast.RtrimExpr;
import com.myano.jsqlite.sql.Ast.Select;
import com.myano.jsqlite.sql.Parser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class InsertSelectTest {

  @TempDir Path dir;

  @Test
  void parsesInsertSelectAndSqlServerStringFns() {
    Parser parser = new Parser();
    Insert insert =
        assertInstanceOf(
            Insert.class,
            parser.parse(
                """
                INSERT INTO dest (a, b, c, d)
                SELECT LEFT(RTRIM(m.name), 3), -m.amt, GETDATE(), m.id
                  FROM src m
                 WHERE m.flag = 0
                   AND NOT EXISTS (SELECT 1 FROM dest d WHERE d.id = m.id)
                """));
    assertTrue(insert.isSelect());
    assertEquals(List.of("a", "b", "c", "d"), insert.columns());
    Select select = insert.select();
    assertEquals("src", select.table());
    assertInstanceOf(LeftExpr.class, ((ExpressionItem) select.items().get(0)).expr());
    assertInstanceOf(Now.class, ((ExpressionItem) select.items().get(2)).expr());
    assertInstanceOf(
        RtrimExpr.class, ((LeftExpr) ((ExpressionItem) select.items().get(0)).expr()).value());
  }

  @Test
  void correlatedExistsUsesIndexInsteadOfFullScan() throws Exception {
    Path db = dir.resolve("exists-seek.jsqlite");
    Files.createFile(db);
    try (Database database = Database.open(db)) {
      database.execute("CREATE TABLE outer_t (id INTEGER, k TEXT)");
      database.execute("CREATE TABLE inner_t (id INTEGER, k TEXT, PRIMARY KEY (id, k))");
      for (int i = 0; i < 5000; i++) {
        database.execute("INSERT INTO inner_t VALUES (?, ?)", (long) i, "x" + i);
      }
      database.execute("INSERT INTO outer_t VALUES (42, 'x42')");
      database.execute("INSERT INTO outer_t VALUES (99, 'missing')");
      long t0 = System.currentTimeMillis();
      List<Row> rows =
          database
              .run(
                  """
                  SELECT o.id FROM outer_t o
                   WHERE EXISTS (
                     SELECT 1 FROM inner_t i WHERE i.id = o.id AND i.k = o.k
                   )
                  """)
              .rows();
      long ms = System.currentTimeMillis() - t0;
      assertEquals(1, rows.size());
      assertEquals(42L, ((Number) rows.get(0).values().get(0)).longValue());
      assertTrue(ms < 5_000, "correlated EXISTS should seek, took " + ms + "ms");
    }
  }

  @Test
  void insertSelectCopiesWithUnaryMinusLeftRtrimGetdateAndNotExists() throws Exception {
    Path db = dir.resolve("insert-select.jsqlite");
    Files.createFile(db);
    try (Database database = Database.open(db)) {
      database.execute("CREATE TABLE src (id INTEGER, name TEXT, amt REAL, flag INTEGER)");
      database.execute("CREATE TABLE dest (id INTEGER, label TEXT, credit REAL, stamped TEXT)");
      database.execute("INSERT INTO src VALUES (1, 'ABC   ', -12.5, 0)");
      database.execute("INSERT INTO src VALUES (2, 'XYZ   ', -3, 0)");
      database.execute("INSERT INTO src VALUES (3, 'SKIP  ', -1, 1)");
      database.execute("INSERT INTO dest VALUES (2, 'keep', 0, 'old')");

      Database.Outcome out =
          database.run(
              """
              INSERT INTO dest (id, label, credit, stamped)
              SELECT m.id,
                     LEFT(RTRIM(m.name), 3),
                     CASE WHEN m.amt < 0 THEN -m.amt ELSE 0 END,
                     GETDATE()
                FROM src m
               WHERE m.flag = 0
                 AND NOT EXISTS (SELECT 1 FROM dest d WHERE d.id = m.id)
              """);
      assertEquals(1, out.updateCount());

      List<Row> rows = database.run("SELECT id, label, credit FROM dest ORDER BY id").rows();
      assertEquals(2, rows.size());
      assertEquals(1L, ((Number) rows.get(0).values().get(0)).longValue());
      assertEquals("ABC", rows.get(0).values().get(1));
      assertEquals(12.5d, ((Number) rows.get(0).values().get(2)).doubleValue(), 1e-9);
      assertEquals(2L, ((Number) rows.get(1).values().get(0)).longValue());
      assertEquals("keep", rows.get(1).values().get(1));
    }
  }
}
