namespace Myano.Jsqlite.Store;

public sealed record IndexDef(
    string Name,
    string Table,
    IReadOnlyList<string> Columns,
    bool Unique,
    string? PartialColumn,
    string? Sql)
{
    public IndexDef(
        string name,
        string table,
        IReadOnlyList<string> columns,
        bool unique,
        string? partialColumn)
        : this(name, table, columns, unique, partialColumn, null) {}

    public IReadOnlyList<string> Columns { get; init; } = Columns.ToArray();
}
