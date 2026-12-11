namespace Myano.Jsqlite.Store;

public sealed record Column(
    string Name,
    ColumnType Type,
    bool NotNull,
    bool PrimaryKey,
    bool Autoincrement,
    bool Unique,
    bool HasDefault,
    object? DefaultValue,
    bool DefaultNow)
{
    public Column(string name, ColumnType type)
        : this(name, type, false, false, false, false, false, null, false) {}

    public Column(
        string name,
        ColumnType type,
        bool notNull,
        bool primaryKey,
        bool autoincrement,
        bool unique,
        bool hasDefault,
        object? defaultValue)
        : this(name, type, notNull, primaryKey, autoincrement, unique, hasDefault, defaultValue, false) {}
}
