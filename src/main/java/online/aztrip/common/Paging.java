package online.aztrip.common;

/** One based page number with a hard upper bound on the page size. */
public record Paging(int page, int size) {
  public static final int DEFAULT_SIZE = 20;
  public static final int MAX_SIZE = 100;

  public static Paging of(Integer page, Integer size) {
    int p = page == null || page < 1 ? 1 : Math.min(page, 100_000);
    int s = size == null || size < 1 ? DEFAULT_SIZE : Math.min(size, MAX_SIZE);
    return new Paging(p, s);
  }

  public long offset() {
    return (long) (page - 1) * size;
  }
}
