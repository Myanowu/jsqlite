namespace Myano.Jsqlite.Sql;

public sealed record Token(TokenType Type, string Text, long Number, double Real, int Offset)
{
    public static Token Of(TokenType type, string text, int offset) => new(type, text, 0, 0d, offset);

    public static Token FromNumber(string text, long number, int offset) =>
        new(TokenType.Number, text, number, 0d, offset);

    /// <summary>小數字面量（例如 0.005）。SQL Server 把它當數值，不當整數。</summary>
    public static Token FromDecimal(string text, double real, int offset) =>
        new(TokenType.Float, text, 0, real, offset);

    public static Token Eof(int offset) => new(TokenType.Eof, "", 0, 0d, offset);
}
