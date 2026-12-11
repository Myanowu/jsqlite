namespace Myano.Jsqlite.Sql;

public sealed class Tokenizer
{
    private static readonly Dictionary<string, TokenType> Keywords = new(StringComparer.Ordinal)
    {
        ["CREATE"] = TokenType.Create,
        ["TABLE"] = TokenType.Table,
        ["INTEGER"] = TokenType.Integer,
        ["TEXT"] = TokenType.Text,
        ["REAL"] = TokenType.Real,
        ["REPLACE"] = TokenType.Replace,
        ["BEGIN"] = TokenType.Begin,
        ["COMMIT"] = TokenType.Commit,
        ["ROLLBACK"] = TokenType.Rollback,
        ["INSERT"] = TokenType.Insert,
        ["INTO"] = TokenType.Into,
        ["VALUES"] = TokenType.Values,
        ["SELECT"] = TokenType.Select,
        ["DISTINCT"] = TokenType.Distinct,
        ["UNION"] = TokenType.Union,
        ["ALL"] = TokenType.All,
        ["CAST"] = TokenType.Cast,
        ["FROM"] = TokenType.From,
        ["AS"] = TokenType.As,
        ["WHERE"] = TokenType.Where,
        ["UPDATE"] = TokenType.Update,
        ["SET"] = TokenType.Set,
        ["DELETE"] = TokenType.Delete,
        ["AND"] = TokenType.And,
        ["OR"] = TokenType.Or,
        ["NULL"] = TokenType.Null,
        ["IF"] = TokenType.If,
        ["NOT"] = TokenType.Not,
        ["EXISTS"] = TokenType.Exists,
        ["PRIMARY"] = TokenType.Primary,
        ["KEY"] = TokenType.Key,
        ["AUTOINCREMENT"] = TokenType.Autoincrement,
        ["UNIQUE"] = TokenType.Unique,
        ["DEFAULT"] = TokenType.Default,
        ["INDEX"] = TokenType.Index,
        ["ON"] = TokenType.On,
        ["JOIN"] = TokenType.Join,
        ["INNER"] = TokenType.Inner,
        ["LEFT"] = TokenType.Left,
        ["CROSS"] = TokenType.Cross,
        ["OUTER"] = TokenType.Outer,
        ["APPLY"] = TokenType.Apply,
        ["ORDER"] = TokenType.Order,
        ["GROUP"] = TokenType.Group,
        ["BY"] = TokenType.By,
        ["LIMIT"] = TokenType.Limit,
        ["OFFSET"] = TokenType.Offset,
        ["TOP"] = TokenType.Top,
        ["ASC"] = TokenType.Asc,
        ["DESC"] = TokenType.Desc,
        ["ALTER"] = TokenType.Alter,
        ["ADD"] = TokenType.Add,
        ["COLUMN"] = TokenType.Column,
        ["CONFLICT"] = TokenType.Conflict,
        ["DO"] = TokenType.Do,
        ["IGNORE"] = TokenType.Ignore,
        ["IS"] = TokenType.Is,
        ["IN"] = TokenType.In,
        ["LIKE"] = TokenType.Like,
        ["ESCAPE"] = TokenType.Escape,
        ["IFNULL"] = TokenType.IfNull,
        ["ISNULL"] = TokenType.IsNull,
        ["NULLIF"] = TokenType.NullIf,
        ["COALESCE"] = TokenType.Coalesce,
        ["DATETIME"] = TokenType.Datetime,
        ["COUNT"] = TokenType.Count,
        ["MAX"] = TokenType.Max,
        ["SUM"] = TokenType.Sum,
        ["ABS"] = TokenType.Abs,
        ["RTRIM"] = TokenType.Rtrim,
        ["LTRIM"] = TokenType.Ltrim,
        ["TRIM"] = TokenType.Trim,
        ["GETDATE"] = TokenType.GetDate,
        ["HAVING"] = TokenType.Having,
        ["REFERENCES"] = TokenType.References,
        ["FOREIGN"] = TokenType.Foreign,
        ["CONSTRAINT"] = TokenType.Constraint,
        ["PRAGMA"] = TokenType.Pragma,
        ["DROP"] = TokenType.Drop,
        ["SHUTDOWN"] = TokenType.Shutdown,
        ["FOR"] = TokenType.For,
        ["TRUE"] = TokenType.True,
        ["FALSE"] = TokenType.False,
        ["CASE"] = TokenType.Case,
        ["WHEN"] = TokenType.When,
        ["THEN"] = TokenType.Then,
        ["ELSE"] = TokenType.Else,
        ["END"] = TokenType.End
    };

    private static readonly HashSet<TokenType> KeywordTypes = new(Keywords.Values);

    private readonly string _sql;
    private int _pos;

    public Tokenizer(string sql) => _sql = sql;

    public static bool IsKeyword(TokenType type) => KeywordTypes.Contains(type);

    public List<Token> Tokenize()
    {
        var tokens = new List<Token>();
        while (_pos < _sql.Length)
        {
            var c = _sql[_pos];
            if (char.IsWhiteSpace(c))
            {
                _pos++;
                continue;
            }

            if (c == '-' && _pos + 1 < _sql.Length && _sql[_pos + 1] == '-')
            {
                SkipLineComment();
                continue;
            }

            if (c == '/' && _pos + 1 < _sql.Length && _sql[_pos + 1] == '*')
            {
                SkipBlockComment();
                continue;
            }

            if (c == '-'
                && _pos + 1 < _sql.Length
                && char.IsDigit(_sql[_pos + 1])
                && IsPrefixPosition(tokens))
            {
                tokens.Add(ReadNumber());
                continue;
            }

            if (char.IsDigit(c))
            {
                tokens.Add(ReadNumber());
                continue;
            }

            if (c == '\'')
            {
                tokens.Add(ReadString());
                continue;
            }

            if (c == '"')
            {
                tokens.Add(ReadQuotedIdent());
                continue;
            }

            if (char.IsLetter(c) || c == '_')
            {
                tokens.Add(ReadIdent());
                continue;
            }

            tokens.Add(ReadSymbol());
        }

        tokens.Add(Token.Eof(_pos));
        return tokens;
    }

    /// <summary>這裡的減號是負數字面量，而不是二元減法。</summary>
    private static bool IsPrefixPosition(List<Token> tokens)
    {
        if (tokens.Count == 0)
        {
            return true;
        }

        return tokens[^1].Type switch
        {
            TokenType.Ident or TokenType.Number or TokenType.Float or TokenType.String or TokenType.Param
                or TokenType.RParen or TokenType.Null or TokenType.True or TokenType.False or TokenType.End => false,
            _ => true
        };
    }

    private void SkipLineComment()
    {
        _pos += 2;
        while (_pos < _sql.Length && _sql[_pos] != '\n')
        {
            _pos++;
        }
    }

    private void SkipBlockComment()
    {
        var start = _pos;
        _pos += 2;
        while (_pos + 1 < _sql.Length)
        {
            if (_sql[_pos] == '*' && _sql[_pos + 1] == '/')
            {
                _pos += 2;
                return;
            }

            _pos++;
        }

        throw new SqlException("unterminated comment at offset " + start + ": " + SqlText.Snippet(_sql));
    }

    private Token ReadIdent()
    {
        var start = _pos;
        _pos++;
        while (_pos < _sql.Length)
        {
            var c = _sql[_pos];
            if (char.IsLetter(c) || char.IsDigit(c) || c == '_')
            {
                _pos++;
            }
            else
            {
                break;
            }
        }

        var text = _sql[start.._pos];
        return Keywords.TryGetValue(text.ToUpperInvariant(), out var keyword)
            ? Token.Of(keyword, text, start)
            : Token.Of(TokenType.Ident, text, start);
    }

    private Token ReadQuotedIdent()
    {
        var start = _pos;
        _pos++;
        var value = new System.Text.StringBuilder();
        while (_pos < _sql.Length)
        {
            var c = _sql[_pos++];
            if (c != '"')
            {
                value.Append(c);
                continue;
            }

            if (_pos < _sql.Length && _sql[_pos] == '"')
            {
                value.Append('"');
                _pos++;
                continue;
            }

            return Token.Of(TokenType.Ident, value.ToString(), start);
        }

        throw new SqlException("unterminated identifier: " + SqlText.Snippet(_sql));
    }

    private Token ReadNumber()
    {
        var start = _pos;
        if (_sql[_pos] == '-')
        {
            _pos++;
        }

        while (_pos < _sql.Length && char.IsDigit(_sql[_pos]))
        {
            _pos++;
        }

        if (_pos + 1 < _sql.Length && _sql[_pos] == '.' && char.IsDigit(_sql[_pos + 1]))
        {
            _pos++;
            while (_pos < _sql.Length && char.IsDigit(_sql[_pos]))
            {
                _pos++;
            }

            var text = _sql[start.._pos];
            return Token.FromDecimal(text, double.Parse(text, System.Globalization.CultureInfo.InvariantCulture), start);
        }

        var integer = _sql[start.._pos];
        try
        {
            return Token.FromNumber(integer, long.Parse(integer, System.Globalization.CultureInfo.InvariantCulture), start);
        }
        catch (OverflowException)
        {
            throw new SqlException("integer out of range " + integer + ": " + SqlText.Snippet(_sql));
        }
    }

    private Token ReadString()
    {
        var start = _pos;
        _pos++;
        var value = new System.Text.StringBuilder();
        while (_pos < _sql.Length)
        {
            var c = _sql[_pos++];
            if (c != '\'')
            {
                value.Append(c);
                continue;
            }

            if (_pos < _sql.Length && _sql[_pos] == '\'')
            {
                value.Append('\'');
                _pos++;
                continue;
            }

            return Token.Of(TokenType.String, value.ToString(), start);
        }

        throw new SqlException("unterminated string: " + SqlText.Snippet(_sql));
    }

    private Token ReadSymbol()
    {
        var start = _pos;
        var c = _sql[_pos];
        if (c == '<' && _pos + 1 < _sql.Length)
        {
            var next = _sql[_pos + 1];
            if (next == '=')
            {
                _pos += 2;
                return Token.Of(TokenType.Le, "<=", start);
            }

            if (next == '>')
            {
                _pos += 2;
                return Token.Of(TokenType.Ne, "<>", start);
            }
        }

        if (c == '>' && _pos + 1 < _sql.Length && _sql[_pos + 1] == '=')
        {
            _pos += 2;
            return Token.Of(TokenType.Ge, ">=", start);
        }

        if (c == '!' && _pos + 1 < _sql.Length && _sql[_pos + 1] == '=')
        {
            _pos += 2;
            return Token.Of(TokenType.Ne, "!=", start);
        }

        if (c == '|' && _pos + 1 < _sql.Length && _sql[_pos + 1] == '|')
        {
            _pos += 2;
            return Token.Of(TokenType.Concat, "||", start);
        }

        if (c == '?')
        {
            _pos++;
            return Token.Of(TokenType.Param, "?", start);
        }

        _pos++;
        var type = c switch
        {
            '*' => TokenType.Star,
            '+' => TokenType.Plus,
            '-' => TokenType.Minus,
            '/' => TokenType.Slash,
            '(' => TokenType.LParen,
            ')' => TokenType.RParen,
            ',' => TokenType.Comma,
            '.' => TokenType.Dot,
            '=' => TokenType.Eq,
            '<' => TokenType.Lt,
            '>' => TokenType.Gt,
            ';' => TokenType.Semi,
            _ => (TokenType?)null
        };
        if (type == null)
        {
            throw new SqlException(
                "unexpected character '" + c + "' at offset " + start + ": " + SqlText.Snippet(_sql));
        }

        return Token.Of(type.Value, c.ToString(), start);
    }
}
