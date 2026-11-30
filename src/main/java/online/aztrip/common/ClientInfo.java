package online.aztrip.common;

import jakarta.servlet.http.HttpServletRequest;

public record ClientInfo(String ip, String userAgent) {
  public static ClientInfo from(HttpServletRequest r) {
    String ua = r.getHeader("User-Agent");
    return new ClientInfo(r.getRemoteAddr(), ua == null ? null : ua.substring(0, Math.min(ua.length(), 300)));
  }
}
