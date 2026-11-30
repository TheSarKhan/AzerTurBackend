package online.aztrip.support;

import tools.jackson.databind.json.JsonMapper;

final class JsonSupport {
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private JsonSupport() {}

  static String write(Object o) {
    return MAPPER.writeValueAsString(o);
  }
}
