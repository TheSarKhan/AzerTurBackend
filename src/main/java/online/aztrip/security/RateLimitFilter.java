package online.aztrip.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import lombok.RequiredArgsConstructor;
import online.aztrip.common.ApiException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Abuse protection for unauthenticated, expensive or sensitive endpoints. */
@Component
@RequiredArgsConstructor
public class RateLimitFilter extends OncePerRequestFilter {
  private record Rule(String method, String suffix, String name, int max, Duration window) {}

  private static final List<Rule> RULES =
      List.of(
          new Rule("POST", "/auth/login", "login", 20, Duration.ofMinutes(5)),
          new Rule("POST", "/auth/login/any", "login", 20, Duration.ofMinutes(5)),
          new Rule("POST", "/auth/handoff", "login", 20, Duration.ofMinutes(5)),
          new Rule("POST", "/auth/register", "register", 10, Duration.ofHours(1)),
          new Rule("POST", "/auth/verification-email", "verification", 5, Duration.ofHours(1)),
          new Rule("POST", "/auth/google", "google", 20, Duration.ofMinutes(5)),
          new Rule("POST", "/auth/avatar", "avatar", 20, Duration.ofHours(1)),
          new Rule("POST", "/auth/forgot-password", "forgot", 5, Duration.ofHours(1)),
          new Rule("POST", "/auth/reset-password", "reset", 10, Duration.ofHours(1)),
          new Rule("POST", "/auth/refresh", "refresh", 60, Duration.ofMinutes(5)),
          new Rule("POST", "/public/bookings", "booking", 20, Duration.ofHours(1)),
          new Rule("POST", "/public/bookings/track", "track", 20, Duration.ofMinutes(10)),
          new Rule("POST", "/public/travel-requests", "request", 10, Duration.ofHours(1)),
          new Rule("POST", "/public/partners/register", "partner", 5, Duration.ofHours(1)),
          new Rule("POST", "/public/partners/apply", "partner", 5, Duration.ofHours(1)),
          new Rule("POST", "/public/contact", "contact", 5, Duration.ofHours(1)),
          new Rule("POST", "/public/inquiries", "inquiry", 10, Duration.ofHours(1)));

  private final RateLimiter limiter;

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return !request.getRequestURI().startsWith("/api/v1/") || "GET".equals(request.getMethod());
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String path = request.getRequestURI();
    long retryAfter = 60;
    Rule hit = null;
    try {
      for (Rule r : RULES) {
        if (r.method().equals(request.getMethod()) && path.endsWith(r.suffix()) && path.startsWith("/api/v1/")) {
          hit = r;
          limiter.check(r.name() + ":" + request.getRemoteAddr(), r.max(), r.window());
          break;
        }
      }
    } catch (ApiException e) {
      response.setStatus(429);
      if (hit != null) retryAfter = limiter.retryAfter(hit.name() + ":" + request.getRemoteAddr(), hit.window());
      response.setHeader("Retry-After", Long.toString(retryAfter));
      response.setContentType("application/problem+json");
      response.setCharacterEncoding("UTF-8");
      response.getWriter()
          .write("{\"status\":429,\"title\":\"Too Many Requests\",\"code\":\"RATE_LIMITED\",\"detail\":\"" + e.getMessage() + "\"}");
      return;
    }
    chain.doFilter(request, response);
  }
}
