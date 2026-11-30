package online.aztrip.common;

import java.util.Map;

/** Turns a user supplied "field,dir" value into a safe ORDER BY expression. */
public final class Sorts {
  private Sorts() {}

  public static String order(String sort, Map<String, String> allowed, String fallback, String tieBreaker) {
    String expr = fallback;
    if (sort != null && !sort.isBlank()) {
      String[] parts = sort.split(",");
      String column = allowed.get(parts[0].trim());
      if (column != null) {
        boolean desc = parts.length > 1 && parts[1].trim().equalsIgnoreCase("desc");
        expr = column + (desc ? " DESC" : " ASC") + " NULLS LAST";
      }
    }
    return tieBreaker == null ? expr : expr + ", " + tieBreaker;
  }
}
