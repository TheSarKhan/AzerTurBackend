package online.aztrip.security;

import java.time.Duration;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import online.aztrip.common.ApiException;
import online.aztrip.common.AppProperties;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** Fixed-window counter in Redis. Fails open if Redis is unreachable so an outage never blocks the product. */
@Slf4j
@Component
@RequiredArgsConstructor
public class RateLimiter {
  private final StringRedisTemplate redis;
  private final AppProperties props;

  /** Seconds until the window behind {@code key} closes. */
  public long retryAfter(String key, Duration window) {
    try {
      Long ttl = redis.getExpire("rl:" + key);
      return ttl != null && ttl > 0 ? ttl : window.toSeconds();
    } catch (RuntimeException e) {
      return window.toSeconds();
    }
  }

  public void check(String key, int max, Duration window) {
    if (!props.getRateLimit().isEnabled()) return;
    try {
      String k = "rl:" + key;
      Long n = redis.opsForValue().increment(k);
      if (n != null && n == 1L) redis.expire(k, window);
      if (n != null && n > max) throw ApiException.tooMany("Çox sayda sorğu göndərilib, bir az sonra yenidən cəhd edin");
    } catch (ApiException e) {
      throw e;
    } catch (RuntimeException e) {
      log.warn("Rate limiter unavailable: {}", e.getMessage());
    }
  }
}
