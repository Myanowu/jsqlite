namespace Myano.Jsqlite.Store;

public abstract record TableConstraint;

public sealed record PrimaryKeyConstraint(IReadOnlyList<string> Columns) : TableConstraint
{
    public IReadOnlyList<string> Columns { get; init; } = Columns.ToArray();
}

public sealed record UniqueConstraint(IReadOnlyList<string> Columns) : TableConstraint
{
    public IReadOnlyList<string> Columns { get; init; } = Columns.ToArray();
}

public sealed record ForeignKeyConstraint(string Column, string RefTable, string RefColumn) : TableConstraint;
