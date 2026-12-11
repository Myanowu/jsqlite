namespace Myano.Jsqlite;

public sealed record Row
{
    public IReadOnlyList<string> Columns { get; }
    public IReadOnlyList<object?> Values { get; }

    public Row(IReadOnlyList<string> columns, IReadOnlyList<object?> values)
    {
        Columns = columns.ToArray();
        Values = values.ToArray();
    }
}
