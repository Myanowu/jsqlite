namespace Myano.Jsqlite.Store;

public sealed record TableInfo(
    string Name,
    IReadOnlyList<Column> Columns,
    int RowCount,
    string? Sql,
    IReadOnlyList<string> PrimaryKey)
{
    public TableInfo(string name, IReadOnlyList<Column> columns, int rowCount)
        : this(name, columns, rowCount, null, Array.Empty<string>()) {}

    public string Name { get; init; } = Name ?? throw new ArgumentNullException(nameof(Name));

    public IReadOnlyList<Column> Columns { get; init; } = Columns.ToArray();

    public int RowCount { get; init; } = RowCount < 0 ? throw new ArgumentException("rowCount") : RowCount;

    public IReadOnlyList<string> PrimaryKey { get; init; } = PrimaryKey.ToArray();
}
