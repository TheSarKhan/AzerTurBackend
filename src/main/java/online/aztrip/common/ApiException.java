package online.aztrip.common;

import java.util.Map;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/** Business error carrying a stable machine readable code; the UI translates by code. */
@Getter
public class ApiException extends RuntimeException {
  private final HttpStatus status;
  private final String code;
  private final transient Map<String, String> fields;

  public ApiException(HttpStatus status, String code, String message) {
    this(status, code, message, Map.of());
  }

  public ApiException(HttpStatus status, String code, String message, Map<String, String> fields) {
    super(message, null, false, false);
    this.status = status;
    this.code = code;
    this.fields = fields;
  }

  public static ApiException badRequest(String code, String message) {
    return new ApiException(HttpStatus.BAD_REQUEST, code, message);
  }

  public static ApiException invalid(String field, String code, String message) {
    return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, code, message, Map.of(field, message));
  }

  public static ApiException unauthorized(String code, String message) {
    return new ApiException(HttpStatus.UNAUTHORIZED, code, message);
  }

  public static ApiException forbidden(String code, String message) {
    return new ApiException(HttpStatus.FORBIDDEN, code, message);
  }

  public static ApiException notFound(String code, String message) {
    return new ApiException(HttpStatus.NOT_FOUND, code, message);
  }

  public static ApiException conflict(String code, String message) {
    return new ApiException(HttpStatus.CONFLICT, code, message);
  }

  public static ApiException tooMany(String message) {
    return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", message);
  }
}
