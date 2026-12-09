package online.aztrip;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import online.aztrip.support.MarketIT;
import org.junit.jupiter.api.Test;

class QuotationPdfIT extends MarketIT {
  private static boolean isPdf(byte[] b) {
    return b.length > 5 && new String(b, 0, 5, StandardCharsets.ISO_8859_1).equals("%PDF-");
  }

  @Test
  void companyAndCustomerDownloadThePdfAndTheLinkCanBeReissued() {
    Company c = approvedCompany("Pdf Səyahət", "4444444444");
    Company other = approvedCompany("Başqa Tur", "5555555555");
    String customerId = post("/api/v1/business/customers", c.token(), m("fullName", "Leyla Həsənova", "phone", "0551234567", "source", "PHONE")).get("$.id");
    var q = post("/api/v1/business/quotations", c.token(), m("title", "Şəki 2 gün", "customerId", customerId, "currency", "AZN", "notes", "Qeyd", "terms", "Şərt", "options", List.of(
        m("title", "Standart", "inclusions", List.of("Otel", "Transfer", " otel  "), "items", List.of(m("description", "Otel", "quantity", 2, "unitPrice", 150.5), m("description", "Transfer", "quantity", 1, "unitPrice", 80))))));
    assertThat(q.status()).isEqualTo(201);
    String id = q.get("$.id");
    assertThat(q.<List<String>>get("$.options[0].inclusions")).containsExactly("Otel", "Transfer"); // trimmed, de-duplicated, order kept

    var draft = download("/api/v1/business/quotations/" + id + "/pdf", c.token());
    assertThat(draft.getStatus()).isEqualTo(200);
    assertThat(draft.getContentType()).isEqualTo("application/pdf");
    assertThat(draft.getHeader("Content-Disposition")).contains("attachment").contains(".pdf");
    assertThat(draft.getHeader("Cache-Control")).contains("no-store");
    assertThat(isPdf(draft.getContentAsByteArray())).isTrue();
    assertThat(download("/api/v1/business/quotations/" + id + "/pdf", other.token()).getStatus()).isEqualTo(404); // another company's offer
    assertThat(download("/api/v1/business/quotations/" + id + "/pdf", null).getStatus()).isEqualTo(401);
    assertThat(post("/api/v1/business/quotations/" + id + "/link", c.token(), null).status()).isEqualTo(409); // not sent yet

    var sent = post("/api/v1/business/quotations/" + id + "/send", c.token(), null);
    assertThat(sent.status()).isEqualTo(200);
    String firstToken = tokenOf(sent.get("$.shareUrl"));
    var publicPdf = download("/api/v1/public/offers/" + firstToken + "/pdf", null);
    assertThat(publicPdf.getStatus()).isEqualTo(200);
    assertThat(isPdf(publicPdf.getContentAsByteArray())).isTrue();
    assertThat(get("/api/v1/business/quotations/" + id, c.token()).<String>get("$.status")).isEqualTo("VIEWED"); // downloading counts as viewing
    assertThat(download("/api/v1/public/offers/not-a-real-token/pdf", null).getStatus()).isEqualTo(404);

    var relinked = post("/api/v1/business/quotations/" + id + "/link", c.token(), null);
    assertThat(relinked.status()).isEqualTo(200);
    String secondToken = tokenOf(relinked.get("$.shareUrl"));
    assertThat(secondToken).isNotEqualTo(firstToken);
    assertThat(download("/api/v1/public/offers/" + firstToken + "/pdf", null).getStatus()).isEqualTo(404); // the old link no longer works
    assertThat(download("/api/v1/public/offers/" + secondToken + "/pdf", null).getStatus()).isEqualTo(200);
    assertThat(post("/api/v1/business/quotations/" + id + "/link", other.token(), null).status()).isEqualTo(404);
  }

  private static String tokenOf(String url) {
    return url.substring(url.lastIndexOf('/') + 1);
  }
}
