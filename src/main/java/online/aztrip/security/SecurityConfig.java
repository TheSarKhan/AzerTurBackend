package online.aztrip.security;

import java.util.List;
import lombok.RequiredArgsConstructor;
import online.aztrip.common.AppProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {
  private final AppProperties props;

  private static final String[] OPEN_AUTH = {
    "login", "refresh", "register", "verify-email", "forgot-password", "reset-password", "accept-invite"
  };

  @Bean
  SecurityFilterChain chain(HttpSecurity http, JwtAuthenticationFilter jwt, RateLimitFilter rateLimit) throws Exception {
    http.csrf(AbstractHttpConfigurer::disable)
        .cors(Customizer.withDefaults())
        .httpBasic(AbstractHttpConfigurer::disable)
        .formLogin(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .headers(h -> h.frameOptions(f -> f.deny()).contentTypeOptions(Customizer.withDefaults()))
        .exceptionHandling(
            e ->
                e.authenticationEntryPoint(
                        (req, res, ex) -> writeError(res, 401, "UNAUTHENTICATED", "Giriş tələb olunur"))
                    .accessDeniedHandler(
                        (req, res, ex) -> writeError(res, 403, "FORBIDDEN", "Bu əməliyyat üçün icazəniz yoxdur")))
        .addFilterBefore(rateLimit, UsernamePasswordAuthenticationFilter.class)
        .addFilterBefore(jwt, UsernamePasswordAuthenticationFilter.class)
        .authorizeHttpRequests(
            a -> {
              a.dispatcherTypeMatchers(jakarta.servlet.DispatcherType.ERROR).permitAll();
              a.requestMatchers(HttpMethod.OPTIONS, "/**").permitAll();
              a.requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll();
              a.requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll();
              // booking, tracking, cancellation and travel requests need a signed-in customer: there is no guest checkout
              a.requestMatchers("/api/v1/public/bookings", "/api/v1/public/bookings/**", "/api/v1/public/travel-requests", "/api/v1/public/travel-requests/**").hasRole("CUSTOMER");
              a.requestMatchers("/api/v1/public/**").permitAll();
              for (String prefix : List.of("/api/v1/auth/", "/api/v1/business/auth/", "/api/v1/admin/auth/"))
                for (String leaf : OPEN_AUTH) a.requestMatchers(HttpMethod.POST, prefix + leaf).permitAll();
              a.requestMatchers(HttpMethod.POST, "/api/v1/auth/check-email", "/api/v1/auth/google", "/api/v1/auth/login/any", "/api/v1/business/auth/handoff").permitAll();
              a.requestMatchers(HttpMethod.GET, "/api/v1/auth/google").permitAll();
              a.requestMatchers("/api/v1/me/**", "/api/v1/auth/**").hasRole("CUSTOMER");
              a.requestMatchers("/api/v1/business/**").hasRole("BUSINESS");
              a.requestMatchers("/api/v1/admin/**").hasRole("ADMIN");
              a.anyRequest().denyAll();
            });
    return http.build();
  }

  static void writeError(jakarta.servlet.http.HttpServletResponse res, int status, String code, String message)
      throws java.io.IOException {
    res.setStatus(status);
    res.setContentType("application/problem+json");
    res.setCharacterEncoding("UTF-8");
    res.getWriter().write("{\"status\":" + status + ",\"code\":\"" + code + "\",\"detail\":\"" + message + "\"}");
  }

  /** Authentication is token based; this stops Spring Boot from generating a throw-away default user. */
  @Bean
  org.springframework.security.core.userdetails.UserDetailsService noLocalUsers() {
    return username -> {
      throw new org.springframework.security.core.userdetails.UsernameNotFoundException(username);
    };
  }

  @Bean
  PasswordEncoder passwordEncoder() {
    return new BCryptPasswordEncoder(12);
  }

  @Bean
  CorsConfigurationSource corsConfigurationSource() {
    CorsConfiguration c = new CorsConfiguration();
    c.setAllowedOrigins(props.getCorsOrigins());
    c.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
    c.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key", "Accept-Language"));
    c.setExposedHeaders(List.of("Retry-After", "Content-Disposition"));
    c.setAllowCredentials(false);
    c.setMaxAge(3600L);
    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/**", c);
    return source;
  }
}
