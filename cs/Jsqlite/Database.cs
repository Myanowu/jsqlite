using System.Globalization;
using System.Text;
using System.Text.Json;
using Myano.Jsqlite.Format;
using Myano.Jsqlite.Sql;
using Myano.Jsqlite.Store;

namespace Myano.Jsqlite;

/// <summary>
/// 打开一个库文件，执行建表、插入、按主键覆盖、删除和等值查询，并在提交时整文件落盘。
/// </summary>
public sealed class Database : IDisposable
{
    private readonly string _path;
    private readonly object _gate = new();
    private readonly Dictionary<string, MemTable> _tables = new(StringComparer.OrdinalIgnoreCase);
    private Dictionary<string, MemTable>? _rollback;
    private bool _inTransaction;
    private bool _disposed;

    private Database(string path) => _path = path;

    public static Database Open(string path)
    {
        if (string.IsNullOrWhiteSpace(path))
        {
            throw new ArgumentException("database path is required", nameof(path));
        }

        var full = Path.GetFullPath(path);
        var dir = Path.GetDirectoryName(full);
        if (!string.IsNullOrEmpty(dir))
        {
            Directory.CreateDirectory(dir);
        }

        var db = new Database(full);
        if (File.Exists(full) && new FileInfo(full).Length > 0)
        {
            db.Load();
        }

        return db;
    }

    public void Execute(string sql, IReadOnlyList<object?>? bindings = null)
    {
        lock (_gate)
        {
            ThrowIfDisposed();
            foreach (var statement in SqlParser.Parse(sql, bindings))
            {
                if (statement is SelectStmt)
                {
                    continue;
                }

                Apply(statement);
            }
        }
    }

    public IReadOnlyList<Row> Query(string sql, IReadOnlyList<object?>? bindings = null)
    {
        lock (_gate)
        {
            ThrowIfDisposed();
            IReadOnlyList<Row>? last = null;
            foreach (var statement in SqlParser.Parse(sql, bindings))
            {
                if (statement is SelectStmt select)
                {
                    last = Select(select);
                }
                else
                {
                    Apply(statement);
                }
            }

            if (last == null)
            {
                throw new SqlException("query has no SELECT");
            }

            return last;
        }
    }

    public void Begin()
    {
        lock (_gate)
        {
            ThrowIfDisposed();
            Apply(new BeginStmt());
        }
    }

    public void Commit()
    {
        lock (_gate)
        {
            ThrowIfDisposed();
            Apply(new CommitStmt());
        }
    }

    public void Rollback()
    {
        lock (_gate)
        {
            ThrowIfDisposed();
            Apply(new RollbackStmt());
        }
    }

    /// <summary>按主键覆盖写入。未出现在 <paramref name="columns"/> 里的列写成空。</summary>
    public int Upsert(string table, IReadOnlyList<string> columns, IEnumerable<IReadOnlyList<object?>> rows)
    {
        lock (_gate)
        {
            ThrowIfDisposed();
            var mem = Require(table);
            var count = 0;
            foreach (var row in rows)
            {
                var values = new object?[columns.Count];
                for (var i = 0; i < columns.Count; i++)
                {
                    values[i] = i < row.Count ? row[i] : null;
                }

                mem.Insert(columns, values, replace: true);
                count++;
            }

            Touch();
            return count;
        }
    }

    public void DeleteAll(string table)
    {
        lock (_gate)
        {
            ThrowIfDisposed();
            Require(table).Clear();
            Touch();
        }
    }

    public int Count(string table)
    {
        lock (_gate)
        {
            ThrowIfDisposed();
            return _tables.TryGetValue(table, out var mem) ? mem.Rows.Count : 0;
        }
    }

    public void Dispose()
    {
        lock (_gate)
        {
            if (_disposed)
            {
                return;
            }

            if (_inTransaction)
            {
                RestoreRollback();
            }

            _disposed = true;
        }
    }

    private void Apply(Statement statement)
    {
        switch (statement)
        {
            case CreateTableStmt create:
                Create(create);
                break;
            case InsertStmt insert:
                Insert(insert);
                break;
            case DeleteStmt delete:
                Require(delete.Table).Clear();
                Touch();
                break;
            case BeginStmt:
                if (_inTransaction)
                {
                    throw new SqlException("transaction already open");
                }

                _rollback = Clone();
                _inTransaction = true;
                break;
            case CommitStmt:
                if (!_inTransaction)
                {
                    throw new SqlException("no transaction");
                }

                _inTransaction = false;
                _rollback = null;
                Persist();
                break;
            case RollbackStmt:
                if (!_inTransaction)
                {
                    throw new SqlException("no transaction");
                }

                RestoreRollback();
                break;
            default:
                throw new SqlException("unsupported statement");
        }
    }

    private void Create(CreateTableStmt create)
    {
        if (_tables.ContainsKey(create.Name))
        {
            if (create.IfNotExists)
            {
                return;
            }

            throw new SqlException("table already exists: " + create.Name);
        }

        _tables[create.Name] = new MemTable(create.Name, create.Columns, BuildSql(create.Name, create.Columns));
        Touch();
    }

    private void Insert(InsertStmt insert)
    {
        var table = Require(insert.Table);
        foreach (var row in insert.Rows)
        {
            table.Insert(insert.Columns, row, insert.Replace);
        }

        Touch();
    }

    private IReadOnlyList<Row> Select(SelectStmt select)
    {
        var table = Require(select.Table);
        var indexes = select.Columns == null
            ? Enumerable.Range(0, table.Columns.Count).ToArray()
            : select.Columns.Select(table.ColumnIndex).ToArray();
        var names = indexes.Select(i => table.Columns[i].Name).ToArray();
        var rows = new List<Row>();
        foreach (var row in table.Rows)
        {
            if (!table.Matches(row, select.Where))
            {
                continue;
            }

            var values = new object?[indexes.Length];
            for (var i = 0; i < indexes.Length; i++)
            {
                values[i] = row[indexes[i]];
            }

            rows.Add(new Row(names, values));
        }

        return rows;
    }

    private MemTable Require(string name)
    {
        if (_tables.TryGetValue(name, out var table))
        {
            return table;
        }

        throw new SqlException("no such table: " + name);
    }

    private void Touch()
    {
        if (!_inTransaction)
        {
            Persist();
        }
    }

    private void RestoreRollback()
    {
        _tables.Clear();
        if (_rollback != null)
        {
            foreach (var pair in _rollback)
            {
                _tables[pair.Key] = pair.Value;
            }
        }

        _rollback = null;
        _inTransaction = false;
    }

    private Dictionary<string, MemTable> Clone()
    {
        var copy = new Dictionary<string, MemTable>(StringComparer.OrdinalIgnoreCase);
        foreach (var pair in _tables)
        {
            copy[pair.Key] = pair.Value.Copy();
        }

        return copy;
    }

    private void Persist()
    {
        var tables = _tables.Values
            .OrderBy(t => t.Name, StringComparer.OrdinalIgnoreCase)
            .Select(table => new MemSnapshot(table.Name, table.Sql, table.Rows))
            .ToList();
        var tmp = _path + ".tmp";
        File.WriteAllBytes(tmp, SqliteFormat.Write(tables));
        File.Move(tmp, _path, overwrite: true);
    }

    private void Load()
    {
        var bytes = File.ReadAllBytes(_path);
        if (bytes.Length > 0 && bytes[0] == (byte)'{')
        {
            LoadJson(Encoding.UTF8.GetString(bytes));
            Persist();
            return;
        }

        LoadSqlite(bytes);
    }

    private void LoadSqlite(byte[] bytes)
    {
        foreach (var table in SqliteFormat.Read(bytes))
        {
            var parsed = SqlParser.Parse(table.Sql, null);
            if (parsed.Count != 1 || parsed[0] is not CreateTableStmt create)
            {
                throw new StorageException("sqlite schema is not a table: " + table.Name);
            }

            var mem = new MemTable(create.Name, create.Columns, table.Sql);
            foreach (var row in table.Rows)
            {
                var values = new object?[create.Columns.Count];
                for (var i = 0; i < values.Length; i++)
                {
                    values[i] = i < row.Length ? row[i] : null;
                }

                mem.Insert(null, values, replace: true);
            }

            _tables[mem.Name] = mem;
        }
    }

    private void LoadJson(string json)
    {
        Snapshot? snapshot;
        try
        {
            snapshot = JsonSerializer.Deserialize<Snapshot>(json);
        }
        catch (Exception ex)
        {
            throw new StorageException("cannot read database " + _path + ": " + ex.Message);
        }

        if (snapshot == null || snapshot.V != 1)
        {
            throw new StorageException("unsupported database " + _path);
        }

        foreach (var table in snapshot.Tables)
        {
            var columns = table.Columns.Select(c => new Column(
                c.Name,
                ParseType(c.Type),
                c.NotNull,
                c.Pk,
                false,
                false,
                false,
                null,
                false)).ToList();
            var mem = new MemTable(table.Name, columns, BuildSql(table.Name, columns));
            foreach (var row in table.Rows)
            {
                var values = new object?[columns.Count];
                for (var i = 0; i < columns.Count; i++)
                {
                    values[i] = i < row.Count ? ReadCell(row[i], columns[i].Type) : null;
                }

                mem.Insert(null, values, replace: true);
            }

            _tables[table.Name] = mem;
        }
    }

    private static ColumnType ParseType(string? type) => (type ?? "").ToLowerInvariant() switch
    {
        "integer" => ColumnType.Integer,
        "real" => ColumnType.Real,
        "blob" => ColumnType.Blob,
        _ => ColumnType.Text
    };

    private static object? ReadCell(JsonElement element, ColumnType type)
    {
        if (element.ValueKind is JsonValueKind.Null or JsonValueKind.Undefined)
        {
            return null;
        }

        if (type == ColumnType.Text)
        {
            return element.ValueKind == JsonValueKind.String ? element.GetString() : element.ToString();
        }

        if (type == ColumnType.Integer)
        {
            if (element.TryGetInt64(out var integer))
            {
                return integer;
            }

            if (element.TryGetDouble(out var real) && real is >= long.MinValue and <= long.MaxValue)
            {
                return (long)real;
            }

            return long.Parse(element.ToString(), CultureInfo.InvariantCulture);
        }

        if (element.TryGetDouble(out var number))
        {
            return number;
        }

        return double.Parse(element.ToString(), CultureInfo.InvariantCulture);
    }

    private static string BuildSql(string name, IReadOnlyList<Column> columns)
    {
        var parts = new string[columns.Count];
        for (var i = 0; i < columns.Count; i++)
        {
            var column = columns[i];
            var type = column.Type switch
            {
                ColumnType.Integer => "INTEGER",
                ColumnType.Real => "REAL",
                ColumnType.Blob => "BLOB",
                _ => "TEXT"
            };
            var text = column.Name + " " + type;
            if (column.PrimaryKey)
            {
                text += " PRIMARY KEY";
            }

            if (column.NotNull)
            {
                text += " NOT NULL";
            }

            parts[i] = text;
        }

        return "CREATE TABLE " + name + " (" + string.Join(", ", parts) + ")";
    }

    private void ThrowIfDisposed()
    {
        if (_disposed)
        {
            throw new ObjectDisposedException(nameof(Database));
        }
    }

    private sealed class MemTable
    {
        internal string Name { get; }
        internal string Sql { get; }
        internal List<Column> Columns { get; }
        internal List<object?[]> Rows { get; } = new();
        private readonly Dictionary<string, int> _pk = new(StringComparer.Ordinal);

        internal MemTable(string name, List<Column> columns, string sql)
        {
            Name = name;
            Columns = columns;
            Sql = sql;
        }

        internal void Clear()
        {
            Rows.Clear();
            _pk.Clear();
        }

        internal int ColumnIndex(string name)
        {
            for (var i = 0; i < Columns.Count; i++)
            {
                if (Columns[i].Name.Equals(name, StringComparison.OrdinalIgnoreCase))
                {
                    return i;
                }
            }

            throw new SqlException("no such column: " + name);
        }

        internal void Insert(IReadOnlyList<string>? columns, object?[] values, bool replace)
        {
            var row = new object?[Columns.Count];
            if (columns == null)
            {
                if (values.Length != Columns.Count)
                {
                    throw new SqlException("value count does not match " + Name);
                }

                for (var i = 0; i < values.Length; i++)
                {
                    row[i] = Coerce(Columns[i], values[i]);
                }
            }
            else
            {
                if (values.Length != columns.Count)
                {
                    throw new SqlException("value count does not match column list");
                }

                for (var i = 0; i < columns.Count; i++)
                {
                    row[ColumnIndex(columns[i])] = Coerce(Columns[ColumnIndex(columns[i])], values[i]);
                }
            }

            for (var i = 0; i < Columns.Count; i++)
            {
                if (Columns[i].NotNull && row[i] == null)
                {
                    throw new SqlException("NOT NULL column " + Columns[i].Name);
                }
            }

            var key = PrimaryKey(row);
            if (key != null && _pk.TryGetValue(key, out var at))
            {
                if (!replace)
                {
                    throw new SqlException("primary key conflict in " + Name);
                }

                Rows[at] = row;
                return;
            }

            if (key != null)
            {
                _pk[key] = Rows.Count;
            }

            Rows.Add(row);
        }

        internal bool Matches(object?[] row, List<(string Column, object? Value)> where)
        {
            foreach (var (column, value) in where)
            {
                var current = row[ColumnIndex(column)];
                var expected = Coerce(Columns[ColumnIndex(column)], value);
                if (!Same(current, expected))
                {
                    return false;
                }
            }

            return true;
        }

        internal MemTable Copy()
        {
            var copy = new MemTable(Name, Columns.ToList(), Sql);
            foreach (var row in Rows)
            {
                copy.Insert(null, row.ToArray(), replace: true);
            }

            return copy;
        }

        private string? PrimaryKey(object?[] row)
        {
            var parts = new List<string>();
            for (var i = 0; i < Columns.Count; i++)
            {
                if (!Columns[i].PrimaryKey)
                {
                    continue;
                }

                parts.Add(row[i]?.ToString() ?? "");
            }

            return parts.Count == 0 ? null : string.Join("\u001f", parts);
        }

        private static object? Coerce(Column column, object? value)
        {
            if (value == null || value is DBNull)
            {
                return null;
            }

            if (column.Type == ColumnType.Text)
            {
                return value is string text
                    ? text
                    : Convert.ToString(value, CultureInfo.InvariantCulture);
            }

            if (column.Type == ColumnType.Integer)
            {
                return value switch
                {
                    long l => l,
                    int i => (long)i,
                    short s => (long)s,
                    double d when d is >= long.MinValue and <= long.MaxValue => (long)d,
                    float f => (long)f,
                    string s => long.Parse(s, CultureInfo.InvariantCulture),
                    _ => Convert.ToInt64(value, CultureInfo.InvariantCulture)
                };
            }

            return value switch
            {
                double d => d,
                float f => (double)f,
                long l => (double)l,
                int i => (double)i,
                string s => double.Parse(s, CultureInfo.InvariantCulture),
                _ => Convert.ToDouble(value, CultureInfo.InvariantCulture)
            };
        }

        private static bool Same(object? left, object? right)
        {
            if (left == null || right == null)
            {
                return left == null && right == null;
            }

            if (left is double ld && right is double rd)
            {
                return ld.Equals(rd);
            }

            if (left is long ll && right is long rl)
            {
                return ll == rl;
            }

            return string.Equals(left.ToString(), right.ToString(), StringComparison.Ordinal);
        }
    }

    private sealed class Snapshot
    {
        public int V { get; set; } = 1;
        public List<TableSnapshot> Tables { get; set; } = new();
    }

    private sealed class TableSnapshot
    {
        public string Name { get; set; } = "";
        public List<ColumnSnapshot> Columns { get; set; } = new();
        public List<List<JsonElement>> Rows { get; set; } = new();
    }

    private sealed class ColumnSnapshot
    {
        public string Name { get; set; } = "";
        public string Type { get; set; } = "text";
        public bool Pk { get; set; }
        public bool NotNull { get; set; }
    }
}
