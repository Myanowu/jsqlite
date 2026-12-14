package com.myano.jsqlite.sql;

import com.myano.jsqlite.SqlException;
import com.myano.jsqlite.sql.Ast.AlterTable;
import com.myano.jsqlite.sql.Ast.And;
import com.myano.jsqlite.sql.Ast.Assign;
import com.myano.jsqlite.sql.Ast.Bool;
import com.myano.jsqlite.sql.Ast.ColumnRef;
import com.myano.jsqlite.sql.Ast.Compare;
import com.myano.jsqlite.sql.Ast.CompareOp;
import com.myano.jsqlite.sql.Ast.Concat;
import com.myano.jsqlite.sql.Ast.CountItem;
import com.myano.jsqlite.sql.Ast.CountStar;
import com.myano.jsqlite.sql.Ast.CreateIndex;
import com.myano.jsqlite.sql.Ast.CreateTable;
import com.myano.jsqlite.sql.Ast.Delete;
import com.myano.jsqlite.sql.Ast.Expr;
import com.myano.jsqlite.sql.Ast.ExpressionItem;
import com.myano.jsqlite.sql.Ast.IfNullExpr;
import com.myano.jsqlite.sql.Ast.InSubquery;
import com.myano.jsqlite.sql.Ast.Insert;
import com.myano.jsqlite.sql.Ast.IsNull;
import com.myano.jsqlite.sql.Ast.Join;
import com.myano.jsqlite.sql.Ast.Like;
import com.myano.jsqlite.sql.Ast.Literal;
import com.myano.jsqlite.sql.Ast.LiteralExpr;
import com.myano.jsqlite.sql.Ast.MaxItem;
import com.myano.jsqlite.sql.Ast.Now;
import com.myano.jsqlite.sql.Ast.Not;
import com.myano.jsqlite.sql.Ast.NullLiteral;
import com.myano.jsqlite.sql.Ast.NumberLiteral;
import com.myano.jsqlite.sql.Ast.Or;
import com.myano.jsqlite.sql.Ast.OrderItem;
import com.myano.jsqlite.sql.Ast.Parameter;
import com.myano.jsqlite.sql.Ast.Pred;
import com.myano.jsqlite.sql.Ast.Select;
import com.myano.jsqlite.sql.Ast.SelectItem;
import com.myano.jsqlite.sql.Ast.Star;
import com.myano.jsqlite.sql.Ast.Statement;
import com.myano.jsqlite.sql.Ast.StringLiteral;
import com.myano.jsqlite.sql.Ast.SumExpr;
import com.myano.jsqlite.sql.Ast.Update;
import com.myano.jsqlite.sql.Ast.Upsert;
import com.myano.jsqlite.store.Column;
import com.myano.jsqlite.store.ColumnType;
import com.myano.jsqlite.store.ForeignKeyConstraint;
import com.myano.jsqlite.store.PrimaryKeyConstraint;
import com.myano.jsqlite.store.TableConstraint;
import com.myano.jsqlite.store.UniqueConstraint;

import java.util.ArrayList;
import java.util.List;

public final class Parser {
  public Statement parse(String sql) {
    if (sql == null || sql.isBlank()) {
      throw new SqlException("empty SQL");
    }
    List<Token> tokens = new Tokenizer(sql).tokenize();
    Cursor cursor = new Cursor(sql, tokens);
    Statement statement = cursor.parseStatement();
    cursor.match(TokenType.SEMI);
    if (cursor.peek().type() != TokenType.EOF) {
      throw new SqlException("only one statement is allowed: " + SqlText.snippet(sql));
    }
    return statement;
  }

  private static final class Cursor {
    private final String sql;
    private final List<Token> tokens;
    private int pos;
    private int parameters;

    private Cursor(String sql, List<Token> tokens) {
      this.sql = sql;
      this.tokens = tokens;
    }

    private Statement parseStatement() {
      return switch (peek().type()) {
        case CREATE -> parseCreate();
        case ALTER -> parseAlter();
        case DROP -> parseDrop();
        case INSERT -> parseInsert();
        case SELECT -> parseQuery();
        case UPDATE -> parseUpdate();
        case DELETE -> parseDelete();
        case PRAGMA -> parsePragma();
        case SHUTDOWN -> parseShutdown();
        default -> throw syntax("expected a statement");
      };
    }

    private Statement parsePragma() {
      expect(TokenType.PRAGMA);
      String name = expect(TokenType.IDENT).text();
      String argument = null;
      if (match(TokenType.LPAREN)) {
        Token arg = peek();
        if (arg.type() == TokenType.IDENT || arg.type() == TokenType.NUMBER) {
          argument = arg.text();
          pos++;
        } else {
          throw syntax("expected a pragma argument");
        }
        expect(TokenType.RPAREN);
      }
      String value = null;
      if (match(TokenType.EQ)) {
        value = readPragmaValue();
      }
      return new Ast.Pragma(name, argument, value);
    }

    private String readPragmaValue() {
      Token token = peek();
      if (token.type() == TokenType.IDENT
          || token.type() == TokenType.NUMBER
          || token.type() == TokenType.ON
          || token.type() == TokenType.DELETE) {
        pos++;
        return token.text();
      }
      throw syntax("expected a pragma value");
    }

    private Statement parseCreate() {
      expect(TokenType.CREATE);
      if (match(TokenType.UNIQUE)) {
        return parseIndex(true);
      }
      if (match(TokenType.INDEX)) {
        return parseIndexBody(false);
      }
      expect(TokenType.TABLE);
      boolean ifNotExists = matchIfNotExists();
      String name = parseTableName();
      expect(TokenType.LPAREN);
      List<Column> columns = new ArrayList<>();
      List<TableConstraint> constraints = new ArrayList<>();
      columns.add(parseColumn());
      while (match(TokenType.COMMA)) {
        if (isTableConstraint()) {
          constraints.add(parseTableConstraint());
        } else {
          columns.add(parseColumn());
        }
      }
      expect(TokenType.RPAREN);
      return new CreateTable(name, ifNotExists, columns, constraints);
    }

    private Statement parseIndex(boolean unique) {
      expect(TokenType.INDEX);
      return parseIndexBody(unique);
    }

    private Statement parseIndexBody(boolean unique) {
      boolean ifNotExists = matchIfNotExists();
      String name = expect(TokenType.IDENT).text();
      expect(TokenType.ON);
      String table = parseTableName();
      expect(TokenType.LPAREN);
      List<String> columns = parseIdentList();
      expect(TokenType.RPAREN);
      String partial = null;
      if (match(TokenType.WHERE)) {
        partial = expect(TokenType.IDENT).text();
        expect(TokenType.IS);
        expect(TokenType.NOT);
        expect(TokenType.NULL);
      }
      return new CreateIndex(name, unique, ifNotExists, table, columns, partial);
    }

    private Statement parseAlter() {
      expect(TokenType.ALTER);
      expect(TokenType.TABLE);
      String table = parseTableName();
      expect(TokenType.ADD);
      match(TokenType.COLUMN);
      return new AlterTable(table, parseColumn());
    }

    private boolean matchIfNotExists() {
      if (!match(TokenType.IF)) {
        return false;
      }
      expect(TokenType.NOT);
      expect(TokenType.EXISTS);
      return true;
    }

    private boolean isTableConstraint() {
      TokenType type = peek().type();
      return type == TokenType.PRIMARY
          || type == TokenType.UNIQUE
          || type == TokenType.FOREIGN
          || type == TokenType.CONSTRAINT;
    }

    private TableConstraint parseTableConstraint() {
      if (match(TokenType.CONSTRAINT)) {
        expect(TokenType.IDENT);
      }
      if (match(TokenType.PRIMARY)) {
        expect(TokenType.KEY);
        expect(TokenType.LPAREN);
        List<String> columns = parseIdentList();
        expect(TokenType.RPAREN);
        return new PrimaryKeyConstraint(columns);
      }
      if (match(TokenType.UNIQUE)) {
        expect(TokenType.LPAREN);
        List<String> columns = parseIdentList();
        expect(TokenType.RPAREN);
        return new UniqueConstraint(columns);
      }
      if (match(TokenType.FOREIGN)) {
        expect(TokenType.KEY);
        expect(TokenType.LPAREN);
        List<String> columns = parseIdentList();
        expect(TokenType.RPAREN);
        expect(TokenType.REFERENCES);
        String refTable = parseTableName();
        expect(TokenType.LPAREN);
        List<String> refColumns = parseIdentList();
        expect(TokenType.RPAREN);
        while (match(TokenType.ON)) {
          if (!match(TokenType.DELETE) && !match(TokenType.UPDATE)) {
            throw syntax("expected DELETE or UPDATE");
          }
          skipReferentialAction();
        }
        // Engine stores single-column FKs; composite is accepted for schema load only.
        String column = columns.isEmpty() ? "" : columns.get(0);
        String refColumn = refColumns.isEmpty() ? "" : refColumns.get(0);
        return new ForeignKeyConstraint(column, refTable, refColumn);
      }
      throw syntax("expected a table constraint");
    }

    private void skipReferentialAction() {
      if (match(TokenType.SET)) {
        if (match(TokenType.NULL)) {
          return;
        }
        if (peek().type() == TokenType.IDENT) {
          advance();
          return;
        }
        throw syntax("expected NULL or DEFAULT");
      }
      if (peek().type() != TokenType.IDENT) {
        throw syntax("expected referential action");
      }
      String word = advance().text().toUpperCase(java.util.Locale.ROOT);
      if (word.equals("CASCADE") || word.equals("RESTRICT")) {
        return;
      }
      if (word.equals("NO")) {
        if (peek().type() != TokenType.IDENT
            || !"ACTION".equalsIgnoreCase(peek().text())) {
          throw syntax("expected ACTION");
        }
        advance();
        return;
      }
      throw syntax("expected referential action");
    }

    private Column parseColumn() {
      String name = expectName();
      ColumnType type = parseType();
      boolean notNull = false;
      boolean primaryKey = false;
      boolean autoincrement = false;
      boolean unique = false;
      boolean hasDefault = false;
      Object defaultValue = null;
      boolean defaultNow = false;
      boolean constrained = false;
      while (true) {
        if (peek().type() == TokenType.IDENT && "generated".equalsIgnoreCase(peek().text())) {
          skipGeneratedIdentity();
          autoincrement = true;
          constrained = true;
          continue;
        }
        if (match(TokenType.NOT)) {
          expect(TokenType.NULL);
          notNull = true;
          constrained = true;
          continue;
        }
        if (match(TokenType.PRIMARY)) {
          expect(TokenType.KEY);
          primaryKey = true;
          constrained = true;
          if (match(TokenType.AUTOINCREMENT)) {
            autoincrement = true;
          }
          continue;
        }
        if (match(TokenType.UNIQUE)) {
          unique = true;
          constrained = true;
          continue;
        }
        if (match(TokenType.DEFAULT)) {
          if (match(TokenType.LPAREN)) {
            expect(TokenType.DATETIME);
            expect(TokenType.LPAREN);
            Token now = expect(TokenType.STRING);
            if (!"now".equals(now.text())) {
              throw syntax("expected 'now'");
            }
            expect(TokenType.RPAREN);
            expect(TokenType.RPAREN);
            hasDefault = true;
            defaultNow = true;
          } else {
            Literal literal = parseLiteral();
            hasDefault = true;
            defaultValue = switch (literal) {
              case NumberLiteral number -> number.value();
              case Ast.FloatLiteral number -> number.value();
              case StringLiteral string -> string.value();
              case NullLiteral ignored -> null;
            };
          }
          constrained = true;
          continue;
        }
        break;
      }
      if (!constrained) {
        return new Column(name, type);
      }
      return new Column(
          name, type, notNull, primaryKey, autoincrement, unique, hasDefault, defaultValue, defaultNow);
    }

    private ColumnType parseType() {
      // SQLite type names are affinity rules. Identity / Spring Session DDL use CHARACTER(n),
      // VARCHAR, BIGINT, etc. Map everything to INTEGER or TEXT for this engine.
      if (peek().type() != TokenType.INTEGER
          && peek().type() != TokenType.TEXT
          && peek().type() != TokenType.IDENT) {
        return ColumnType.TEXT;
      }
      StringBuilder name = new StringBuilder();
      if (match(TokenType.INTEGER)) {
        name.append("INTEGER");
      } else if (match(TokenType.TEXT)) {
        name.append("TEXT");
      } else {
        name.append(advance().text());
        while (peek().type() == TokenType.IDENT) {
          String next = peek().text().toUpperCase(java.util.Locale.ROOT);
          if (!next.equals("CHARACTER")
              && !next.equals("PRECISION")
              && !next.equals("VARYING")) {
            break;
          }
          name.append(' ').append(advance().text());
        }
      }
      if (match(TokenType.LPAREN)) {
        expect(TokenType.NUMBER);
        if (match(TokenType.COMMA)) {
          expect(TokenType.NUMBER);
        }
        expect(TokenType.RPAREN);
      }
      return affinity(name.toString());
    }

    private static ColumnType affinity(String typeName) {
      String upper = typeName.toUpperCase(java.util.Locale.ROOT);
      if (upper.contains("BLOB") || upper.contains("BINARY") || upper.contains("BYTEA")) {
        return ColumnType.BLOB;
      }
      if (upper.contains("INT") || upper.equals("BOOLEAN") || upper.equals("BOOL")) {
        return ColumnType.INTEGER;
      }
      if (upper.contains("REAL") || upper.contains("FLOA") || upper.contains("DOUB")
          || upper.contains("NUM") || upper.contains("DEC")) {
        return ColumnType.REAL;
      }
      return ColumnType.TEXT;
    }

    private Statement parseInsert() {
      expect(TokenType.INSERT);
      boolean orIgnore = false;
      if (match(TokenType.OR)) {
        expect(TokenType.IGNORE);
        orIgnore = true;
      }
      expect(TokenType.INTO);
      String table = parseTableName();
      List<String> columns = null;
      if (match(TokenType.LPAREN)) {
        columns = parseIdentList();
        expect(TokenType.RPAREN);
      }
      if (peek().type() == TokenType.SELECT) {
        if (orIgnore) {
          throw syntax("INSERT OR IGNORE … SELECT is not supported");
        }
        Select select = (Select) parseSelect();
        return new Insert(table, columns, List.of(), select, false, null);
      }
      expect(TokenType.VALUES);
      expect(TokenType.LPAREN);
      List<Expr> values = new ArrayList<>();
      values.add(parseExpr());
      while (match(TokenType.COMMA)) {
        values.add(parseExpr());
      }
      expect(TokenType.RPAREN);
      Upsert upsert = null;
      if (match(TokenType.ON)) {
        if (orIgnore) {
          throw syntax("OR IGNORE cannot be combined with ON CONFLICT");
        }
        expect(TokenType.CONFLICT);
        expect(TokenType.LPAREN);
        List<String> conflict = parseIdentList();
        expect(TokenType.RPAREN);
        expect(TokenType.DO);
        expect(TokenType.UPDATE);
        expect(TokenType.SET);
        List<Assign> assignments = new ArrayList<>();
        assignments.add(parseAssign());
        while (match(TokenType.COMMA)) {
          assignments.add(parseAssign());
        }
        upsert = new Upsert(conflict, assignments);
      }
      return new Insert(table, columns, values, null, orIgnore, upsert);
    }

    private Statement parseQuery() {
      Select first = (Select) parseSelect();
      if (peek().type() != TokenType.UNION) {
        return first;
      }
      if (hasResultTail(first)) {
        throw syntax("ORDER BY or TOP must follow the last SELECT of a UNION");
      }
      List<Select> arms = new ArrayList<>();
      List<Boolean> unionAll = new ArrayList<>();
      arms.add(first);
      while (match(TokenType.UNION)) {
        unionAll.add(match(TokenType.ALL));
        Select next = (Select) parseSelect();
        if (peek().type() == TokenType.UNION) {
          if (hasResultTail(next)) {
            throw syntax("ORDER BY or TOP must follow the last SELECT of a UNION");
          }
          arms.add(next);
          continue;
        }
        arms.add(withoutResultTail(next));
        return new Ast.Compound(arms, unionAll, next.orderBy(), next.limit(), next.offset());
      }
      throw syntax("expected SELECT after UNION");
    }

    private boolean hasResultTail(Select select) {
      return !select.orderBy().isEmpty() || select.limit() != null || select.offset() != null;
    }

    private Select withoutResultTail(Select select) {
      if (!hasResultTail(select)) {
        return select;
      }
      return new Select(
          select.distinct(),
          select.items(),
          select.table(),
          select.fromSelect(),
          select.alias(),
          select.joins(),
          select.where(),
          List.of(),
          null,
          null,
          select.groupBy(),
          select.having());
    }

    private Statement parseSelect() {
      expect(TokenType.SELECT);
      boolean distinct = match(TokenType.DISTINCT);
      Expr top = parseTop();
      List<SelectItem> items = new ArrayList<>();
      items.add(parseSelectItem());
      while (match(TokenType.COMMA)) {
        items.add(parseSelectItem());
      }
      String table = null;
      Select fromSelect = null;
      String alias = null;
      List<Join> joins = new ArrayList<>();
      if (match(TokenType.FROM)) {
        if (match(TokenType.LPAREN)) {
          fromSelect = (Select) parseSelect();
          expect(TokenType.RPAREN);
          alias = parseOptionalAlias();
          if (alias == null) {
            throw syntax("derived table needs an alias");
          }
        } else {
          table = parseTableName();
          alias = parseOptionalAlias();
          while (match(TokenType.COMMA)) {
            String joinTable = parseTableName();
            String joinAlias = parseOptionalAlias();
            joins.add(new Join(false, joinTable, joinAlias, null));
          }
        }
        while (isJoin()) {
          joins.add(parseJoin());
        }
      }
      Bool where = parseOptionalWhere();
      List<Expr> groupBy = new ArrayList<>();
      if (match(TokenType.GROUP)) {
        expect(TokenType.BY);
        groupBy.add(parseExpr());
        while (match(TokenType.COMMA)) {
          groupBy.add(parseExpr());
        }
      }
      Bool having = null;
      if (match(TokenType.HAVING)) {
        having = parseCondition();
      }
      List<OrderItem> orderBy = new ArrayList<>();
      if (match(TokenType.ORDER)) {
        expect(TokenType.BY);
        orderBy.add(parseOrderItem());
        while (match(TokenType.COMMA)) {
          orderBy.add(parseOrderItem());
        }
      }
      Expr limit = null;
      Expr offset = null;
      if (match(TokenType.OFFSET)) {
        offset = parseLimit();
        expect(TokenType.LIMIT);
        limit = parseLimit();
      } else if (match(TokenType.LIMIT)) {
        limit = parseLimit();
        if (match(TokenType.OFFSET)) {
          offset = parseLimit();
        }
      }
      if (top != null) {
        if (limit != null) {
          throw syntax("TOP cannot be combined with LIMIT");
        }
        limit = top;
      }
      skipForUpdate();
      return new Select(
          distinct, items, table, fromSelect, alias, joins, where, orderBy, limit, offset, groupBy, having);
    }

    private boolean isJoin() {
      TokenType type = peek().type();
      return type == TokenType.JOIN
          || type == TokenType.INNER
          || type == TokenType.LEFT
          || type == TokenType.CROSS
          || type == TokenType.OUTER;
    }

    private Join parseJoin() {
      if (peek().type() == TokenType.OUTER
          || (peek().type() == TokenType.CROSS && nextIs(TokenType.APPLY))) {
        boolean outer = match(TokenType.OUTER);
        if (!outer) {
          match(TokenType.CROSS);
        }
        expect(TokenType.APPLY);
        expect(TokenType.LPAREN);
        Select subquery = (Select) parseSelect();
        expect(TokenType.RPAREN);
        String alias = parseOptionalAlias();
        if (alias == null) {
          throw syntax("APPLY needs an alias");
        }
        return new Join(outer, null, alias, null, subquery);
      }
      if (match(TokenType.CROSS)) {
        expect(TokenType.JOIN);
        String table = parseTableName();
        String alias = parseOptionalAlias();
        return new Join(false, table, alias, null);
      }
      boolean left = match(TokenType.LEFT);
      if (!left) {
        match(TokenType.INNER);
      }
      expect(TokenType.JOIN);
      String table = parseTableName();
      String alias = parseOptionalAlias();
      expect(TokenType.ON);
      return new Join(left, table, alias, parseCondition());
    }

    private String parseOptionalAlias() {
      if (match(TokenType.AS)) {
        return expectName();
      }
      if (peek().type() == TokenType.IDENT) {
        return advance().text();
      }
      return null;
    }

    private SelectItem parseSelectItem() {
      if (match(TokenType.STAR)) {
        return new Star();
      }
      if (peek().type() == TokenType.COUNT && nextIs(TokenType.LPAREN)) {
        advance();
        expect(TokenType.LPAREN);
        if (match(TokenType.STAR)) {
          expect(TokenType.RPAREN);
          return new CountStar(parseOptionalAlias());
        }
        boolean distinct = match(TokenType.DISTINCT);
        Expr expr = parseExpr();
        expect(TokenType.RPAREN);
        return new CountItem(expr, distinct, parseOptionalAlias());
      }
      if (peek().type() == TokenType.MAX && nextIs(TokenType.LPAREN)) {
        advance();
        expect(TokenType.LPAREN);
        String qualifier = null;
        String column = expectName();
        if (match(TokenType.DOT)) {
          qualifier = column;
          column = expectName();
          if (match(TokenType.DOT)) {
            qualifier = column;
            column = expectName();
          }
        }
        expect(TokenType.RPAREN);
        return new MaxItem(column, parseOptionalAlias(), qualifier);
      }
      if (peek().type() == TokenType.SUM && nextIs(TokenType.LPAREN)) {
        advance();
        expect(TokenType.LPAREN);
        Expr arg = parseExpr();
        expect(TokenType.RPAREN);
        return new ExpressionItem(new SumExpr(arg), parseOptionalAlias());
      }
      return new ExpressionItem(parseExpr(), parseOptionalAlias());
    }

    private OrderItem parseOrderItem() {
      Expr expr = parseExpr();
      boolean descending = false;
      if (match(TokenType.DESC)) {
        descending = true;
      } else {
        match(TokenType.ASC);
      }
      return new OrderItem(expr, descending);
    }

    /** SQL Server {@code SELECT TOP n} / {@code TOP (n)}, stored as the select limit. */
    private Expr parseTop() {
      if (!match(TokenType.TOP)) {
        return null;
      }
      if (match(TokenType.LPAREN)) {
        Expr count = parseExpr();
        expect(TokenType.RPAREN);
        return count;
      }
      return parseLimit();
    }

    private Expr parseLimit() {
      if (match(TokenType.PARAM)) {
        return new Parameter(parameters++);
      }
      return new LiteralExpr(parseLiteral());
    }

    private Statement parseUpdate() {
      expect(TokenType.UPDATE);
      String table = parseTableName();
      expect(TokenType.SET);
      List<Assign> assignments = new ArrayList<>();
      assignments.add(parseAssign());
      while (match(TokenType.COMMA)) {
        assignments.add(parseAssign());
      }
      Update update = new Update(table, assignments, parseOptionalWhere());
      skipForUpdate();
      return update;
    }

    private Assign parseAssign() {
      String column = expectName();
      expect(TokenType.EQ);
      return new Assign(column, parseExpr());
    }

    private Statement parseDelete() {
      expect(TokenType.DELETE);
      expect(TokenType.FROM);
      String table = parseTableName();
      Delete delete = new Delete(table, parseOptionalWhere());
      skipForUpdate();
      return delete;
    }

    private Bool parseOptionalWhere() {
      if (!match(TokenType.WHERE)) {
        return null;
      }
      return parseCondition();
    }

    private Bool parseCondition() {
      Bool left = parseAnd();
      while (match(TokenType.OR)) {
        left = new Or(left, parseAnd());
      }
      return left;
    }

    private Bool parseAnd() {
      Bool left = parsePredicate();
      while (match(TokenType.AND)) {
        left = new And(left, parsePredicate());
      }
      return left;
    }

    private Bool parsePredicate() {
      if (match(TokenType.NOT)) {
        if (peek().type() == TokenType.EXISTS) {
          return new Not(parseExists());
        }
        return new Not(parsePredicate());
      }
      if (peek().type() == TokenType.EXISTS) {
        return parseExists();
      }
      if (match(TokenType.LPAREN)) {
        Bool nested = parseCondition();
        expect(TokenType.RPAREN);
        return nested;
      }
      Expr left = parseExpr();
      if (match(TokenType.IS)) {
        boolean not = match(TokenType.NOT);
        expect(TokenType.NULL);
        return new Pred(new IsNull(left, not));
      }
      if (match(TokenType.NOT)) {
        if (match(TokenType.LIKE)) {
          Expr pattern = parseExpr();
          char escape = 0;
          if (match(TokenType.ESCAPE)) {
            String mark = expect(TokenType.STRING).text();
            if (mark.length() != 1) {
              throw syntax("ESCAPE needs one character");
            }
            escape = mark.charAt(0);
          }
          return new Not(new Pred(new Like(left, pattern, escape)));
        }
        expect(TokenType.IN);
        return parseInList(left, true);
      }
      if (match(TokenType.IN)) {
        return parseInList(left, false);
      }
      if (match(TokenType.LIKE)) {
        Expr pattern = parseExpr();
        char escape = 0;
        if (match(TokenType.ESCAPE)) {
          String mark = expect(TokenType.STRING).text();
          if (mark.length() != 1) {
            throw syntax("ESCAPE needs one character");
          }
          escape = mark.charAt(0);
        }
        return new Pred(new Like(left, pattern, escape));
      }
      return new Pred(new Compare(left, parseCompareOp(), parseExpr()));
    }

    private Bool parseExists() {
      expect(TokenType.EXISTS);
      expect(TokenType.LPAREN);
      Select subquery = (Select) parseSelect();
      expect(TokenType.RPAREN);
      return new Pred(new Ast.Exists(subquery));
    }

    private Bool parseInList(Expr left, boolean not) {
      expect(TokenType.LPAREN);
      if (peek().type() == TokenType.SELECT) {
        Select subquery = (Select) parseSelect();
        expect(TokenType.RPAREN);
        return new Pred(new InSubquery(left, subquery, not));
      }
      List<Expr> values = new ArrayList<>();
      values.add(parseExpr());
      while (match(TokenType.COMMA)) {
        values.add(parseExpr());
      }
      expect(TokenType.RPAREN);
      if (values.isEmpty()) {
        throw syntax("empty IN list");
      }
      Bool combined = null;
      CompareOp op = not ? CompareOp.NE : CompareOp.EQ;
      for (Expr value : values) {
        Bool term = new Pred(new Compare(left, op, value));
        combined =
            combined == null ? term : (not ? new And(combined, term) : new Or(combined, term));
      }
      return combined;
    }

    private CompareOp parseCompareOp() {
      if (match(TokenType.EQ)) {
        return CompareOp.EQ;
      }
      if (match(TokenType.LE)) {
        return CompareOp.LE;
      }
      if (match(TokenType.GE)) {
        return CompareOp.GE;
      }
      if (match(TokenType.NE)) {
        return CompareOp.NE;
      }
      if (match(TokenType.LT)) {
        return CompareOp.LT;
      }
      if (match(TokenType.GT)) {
        return CompareOp.GT;
      }
      throw syntax("expected a comparison");
    }

    private Expr parseExpr() {
      Expr left = parseAdditive();
      while (match(TokenType.CONCAT)) {
        left = new Concat(left, parseAdditive());
      }
      return left;
    }

    private Expr parseAdditive() {
      Expr left = parseTerm();
      while (true) {
        if (match(TokenType.PLUS)) {
          left = new Ast.Arith(left, Ast.ArithOp.ADD, parseTerm());
        } else if (match(TokenType.MINUS)) {
          left = new Ast.Arith(left, Ast.ArithOp.SUB, parseTerm());
        } else {
          return left;
        }
      }
    }

    private Expr parseTerm() {
      Expr left = parseUnary();
      while (true) {
        if (match(TokenType.STAR)) {
          left = new Ast.Arith(left, Ast.ArithOp.MUL, parseUnary());
        } else if (match(TokenType.SLASH)) {
          left = new Ast.Arith(left, Ast.ArithOp.DIV, parseUnary());
        } else {
          return left;
        }
      }
    }

    private Expr parseUnary() {
      if (match(TokenType.MINUS)) {
        // SQL Server: -expr == 0 - expr (NULL propagates).
        return new Ast.Arith(
            new LiteralExpr(new NumberLiteral(0L)), Ast.ArithOp.SUB, parseUnary());
      }
      if (match(TokenType.PLUS)) {
        return parseUnary();
      }
      return parsePrimary();
    }

    private Expr parsePrimary() {
      if (match(TokenType.TRUE)) {
        return new LiteralExpr(new NumberLiteral(1L));
      }
      if (match(TokenType.FALSE)) {
        return new LiteralExpr(new NumberLiteral(0L));
      }
      if (match(TokenType.PARAM)) {
        return new Parameter(parameters++);
      }
      if (peek().type() == TokenType.NUMBER
          || peek().type() == TokenType.FLOAT
          || peek().type() == TokenType.STRING
          || peek().type() == TokenType.NULL) {
        return new LiteralExpr(parseLiteral());
      }
      if (match(TokenType.CASE)) {
        return parseCase();
      }
      if (match(TokenType.CAST)) {
        return parseCast();
      }
      if (match(TokenType.LPAREN)) {
        if (peek().type() == TokenType.SELECT) {
          Select subquery = (Select) parseSelect();
          expect(TokenType.RPAREN);
          return new Ast.ScalarSubquery(subquery);
        }
        Expr nested = parseExpr();
        expect(TokenType.RPAREN);
        return nested;
      }
      if (match(TokenType.IFNULL) || match(TokenType.ISNULL)) {
        expect(TokenType.LPAREN);
        Expr value = parseExpr();
        expect(TokenType.COMMA);
        Expr fallback = parseExpr();
        expect(TokenType.RPAREN);
        return new IfNullExpr(value, fallback);
      }
      if (match(TokenType.COALESCE)) {
        expect(TokenType.LPAREN);
        Expr value = parseExpr();
        expect(TokenType.COMMA);
        Expr result = new IfNullExpr(value, parseExpr());
        while (match(TokenType.COMMA)) {
          result = new IfNullExpr(result, parseExpr());
        }
        expect(TokenType.RPAREN);
        return result;
      }
      if (match(TokenType.NULLIF)) {
        expect(TokenType.LPAREN);
        Expr value = parseExpr();
        expect(TokenType.COMMA);
        Expr other = parseExpr();
        expect(TokenType.RPAREN);
        return new Ast.CaseExpr(
            null,
            List.of(
                new Ast.CaseArm(
                    new Pred(new Compare(value, CompareOp.EQ, other)),
                    null,
                    new LiteralExpr(new NullLiteral()))),
            value);
      }
      if (match(TokenType.SUM)) {
        expect(TokenType.LPAREN);
        Expr arg = parseExpr();
        expect(TokenType.RPAREN);
        return new SumExpr(arg);
      }
      if (peek().type() == TokenType.MAX && nextIs(TokenType.LPAREN)) {
        advance();
        expect(TokenType.LPAREN);
        Expr arg = parseExpr();
        expect(TokenType.RPAREN);
        return new Ast.MaxExpr(arg);
      }
      if (match(TokenType.ABS)) {
        expect(TokenType.LPAREN);
        Expr value = parseExpr();
        expect(TokenType.RPAREN);
        return new Ast.AbsExpr(value);
      }
      if (peek().type() == TokenType.LEFT && nextIs(TokenType.LPAREN)) {
        advance();
        expect(TokenType.LPAREN);
        Expr value = parseExpr();
        expect(TokenType.COMMA);
        Expr length = parseExpr();
        expect(TokenType.RPAREN);
        return new Ast.LeftExpr(value, length);
      }
      if (match(TokenType.TRIM)) {
        expect(TokenType.LPAREN);
        Expr value = parseExpr();
        expect(TokenType.RPAREN);
        return new Ast.TrimExpr(value);
      }
      if (match(TokenType.RTRIM)) {
        expect(TokenType.LPAREN);
        Expr value = parseExpr();
        expect(TokenType.RPAREN);
        return new Ast.RtrimExpr(value);
      }
      if (match(TokenType.LTRIM)) {
        expect(TokenType.LPAREN);
        Expr value = parseExpr();
        expect(TokenType.RPAREN);
        return new Ast.LtrimExpr(value);
      }
      if (match(TokenType.GETDATE)) {
        expect(TokenType.LPAREN);
        expect(TokenType.RPAREN);
        return new Now();
      }
      if (peek().type() == TokenType.DATETIME && nextIs(TokenType.LPAREN)) {
        advance();
        expect(TokenType.LPAREN);
        Token now = expect(TokenType.STRING);
        if (!"now".equals(now.text())) {
          throw syntax("expected 'now'");
        }
        expect(TokenType.RPAREN);
        return new Now();
      }
      if (isName(peek())) {
        String name = advance().text();
        if (match(TokenType.DOT)) {
          String second = expectName();
          if (match(TokenType.DOT)) {
            return new ColumnRef(second, expectName());
          }
          return new ColumnRef(name, second);
        }
        return new ColumnRef(null, name);
      }
      throw syntax("expected an expression");
    }

    private Expr parseCast() {
      expect(TokenType.LPAREN);
      Expr value = parseExpr();
      expect(TokenType.AS);
      String type = expectName();
      int length = -1;
      int scale = -1;
      if (match(TokenType.LPAREN)) {
        length = (int) expect(TokenType.NUMBER).number();
        if (match(TokenType.COMMA)) {
          scale = (int) expect(TokenType.NUMBER).number();
        }
        expect(TokenType.RPAREN);
      }
      expect(TokenType.RPAREN);
      return new Ast.CastExpr(value, type, length, scale);
    }

    private Expr parseCase() {
      Expr operand = null;
      if (peek().type() != TokenType.WHEN) {
        operand = parseExpr();
      }
      List<Ast.CaseArm> arms = new ArrayList<>();
      while (match(TokenType.WHEN)) {
        if (operand == null) {
          Bool cond = parseCondition();
          expect(TokenType.THEN);
          arms.add(new Ast.CaseArm(cond, null, parseExpr()));
        } else {
          Expr whenValue = parseExpr();
          expect(TokenType.THEN);
          arms.add(new Ast.CaseArm(null, whenValue, parseExpr()));
        }
      }
      if (arms.isEmpty()) {
        throw syntax("CASE needs WHEN");
      }
      Expr elseExpr = null;
      if (match(TokenType.ELSE)) {
        elseExpr = parseExpr();
      }
      expect(TokenType.END);
      return new Ast.CaseExpr(operand, arms, elseExpr);
    }

    private Literal parseLiteral() {
      Token token = peek();
      if (match(TokenType.TRUE)) {
        return new NumberLiteral(1L);
      }
      if (match(TokenType.FALSE)) {
        return new NumberLiteral(0L);
      }
      if (match(TokenType.NUMBER)) {
        return new NumberLiteral(token.number());
      }
      if (match(TokenType.FLOAT)) {
        return new Ast.FloatLiteral(token.real());
      }
      if (match(TokenType.STRING)) {
        return new StringLiteral(token.text());
      }
      if (match(TokenType.NULL)) {
        return new NullLiteral();
      }
      throw syntax("expected a literal");
    }

    private Statement parseShutdown() {
      expect(TokenType.SHUTDOWN);
      return new Ast.Shutdown();
    }

    private Statement parseDrop() {
      expect(TokenType.DROP);
      expect(TokenType.TABLE);
      boolean ifExists = false;
      if (match(TokenType.IF)) {
        expect(TokenType.EXISTS);
        ifExists = true;
      }
      return new Ast.DropTable(parseTableName(), ifExists);
    }

    /** 去掉 schema。information_schema 保留前綴，交給執行層回空結果。 */
    private String parseTableName() {
      String name = expect(TokenType.IDENT).text();
      if (!match(TokenType.DOT)) {
        return name;
      }
      String next = expect(TokenType.IDENT).text();
      if ("information_schema".equalsIgnoreCase(name)) {
        return "information_schema." + next;
      }
      return next;
    }

    private void skipForUpdate() {
      if (!match(TokenType.FOR)) {
        return;
      }
      if (peek().type() == TokenType.UPDATE || peek().type() == TokenType.IDENT) {
        advance();
      }
    }

    private void skipGeneratedIdentity() {
      advance();
      while (peek().type() != TokenType.COMMA
          && peek().type() != TokenType.RPAREN
          && peek().type() != TokenType.NOT
          && peek().type() != TokenType.PRIMARY
          && peek().type() != TokenType.UNIQUE
          && peek().type() != TokenType.EOF) {
        if (peek().type() == TokenType.LPAREN) {
          skipParens();
        } else {
          advance();
        }
      }
    }

    private void skipParens() {
      expect(TokenType.LPAREN);
      int depth = 1;
      while (depth > 0 && peek().type() != TokenType.EOF) {
        if (match(TokenType.LPAREN)) {
          depth++;
        } else if (match(TokenType.RPAREN)) {
          depth--;
        } else {
          advance();
        }
      }
    }

    private List<String> parseIdentList() {
      List<String> names = new ArrayList<>();
      names.add(expectName());
      while (match(TokenType.COMMA)) {
        names.add(expectName());
      }
      return names;
    }

    /** 關鍵字當欄位名。限定在名稱位置，子句開頭仍由呼叫端先匹配。 */
    private boolean isName(Token token) {
      return token.type() == TokenType.IDENT || Tokenizer.isKeyword(token.type());
    }

    private String expectName() {
      if (!isName(peek())) {
        throw syntax("expected IDENT");
      }
      return advance().text();
    }

    private boolean nextIs(TokenType type) {
      int next = pos + 1;
      return next < tokens.size() && tokens.get(next).type() == type;
    }

    private boolean match(TokenType type) {
      if (peek().type() != type) {
        return false;
      }
      advance();
      return true;
    }

    private Token expect(TokenType type) {
      if (peek().type() != type) {
        throw syntax("expected " + type);
      }
      return advance();
    }

    private Token peek() {
      return tokens.get(pos);
    }

    private Token advance() {
      Token token = peek();
      if (token.type() != TokenType.EOF) {
        pos++;
      }
      return token;
    }

    private SqlException syntax(String detail) {
      Token token = peek();
      String near = token.type() == TokenType.EOF ? "end of input" : token.text();
      if (near.isEmpty()) {
        near = token.type().name();
      }
      return new SqlException(
          detail + " near '" + near + "' at offset " + token.offset() + ": " + SqlText.snippet(sql));
    }
  }
}
