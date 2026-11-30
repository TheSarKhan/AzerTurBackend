package online.aztrip.common;

import java.util.List;
import java.util.function.Function;

public record PageResponse<T>(List<T> items, int page, int size, long totalElements, int totalPages, boolean hasNext) {

  public static <T> PageResponse<T> of(List<T> items, Paging paging, long total) {
    int pages = (int) Math.ceil(total / (double) paging.size());
    return new PageResponse<>(items, paging.page(), paging.size(), total, pages, paging.page() < pages);
  }

  public <R> PageResponse<R> map(Function<T, R> fn) {
    return new PageResponse<>(items.stream().map(fn).toList(), page, size, totalElements, totalPages, hasNext);
  }
}
