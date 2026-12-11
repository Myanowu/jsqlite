namespace Myano.Jsqlite.Sql;

/// <summary>
/// 建表、插入、按主键覆盖、删除和等值查询。FDA 目前只用到这一段。
/// </summary>
internal static class SqlParser
{
    internal static List<Statement> Parse(string sql, IReadOnlyList<object?>? bindings)
    {
        if (string.IsNullOrWhiteSpace(sql))
        {
            return new List<Statement>();
        }

        var tokens = new Tokenizer(sql).Tokenize();
        var parser = new Cursor(tokens, bindings);
        return parser.ParseScript();
    }

    private sealed class Cursor
    {
        private readonly List<Token> _tokens;
        private readonly IReadOnlyList<object?>? _bindings;
        private int _index;
        private int _bind;

        internal Cursor(List<Token> tokens, IReadOnlyList<object?>? bindings)
        {
            _tokens = tokens;
            _bindings = bindings;
        }

        internal List<Statement> ParseScript()
        {
            var statements = new List<Statement>();
            while (!Check(TokenType.Eof))
            {
                if (Check(TokenType.Semi))
                {
                    Advance();
                    continue;
                }

                statements.Add(ParseStatement());
                if (Check(TokenType.Semi))
                {
                    Advance();
                }
            }

            return statements;
        }

        private Statement ParseStatement()
        {
            if (Check(TokenType.Create))
            {
                return ParseCreate();
            }

            if (Check(TokenType.Insert))
            {
                return ParseInsert();
            }

            if (Check(TokenType.Delete))
            {
                return ParseDelete();
            }

            if (Check(TokenType.Select))
            {
                return ParseSelect();
            }

            if (Check(TokenType.Begin))
            {
                Advance();
                return new BeginStmt();
            }

            if (Check(TokenType.Commit))
            {
                Advance();
                return new CommitStmt();
            }

            if (Check(TokenType.Rollback))
            {
                Advance();
                return new RollbackStmt();
            }

            throw Error("unsupported statement");
        }

        private CreateTableStmt ParseCreate()
        {
            Expect(TokenType.Create);
            Expect(TokenType.Table);
            var ifNotExists = false;
            if (Check(TokenType.If))
            {
                Advance();
                Expect(TokenType.Not);
                Expect(TokenType.Exists);
                ifNotExists = true;
            }

            var name = ReadName();
            Expect(TokenType.LParen);
            var columns = new List<Store.Column>();
            while (!Check(TokenType.RParen) && !Check(TokenType.Eof))
            {
                columns.Add(ParseColumn());
                if (Check(TokenType.Comma))
                {
                    Advance();
                }
            }

            Expect(TokenType.RParen);
            if (columns.Count == 0)
            {
                throw Error("CREATE TABLE needs columns");
            }

            return new CreateTableStmt(name, ifNotExists, columns);
        }

        private Store.Column ParseColumn()
        {
            var name = ReadName();
            var type = ParseType();
            var primaryKey = false;
            var notNull = false;
            while (Check(TokenType.Primary) || Check(TokenType.Not) || Check(TokenType.Null) || Check(TokenType.Unique))
            {
                if (Check(TokenType.Primary))
                {
                    Advance();
                    Expect(TokenType.Key);
                    primaryKey = true;
                    continue;
                }

                if (Check(TokenType.Not))
                {
                    Advance();
                    Expect(TokenType.Null);
                    notNull = true;
                    continue;
                }

                if (Check(TokenType.Null))
                {
                    Advance();
                    continue;
                }

                Advance();
            }

            return new Store.Column(name, type, notNull, primaryKey, false, false, false, null, false);
        }

        private Store.ColumnType ParseType()
        {
            if (Check(TokenType.Integer))
            {
                Advance();
                return Store.ColumnType.Integer;
            }

            if (Check(TokenType.Text))
            {
                Advance();
                return Store.ColumnType.Text;
            }

            if (Check(TokenType.Real))
            {
                Advance();
                return Store.ColumnType.Real;
            }

            if (Check(TokenType.Ident))
            {
                var raw = Advance().Text;
                if (raw.Equals("INT", StringComparison.OrdinalIgnoreCase)
                    || raw.Equals("BIGINT", StringComparison.OrdinalIgnoreCase))
                {
                    return Store.ColumnType.Integer;
                }

                if (raw.Equals("DOUBLE", StringComparison.OrdinalIgnoreCase)
                    || raw.Equals("FLOAT", StringComparison.OrdinalIgnoreCase)
                    || raw.Equals("NUMERIC", StringComparison.OrdinalIgnoreCase))
                {
                    return Store.ColumnType.Real;
                }

                if (raw.Equals("VARCHAR", StringComparison.OrdinalIgnoreCase)
                    || raw.Equals("CHAR", StringComparison.OrdinalIgnoreCase))
                {
                    if (Check(TokenType.LParen))
                    {
                        Advance();
                        Expect(TokenType.Number);
                        Expect(TokenType.RParen);
                    }

                    return Store.ColumnType.Text;
                }
            }

            throw Error("expected a column type");
        }

        private InsertStmt ParseInsert()
        {
            Expect(TokenType.Insert);
            var replace = false;
            if (Check(TokenType.Or))
            {
                Advance();
                Expect(TokenType.Replace);
                replace = true;
            }

            Expect(TokenType.Into);
            var table = ReadName();
            List<string>? columns = null;
            if (Check(TokenType.LParen))
            {
                Advance();
                columns = new List<string>();
                columns.Add(ReadName());
                while (Check(TokenType.Comma))
                {
                    Advance();
                    columns.Add(ReadName());
                }

                Expect(TokenType.RParen);
            }

            Expect(TokenType.Values);
            var rows = new List<object?[]>();
            rows.Add(ParseValueTuple());
            while (Check(TokenType.Comma))
            {
                Advance();
                rows.Add(ParseValueTuple());
            }

            return new InsertStmt(table, replace, columns, rows);
        }

        private object?[] ParseValueTuple()
        {
            Expect(TokenType.LParen);
            var values = new List<object?>();
            values.Add(ParseValue());
            while (Check(TokenType.Comma))
            {
                Advance();
                values.Add(ParseValue());
            }

            Expect(TokenType.RParen);
            return values.ToArray();
        }

        private DeleteStmt ParseDelete()
        {
            Expect(TokenType.Delete);
            Expect(TokenType.From);
            var table = ReadName();
            if (Check(TokenType.Where))
            {
                throw Error("DELETE WHERE is not supported; delete the whole table");
            }

            return new DeleteStmt(table);
        }

        private SelectStmt ParseSelect()
        {
            Expect(TokenType.Select);
            List<string>? columns = null;
            if (!Check(TokenType.Star))
            {
                columns = new List<string> { ReadName() };
                while (Check(TokenType.Comma))
                {
                    Advance();
                    columns.Add(ReadName());
                }
            }
            else
            {
                Advance();
            }

            Expect(TokenType.From);
            var table = ReadName();
            var where = new List<(string Column, object? Value)>();
            if (Check(TokenType.Where))
            {
                Advance();
                where.Add(ParseEqual());
                while (Check(TokenType.And))
                {
                    Advance();
                    where.Add(ParseEqual());
                }
            }

            return new SelectStmt(table, columns, where);
        }

        private (string Column, object? Value) ParseEqual()
        {
            var column = ReadName();
            Expect(TokenType.Eq);
            return (column, ParseValue());
        }

        private object? ParseValue()
        {
            if (Check(TokenType.Null))
            {
                Advance();
                return null;
            }

            if (Check(TokenType.Number))
            {
                return Advance().Number;
            }

            if (Check(TokenType.Float))
            {
                return Advance().Real;
            }

            if (Check(TokenType.String))
            {
                return Advance().Text;
            }

            if (Check(TokenType.True))
            {
                Advance();
                return 1L;
            }

            if (Check(TokenType.False))
            {
                Advance();
                return 0L;
            }

            if (Check(TokenType.Param))
            {
                Advance();
                if (_bindings == null || _bind >= _bindings.Count)
                {
                    throw Error("missing parameter");
                }

                return _bindings[_bind++];
            }

            if (Check(TokenType.Minus) && (Peek(1)?.Type is TokenType.Number or TokenType.Float))
            {
                Advance();
                var number = Advance();
                return number.Type == TokenType.Float ? -number.Real : -number.Number;
            }

            throw Error("expected a value");
        }

        private string ReadName()
        {
            if (Check(TokenType.Ident) || Tokenizer.IsKeyword(Peek(0)!.Type))
            {
                return Advance().Text;
            }

            throw Error("expected a name");
        }

        private Token Advance()
        {
            var token = _tokens[_index];
            if (token.Type != TokenType.Eof)
            {
                _index++;
            }

            return token;
        }

        private bool Check(TokenType type) => _tokens[_index].Type == type;

        private Token? Peek(int ahead)
        {
            var at = _index + ahead;
            return at < _tokens.Count ? _tokens[at] : null;
        }

        private void Expect(TokenType type)
        {
            if (!Check(type))
            {
                throw Error("expected " + type);
            }

            Advance();
        }

        private SqlException Error(string message)
        {
            var token = _tokens[Math.Min(_index, _tokens.Count - 1)];
            return new SqlException(message + " near offset " + token.Offset);
        }
    }
}

internal abstract record Statement;

internal sealed record CreateTableStmt(string Name, bool IfNotExists, List<Store.Column> Columns) : Statement;

internal sealed record InsertStmt(
    string Table,
    bool Replace,
    List<string>? Columns,
    List<object?[]> Rows) : Statement;

internal sealed record DeleteStmt(string Table) : Statement;

internal sealed record SelectStmt(
    string Table,
    List<string>? Columns,
    List<(string Column, object? Value)> Where) : Statement;

internal sealed record BeginStmt : Statement;

internal sealed record CommitStmt : Statement;

internal sealed record RollbackStmt : Statement;
