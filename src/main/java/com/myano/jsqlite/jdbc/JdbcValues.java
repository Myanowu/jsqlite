package com.myano.jsqlite.jdbc;

import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class JdbcValues {
  // SQL Server-style datetime text: date-only, or date + time with optional fraction, ' ' or 'T'.
  private static final Pattern DATE_TIME = Pattern.compile(
      "(\\d{4}-\\d{2}-\\d{2})(?:[ T](\\d{2}:\\d{2}:\\d{2})(?:\\.(\\d{1,7}))?)?");

  private JdbcValues() {}

  static String text(Object value) {
    if (value == null) {
      return null;
    }
    if (value instanceof String text) {
      return text;
    }
    return String.valueOf(value);
  }

  static int integer(Object value) throws SQLException {
    long number = longValue(value);
    if (number > Integer.MAX_VALUE || number < Integer.MIN_VALUE) {
      throw new SQLException("integer out of range: " + number);
    }
    return (int) number;
  }

  static long longValue(Object value) throws SQLException {
    if (value == null) {
      return 0L;
    }
    if (value instanceof Long number) {
      return number;
    }
    if (value instanceof Double number) {
      if (Double.isNaN(number) || number != Math.rint(number)
          || number > Long.MAX_VALUE || number < Long.MIN_VALUE) {
        throw new SQLException("not an integer: " + number);
      }
      return number.longValue();
    }
    if (value instanceof Integer number) {
      return number.longValue();
    }
    if (value instanceof String text) {
      String trimmed = text.trim();
      if (trimmed.isEmpty()) {
        // SQL Server: CONVERT(INT, '') = 0
        return 0L;
      }
      try {
        return Long.parseLong(trimmed);
      } catch (NumberFormatException ex) {
        throw new SQLException("not an integer: " + text);
      }
    }
    throw new SQLException("not an integer: " + value);
  }

  static double real(Object value) throws SQLException {
    if (value == null) {
      return 0d;
    }
    if (value instanceof Double number) {
      return number;
    }
    if (value instanceof Long number) {
      return number.doubleValue();
    }
    if (value instanceof String text) {
      String trimmed = text.trim();
      if (trimmed.isEmpty()) {
        // SQL Server: CONVERT(FLOAT, '') = 0
        return 0d;
      }
      try {
        return Double.parseDouble(trimmed);
      } catch (NumberFormatException ex) {
        throw new SQLException("not a real: " + text);
      }
    }
    throw new SQLException("not a real: " + value);
  }

  static byte[] bytes(Object value) throws SQLException {
    if (value == null) {
      return null;
    }
    if (value instanceof byte[] raw) {
      return raw.clone();
    }
    if (value instanceof String text) {
      return text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
    throw new SQLException("not a blob: " + value);
  }

  static java.math.BigDecimal decimal(Object value) throws SQLException {
    if (value == null) {
      return null;
    }
    if (value instanceof Long number) {
      return java.math.BigDecimal.valueOf(number);
    }
    if (value instanceof Double number) {
      return java.math.BigDecimal.valueOf(number);
    }
    if (value instanceof String text) {
      String trimmed = text.trim();
      if (trimmed.isEmpty()) {
        // SQL Server: CONVERT(DECIMAL, '') = 0
        return java.math.BigDecimal.ZERO;
      }
      try {
        return new java.math.BigDecimal(trimmed);
      } catch (NumberFormatException ex) {
        throw new SQLException("not a decimal: " + text);
      }
    }
    throw new SQLException("not a decimal: " + value);
  }

  static boolean bool(Object value) throws SQLException {
    if (value == null) {
      return false;
    }
    return longValue(value) != 0L;
  }

  static Timestamp timestamp(Object value) throws SQLException {
    if (value == null) {
      return null;
    }
    String text = text(value).trim();
    if (!text.isEmpty() && text.chars().allMatch(Character::isDigit)) {
      if (text.length() < 10 || text.length() > 13) {
        throw new SQLException("cannot read timestamp: " + text);
      }
      long raw = Long.parseLong(text);
      long millis = text.length() == 13 ? raw : raw * 1000L;
      return Timestamp.from(Instant.ofEpochMilli(millis));
    }
    Matcher matcher = DATE_TIME.matcher(text);
    if (!matcher.matches()) {
      throw new SQLException("cannot read timestamp: " + text);
    }
    try {
      LocalDateTime time;
      if (matcher.group(2) == null) {
        // Date-only text (e.g. '2026-10-22') reads as midnight, matching SQL Server date→datetime.
        time =
            java.time.LocalDate.parse(matcher.group(1), DateTimeFormatter.ISO_LOCAL_DATE)
                .atStartOfDay();
      } else {
        time =
            LocalDateTime.parse(
                matcher.group(1) + ' ' + matcher.group(2),
                DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
      }
      String fraction = matcher.group(3);
      if (fraction != null) {
        int nanos = Integer.parseInt(fraction);
        for (int i = fraction.length(); i < 9; i++) {
          nanos *= 10;
        }
        time = time.withNano(nanos);
      }
      return Timestamp.from(time.toInstant(ZoneOffset.UTC));
    } catch (DateTimeParseException ex) {
      throw new SQLException("cannot read timestamp: " + text);
    }
  }

  static String typeName(Object value) {
    if (value instanceof Long || value instanceof Integer) {
      return "INTEGER";
    }
    if (value instanceof Double) {
      return "REAL";
    }
    if (value instanceof byte[]) {
      return "BLOB";
    }
    if (value instanceof String) {
      return "TEXT";
    }
    return "NULL";
  }
}
