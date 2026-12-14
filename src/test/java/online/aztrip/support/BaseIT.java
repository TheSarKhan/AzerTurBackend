package online.aztrip.support;

import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class BaseIT {
  static final PostgreSQLContainer PG = new PostgreSQLContainer("postgres:17-alpine");
  static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

  static {
    PG.start();
    REDIS.start();
  }

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", PG::getJdbcUrl);
    r.add("spring.datasource.username", PG::getUsername);
    r.add("spring.datasource.password", PG::getPassword);
    r.add("spring.data.redis.host", REDIS::getHost);
    r.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
  }

  @Autowired protected MockMvc mvc;
  @Autowired protected JdbcClient jdbc;

  public record Res(int status, String body) {
    public DocumentContext json() {
      return JsonPath.parse(body);
    }

    public <T> T get(String path) {
      return json().read(path);
    }
  }

  protected String toJson(Object o) {
    if (o == null) return "{}";
    if (o instanceof String s) return s;
    return JsonSupport.write(o);
  }

  protected Res call(String method, String path, String token, Object body) {
    try {
      MockHttpServletRequestBuilder b = MockMvcRequestBuilders.request(org.springframework.http.HttpMethod.valueOf(method), path);
      if (token != null) b.header("Authorization", "Bearer " + token);
      if (body != null) b.contentType(MediaType.APPLICATION_JSON).content(toJson(body));
      MvcResult r = mvc.perform(b).andReturn();
      return new Res(r.getResponse().getStatus(), r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /** For binary downloads (PDF): the status, headers and raw bytes. */
  protected org.springframework.mock.web.MockHttpServletResponse download(String path, String token) {
    try {
      MockHttpServletRequestBuilder b = MockMvcRequestBuilders.get(path);
      if (token != null) b.header("Authorization", "Bearer " + token);
      return mvc.perform(b).andReturn().getResponse();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /** Signs a customer up, confirms the address as the link in the letter would, and signs in. */
  protected Res registerCustomer(String email, String password, String fullName) {
    Res reg = post("/api/v1/auth/register", null, m("email", email, "password", password, "fullName", fullName));
    org.assertj.core.api.Assertions.assertThat(reg.status()).as(reg.body()).isEqualTo(202);
    confirmEmail(email);
    Res in = post("/api/v1/auth/login", null, m("email", email, "password", password));
    org.assertj.core.api.Assertions.assertThat(in.status()).as(in.body()).isEqualTo(200);
    return in;
  }

  protected void confirmEmail(String email) {
    jdbc.sql("UPDATE users SET email_verified_at = now() WHERE lower(email) = lower(:e)").param("e", email).update();
  }

  protected Res get(String path, String token) { return call("GET", path, token, null); }
  protected Res post(String path, String token, Object body) { return call("POST", path, token, body); }
  protected Res put(String path, String token, Object body) { return call("PUT", path, token, body); }
  protected Res patch(String path, String token, Object body) { return call("PATCH", path, token, body); }
  protected Res delete(String path, String token) { return call("DELETE", path, token, null); }

  protected static Map<String, Object> m(Object... kv) {
    Map<String, Object> map = new java.util.LinkedHashMap<>();
    for (int i = 0; i < kv.length; i += 2) map.put((String) kv[i], kv[i + 1]);
    return map;
  }

  protected static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0, 0, 0, 0, 0};
  protected static final byte[] PDF = "%PDF-1.4\n%test".getBytes(java.nio.charset.StandardCharsets.UTF_8);

  protected Res upload(String token, String purpose, byte[] data, String name) {
    try {
      var file = new org.springframework.mock.web.MockMultipartFile("file", name, "application/octet-stream", data);
      MvcResult r = mvc.perform(MockMvcRequestBuilders.multipart("/api/v1/business/files").file(file).param("purpose", purpose).header("Authorization", "Bearer " + token)).andReturn();
      return new Res(r.getResponse().getStatus(), r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  protected String adminToken() {
    return post("/api/v1/admin/auth/login", null, m("email", "admin@aztrip.test", "password", "AdminPass123")).get("$.accessToken");
  }
}
