package online.aztrip.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.identity.UserType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {
  private final JwtService jwt;
  private final PrincipalLoader loader;

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String header = request.getHeader("Authorization");
    if (header != null && header.regionMatches(true, 0, "Bearer ", 0, 7)) {
      jwt.parse(header.substring(7).trim()).ifPresent(token -> authenticate(token));
    }
    chain.doFilter(request, response);
  }

  private void authenticate(org.springframework.security.oauth2.jwt.Jwt token) {
    try {
      UUID userId = UUID.fromString(token.getSubject());
      UserType type = UserType.valueOf(token.getClaimAsString("typ"));
      UUID companyId = token.getClaimAsString("cid") == null ? null : UUID.fromString(token.getClaimAsString("cid"));
      UUID memberId = token.getClaimAsString("mid") == null ? null : UUID.fromString(token.getClaimAsString("mid"));
      UUID sessionId = UUID.fromString(token.getClaimAsString("sid"));
      loader
          .load(userId, type, companyId, memberId)
          .ifPresent(
              s -> {
                List<GrantedAuthority> authorities = new ArrayList<>();
                authorities.add(new SimpleGrantedAuthority("ROLE_" + type.name()));
                s.permissions().forEach(p -> authorities.add(new SimpleGrantedAuthority(p)));
                var principal = new AuthPrincipal(userId, type, companyId, memberId, sessionId, s.companyStatus());
                SecurityContextHolder.getContext()
                    .setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, authorities));
              });
    } catch (RuntimeException ignored) {
      // malformed claims: treat as unauthenticated
    }
  }
}
