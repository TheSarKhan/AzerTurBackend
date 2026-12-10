package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import com.jayway.jsonpath.JsonPath;
import online.aztrip.support.BaseIT;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

class AvatarIT extends BaseIT {
  private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 0};

  private Res send(String token, byte[] data) throws Exception {
    var request = MockMvcRequestBuilders.multipart("/api/v1/auth/avatar").file(new MockMultipartFile("file", "me.png", "image/png", data));
    if (token != null) request.header("Authorization", "Bearer " + token);
    var response = mvc.perform(request).andReturn().getResponse();
    return new Res(response.getStatus(), response.getContentAsString());
  }

  @Test
  void customerSetsReplacesAndRemovesTheProfilePhoto() throws Exception {
    String token = post("/api/v1/auth/register", null, m("email", "photo@example.com", "password", "Secret123")).get("$.accessToken");

    var first = send(token, PNG);
    assertThat(first.status()).isEqualTo(200);
    String firstId = JsonPath.read(first.body(), "$.user.avatarFileId");
    assertThat(get("/api/v1/public/files/" + firstId, null).status()).isEqualTo(200);
    assertThat((String) get("/api/v1/auth/me", token).get("$.user.avatarFileId")).isEqualTo(firstId);

    var second = send(token, PNG);
    String secondId = JsonPath.read(second.body(), "$.user.avatarFileId");
    assertThat(secondId).isNotEqualTo(firstId);
    assertThat(get("/api/v1/public/files/" + firstId, null).status()).isEqualTo(404);

    var removed = delete("/api/v1/auth/avatar", token);
    assertThat(removed.status()).isEqualTo(200);
    assertThat((Object) removed.get("$.user.avatarFileId")).isNull();
    assertThat(get("/api/v1/public/files/" + secondId, null).status()).isEqualTo(404);
  }

  @Test
  void onlyImagesFromSignedInCustomers() throws Exception {
    String token = post("/api/v1/auth/register", null, m("email", "nophoto@example.com", "password", "Secret123")).get("$.accessToken");
    assertThat(send(token, "%PDF-1.7 not a picture".getBytes()).status()).isEqualTo(422);
    assertThat(send(null, PNG).status()).isEqualTo(401);
  }
}
