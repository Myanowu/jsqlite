using Myano.Jsqlite.Store;

namespace Myano.Jsqlite.Sql;

public static class Ast
{
    public abstract record Statement;

    public sealed record DropTable(string Name, bool IfExists) : Statement;

    public sealed record Shutdown : Statement;

    /// <summary>argument 是 table_info 的表名。value 是賦值形式的右方。兩者都空則是查詢。</summary>
    public sealed record Pragma(string Name, string? Argument, string? Value) : Statement;

    public sealed record CreateTable(
        string Name,
        bool IfNotExists,
        IReadOnlyList<Column> Columns,
        IReadOnlyList<TableConstraint> Constraints) : Statement
    {
        public IReadOnlyList<Column> Columns { get; init; } = Columns.ToArray();
        public IReadOnlyList<TableConstraint> Constraints { get; init; } = Constraints.ToArray();
    }

    public sealed record CreateIndex(
        string Name,
        bool Unique,
        bool IfNotExists,
        string Table,
        IReadOnlyList<string> Columns,
        string? PartialColumn) : Statement
    {
        public IReadOnlyList<string> Columns { get; init; } = Columns.ToArray();
    }

    public sealed record AlterTable(string Table, Column Column) : Statement;

    public sealed record Upsert(IReadOnlyList<string> ConflictColumns, IReadOnlyList<Assign> Assignments)
    {
        public IReadOnlyList<string> ConflictColumns { get; init; } = ConflictColumns.ToArray();
        public IReadOnlyList<Assign> Assignments { get; init; } = Assignments.ToArray();
    }

    /// <summary>INSERT 的 values 與 select 恰有一個帶資料。</summary>
    public sealed record Insert(
        string Table,
        IReadOnlyList<string>? Columns,
        IReadOnlyList<Expr> Values,
        Select? Select,
        bool OrIgnore,
        Upsert? Upsert) : Statement
    {
        public IReadOnlyList<string>? Columns { get; init; } = Columns?.ToArray();
        public IReadOnlyList<Expr> Values { get; init; } = Values.ToArray();

        public bool IsSelect => Select != null;
    }

    public sealed record Join(bool Left, string Table, string? Alias, Bool? On, Select? Apply)
    {
        public Join(bool left, string table, string? alias, Bool? on) : this(left, table, alias, on, null) {}
    }

    public sealed record OrderItem(Expr Expr, bool Descending);

    public sealed record Select(
        bool Distinct,
        IReadOnlyList<SelectItem> Items,
        string? Table,
        Select? FromSelect,
        string? Alias,
        IReadOnlyList<Join> Joins,
        Bool? Where,
        IReadOnlyList<OrderItem> OrderBy,
        Expr? Limit,
        Expr? Offset,
        IReadOnlyList<Expr> GroupBy,
        Bool? Having) : Statement
    {
        public Select(
            bool distinct,
            IReadOnlyList<SelectItem> items,
            string? table,
            Select? fromSelect,
            string? alias,
            IReadOnlyList<Join> joins,
            Bool? where,
            IReadOnlyList<OrderItem> orderBy,
            Expr? limit,
            Expr? offset,
            IReadOnlyList<Expr> groupBy)
            : this(distinct, items, table, fromSelect, alias, joins, where, orderBy, limit, offset, groupBy, null) {}

        public IReadOnlyList<SelectItem> Items { get; init; } = Items.ToArray();
        public IReadOnlyList<Join> Joins { get; init; } = Joins.ToArray();
        public IReadOnlyList<OrderItem> OrderBy { get; init; } = OrderBy.ToArray();
        public IReadOnlyList<Expr> GroupBy { get; init; } = GroupBy.ToArray();
    }

    /// <summary>SELECT … UNION [ALL] SELECT …。unionAll[i] 為真表示第 i 與第 i+1 臂用 UNION ALL。</summary>
    public sealed record Compound(
        IReadOnlyList<Select> Arms,
        IReadOnlyList<bool> UnionAll,
        IReadOnlyList<OrderItem> OrderBy,
        Expr? Limit,
        Expr? Offset) : Statement
    {
        public IReadOnlyList<Select> Arms { get; init; } = Arms.ToArray();
        public IReadOnlyList<bool> UnionAll { get; init; } = UnionAll.ToArray();
        public IReadOnlyList<OrderItem> OrderBy { get; init; } = OrderBy.ToArray();
    }

    public sealed record Update(string Table, IReadOnlyList<Assign> Assignments, Bool? Where) : Statement
    {
        public IReadOnlyList<Assign> Assignments { get; init; } = Assignments.ToArray();
    }

    public sealed record Delete(string Table, Bool? Where) : Statement;

    public sealed record Assign(string Column, Expr Value);

    public abstract record SelectItem;

    public sealed record Star : SelectItem;

    public sealed record ExpressionItem(Expr Expr, string? Alias) : SelectItem
    {
        public ExpressionItem(Expr expr) : this(expr, null) {}
    }

    public sealed record CountStar(string? Alias) : SelectItem;

    /// <summary>COUNT(expr) / COUNT(DISTINCT expr)。</summary>
    public sealed record CountItem(Expr Expr, bool Distinct, string? Alias) : SelectItem;

    public sealed record MaxItem(string Column, string? Alias, string? Table) : SelectItem
    {
        public MaxItem(string column, string? alias) : this(column, alias, null) {}

        public MaxItem(string column) : this(column, null, null) {}
    }

    public abstract record Expr;

    public enum ArithOp
    {
        Add,
        Sub,
        Mul,
        Div
    }

    public sealed record Arith(Expr Left, ArithOp Op, Expr Right) : Expr;

    public sealed record AbsExpr(Expr Value) : Expr;

    public sealed record LeftExpr(Expr Value, Expr Length) : Expr;

    public sealed record RtrimExpr(Expr Value) : Expr;

    public sealed record LtrimExpr(Expr Value) : Expr;

    public sealed record TrimExpr(Expr Value) : Expr;

    /// <summary>CAST(value AS type[(length[, scale])])。省略時 length 與 scale 為 -1。</summary>
    public sealed record CastExpr(Expr Value, string Type, int Length, int Scale) : Expr;

    public sealed record LiteralExpr(Literal Literal) : Expr;

    public sealed record ColumnRef(string? Table, string Name) : Expr;

    public sealed record Concat(Expr Left, Expr Right) : Expr;

    public sealed record SumExpr(Expr Expr) : Expr;

    public sealed record MaxExpr(Expr Expr) : Expr;

    public sealed record IfNullExpr(Expr Value, Expr Fallback) : Expr;

    public sealed record Now : Expr;

    public sealed record Parameter(int Index) : Expr;

    public sealed record CaseExpr(Expr? Operand, IReadOnlyList<CaseArm> Arms, Expr? ElseExpr) : Expr
    {
        public IReadOnlyList<CaseArm> Arms { get; init; } = Arms.ToArray();
    }

    /// <summary>一個 WHEN … THEN …。whenCond 與 whenValue 恰有一個有值。</summary>
    public sealed record CaseArm(Bool? WhenCond, Expr? WhenValue, Expr ThenExpr);

    public sealed record ScalarSubquery(Select Query) : Expr;

    public abstract record Bool;

    public sealed record And(Bool Left, Bool Right) : Bool;

    public sealed record Or(Bool Left, Bool Right) : Bool;

    public sealed record Not(Bool Condition) : Bool;

    public sealed record Pred(Predicate Predicate) : Bool;

    public abstract record Predicate;

    public sealed record Exists(Select Query) : Predicate;

    public sealed record Compare(Expr Left, CompareOp Op, Expr Right) : Predicate;

    public sealed record IsNull(Expr Expr, bool Not) : Predicate;

    public sealed record Like(Expr Left, Expr Right, char Escape) : Predicate;

    public sealed record InSubquery(Expr Left, Select Query, bool Not) : Predicate;

    public enum CompareOp
    {
        Eq,
        Lt,
        Gt,
        Le,
        Ge,
        Ne
    }

    public abstract record Literal;

    public sealed record NumberLiteral(long Value) : Literal;

    public sealed record FloatLiteral(double Value) : Literal;

    public sealed record StringLiteral(string Value) : Literal;

    public sealed record NullLiteral : Literal;
}
