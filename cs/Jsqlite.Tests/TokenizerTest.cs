using Myano.Jsqlite.Sql;
using Xunit;

namespace Myano.Jsqlite.Tests;

public class TokenizerTest
{
    [Fact]
    public void KeywordsAndQuotedIdentifierKeepCase()
    {
        var tokens = new Tokenizer("SELECT \"Id\" FROM t WHERE n >= -2").Tokenize();
        Assert.Equal(
            new[]
            {
                TokenType.Select, TokenType.Ident, TokenType.From, TokenType.Ident,
                TokenType.Where, TokenType.Ident, TokenType.Ge, TokenType.Number, TokenType.Eof
            },
            tokens.Select(token => token.Type).ToArray());
        Assert.Equal("Id", tokens[1].Text);
        Assert.Equal(-2L, tokens[7].Number);
    }

    [Fact]
    public void DecimalStringAndComment()
    {
        var tokens = new Tokenizer("SELECT 0.005, 'a''b' -- tail\nFROM t").Tokenize();
        Assert.Equal(TokenType.Float, tokens[1].Type);
        Assert.Equal(0.005d, tokens[1].Real);
        Assert.Equal("a'b", tokens[3].Text);
        Assert.Equal(TokenType.From, tokens[4].Type);
    }

    [Fact]
    public void MinusAfterValueIsSubtraction()
    {
        var tokens = new Tokenizer("SELECT 3-1").Tokenize();
        Assert.Equal(
            new[] { TokenType.Select, TokenType.Number, TokenType.Minus, TokenType.Number, TokenType.Eof },
            tokens.Select(token => token.Type).ToArray());
    }
}
