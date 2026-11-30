package online.aztrip.common;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Small helper for filtered, sorted and paged read queries. Values are always bound as named
 * parameters; only the sort expression comes from a whitelist.
 */
public final class SqlQuery {
  private final String select;
  private final String from;
  private final List<String> where = new ArrayList<>();
  private final Map<String, Object> params = new LinkedHashMap<>();

  public SqlQuery(String select, String from) {
    this.select = select;
    this.from = from;
  }

  public SqlQuery where(String clause) {
    where.add(clause);
    return this;
  }

  public SqlQuery where(String clause, String param, Object value) {
    where.add(clause);
    params.put(param, value);
    return this;
  }

  public SqlQuery whereIf(Object value, String clause, String param) {
    if (value == null) return this;
    if (value instanceof String s && s.isBlank()) return this;
    if (value instanceof java.util.Collection<?> c && c.isEmpty()) return this;
    where.add(clause);
    params.put(param, value);
    return this;
  }

  public SqlQuery param(String name, Object value) {
    params.put(name, value);
    return this;
  }

  private String whereSql() {
    return where.isEmpty() ? "" : " WHERE " + String.join(" AND ", where);
  }

  public <T> PageResponse<T> page(JdbcClient jdbc, Paging paging, String orderBy, RowMapper<T> mapper) {
    String sql =
        "SELECT " + select + " FROM " + from + whereSql() + " ORDER BY " + orderBy + " LIMIT " + (paging.size() + 1)
            + " OFFSET " + paging.offset();
    List<T> rows = jdbc.sql(sql).params(params).query(mapper).list();
    boolean more = rows.size() > paging.size();
    List<T> items = more ? new ArrayList<>(rows.subList(0, paging.size())) : rows;
    long total;
    if (!more && (paging.page() == 1 || !items.isEmpty())) {
      total = paging.offset() + items.size();
    } else {
      total = count(jdbc);
    }
    int pages = (int) Math.ceil(total / (double) paging.size());
    return new PageResponse<>(items, paging.page(), paging.size(), total, pages, more);
  }

  public long count(JdbcClient jdbc) {
    Long n = jdbc.sql("SELECT count(*) FROM " + from + whereSql()).params(params).query(Long.class).single();
    return n == null ? 0 : n;
  }

  public <T> List<T> list(JdbcClient jdbc, String orderBy, int limit, RowMapper<T> mapper) {
    String sql = "SELECT " + select + " FROM " + from + whereSql() + " ORDER BY " + orderBy + " LIMIT " + limit;
    return jdbc.sql(sql).params(params).query(mapper).list();
  }
}
