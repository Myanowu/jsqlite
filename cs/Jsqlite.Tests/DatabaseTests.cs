using Myano.Jsqlite;
using Xunit;

namespace Myano.Jsqlite.Tests;

public class DatabaseTests
{
    [Fact]
    public void CreateInsertAndReopen()
    {
        var path = TempPath();
        using (var db = Database.Open(path))
        {
            db.Execute("""
                CREATE TABLE product (
                    product_id TEXT PRIMARY KEY,
                    name TEXT,
                    multiplier REAL
                );
                INSERT INTO product (product_id, name, multiplier) VALUES (?, ?, ?);
                """, new object?[] { "cu", "铜", 5.0 });
            var rows = db.Query("SELECT name, multiplier FROM product WHERE product_id = ?", new object?[] { "cu" });
            Assert.Equal("铜", rows[0].Values[0]);
            Assert.Equal(5.0, rows[0].Values[1]);
        }

        using var again = Database.Open(path);
        var saved = again.Query("SELECT name FROM product WHERE product_id = ?", new object?[] { "cu" });
        Assert.Equal("铜", saved[0].Values[0]);
        var header = new byte[16];
        using (var stream = File.OpenRead(path))
        {
            Assert.Equal(16, stream.Read(header, 0, 16));
        }

        Assert.Equal("SQLite format 3\0", System.Text.Encoding.ASCII.GetString(header));
    }

    [Fact]
    public void OldJsonFileIsRewrittenAsSqlite()
    {
        var path = TempPath();
        File.WriteAllText(path, """
            {"V":1,"Tables":[{"Name":"product","Columns":[{"Name":"product_id","Type":"text","Pk":true,"NotNull":false},{"Name":"name","Type":"text","Pk":false,"NotNull":false}],"Rows":[["cu","铜"]]}]}
            """);
        using (var db = Database.Open(path))
        {
            var rows = db.Query("SELECT name FROM product WHERE product_id = 'cu'");
            Assert.Equal("铜", rows[0].Values[0]);
        }

        var header = new byte[16];
        using (var stream = File.OpenRead(path))
        {
            Assert.Equal(16, stream.Read(header, 0, 16));
        }

        Assert.Equal("SQLite format 3\0", System.Text.Encoding.ASCII.GetString(header));
    }

    [Fact]
    public void LongTextUsesOverflowPages()
    {
        var path = TempPath();
        var text = new string('甲', 4000);
        using (var db = Database.Open(path))
        {
            db.Execute("CREATE TABLE app_setting (key TEXT PRIMARY KEY, value TEXT)");
            db.Execute("INSERT INTO app_setting (key, value) VALUES (?, ?)", new object?[] { "config_json", text });
        }

        using var again = Database.Open(path);
        var rows = again.Query("SELECT value FROM app_setting WHERE key = ?", new object?[] { "config_json" });
        Assert.Equal(text, rows[0].Values[0]);
    }

    [Fact]
    public void InsertOrReplaceUpdatesTheSameKey()
    {
        using var db = Database.Open(TempPath());
        db.Execute("CREATE TABLE fut_quote (contract_id TEXT PRIMARY KEY, last REAL)");
        db.Execute("INSERT INTO fut_quote (contract_id, last) VALUES ('cu2601', 100)");
        db.Execute("INSERT OR REPLACE INTO fut_quote (contract_id, last) VALUES ('cu2601', 120)");
        var rows = db.Query("SELECT last FROM fut_quote WHERE contract_id = 'cu2601'");
        Assert.Single(rows);
        Assert.Equal(120.0, rows[0].Values[0]);
    }

    [Fact]
    public void RollbackKeepsThePreviousSnapshot()
    {
        var path = TempPath();
        using var db = Database.Open(path);
        db.Execute("CREATE TABLE app_setting (key TEXT PRIMARY KEY, value TEXT)");
        db.Execute("INSERT INTO app_setting (key, value) VALUES ('theme', 'ocean')");
        db.Begin();
        db.Execute("INSERT OR REPLACE INTO app_setting (key, value) VALUES ('theme', 'dark')");
        db.Rollback();
        var rows = db.Query("SELECT value FROM app_setting WHERE key = ?", new object?[] { "theme" });
        Assert.Equal("ocean", rows[0].Values[0]);

        using var again = Database.Open(path);
        var saved = again.Query("SELECT value FROM app_setting WHERE key = 'theme'");
        Assert.Equal("ocean", saved[0].Values[0]);
    }

    [Fact]
    public void UpsertReplacesByPrimaryKey()
    {
        using var db = Database.Open(TempPath());
        db.Execute("CREATE TABLE trade_day (trade_date TEXT PRIMARY KEY)");
        db.Upsert("trade_day", new[] { "trade_date" }, new[] { new object?[] { "20261211" }, new object?[] { "20261211" } });
        Assert.Equal(1, db.Count("trade_day"));
        db.DeleteAll("trade_day");
        Assert.Equal(0, db.Count("trade_day"));
    }

    private static string TempPath()
    {
        var dir = Path.Combine(Path.GetTempPath(), "jsqlite-tests");
        Directory.CreateDirectory(dir);
        return Path.Combine(dir, Guid.NewGuid().ToString("N") + ".db");
    }
}
