package com.myano.jsqlite.sql;

public record Token(TokenType type, String text, long number, double real, int offset) {
  public static Token of(TokenType type, String text, int offset) {
    return new Token(type, text, 0, 0d, offset);
  }

  public static Token number(String text, long number, int offset) {
    return new Token(TokenType.NUMBER, text, number, 0d, offset);
  }

  /** Decimal literal (e.g. {@code 0.005}); SQL Server treats these as numeric, not integer. */
  public static Token decimal(String text, double real, int offset) {
    return new Token(TokenType.FLOAT, text, 0, real, offset);
  }

  public static Token eof(int offset) {
    return new Token(TokenType.EOF, "", 0, 0d, offset);
  }
}
