package online.aztrip.quotation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import online.aztrip.file.FileService;
import online.aztrip.quotation.QuotationDtos.BankView;
import online.aztrip.quotation.QuotationDtos.Brand;
import online.aztrip.quotation.QuotationDtos.ItemView;
import online.aztrip.quotation.QuotationDtos.OptionView;
import online.aztrip.quotation.QuotationDtos.QuotationView;
import org.junit.jupiter.api.Test;

class QuotationPdfServiceTest {
  private final QuotationPdfService service = new QuotationPdfService(null);

  private static QuotationView sample(int itemsPerOption) {
    List<ItemView> items = new java.util.ArrayList<>();
    for (int i = 1; i <= itemsPerOption; i++)
      items.add(new ItemView("Xidmət " + i + ": otel, transfer və ekskursiya (ə ğ ı ö ş ç ü)", i % 3 + 1, new BigDecimal("125.50"), new BigDecimal("125.50").multiply(BigDecimal.valueOf(i % 3 + 1))));
    OptionView economy = new OptionView(UUID.randomUUID(), "Ekonom paket", "Üç ulduzlu otel, səhər yeməyi daxildir. Ağır çantalar üçün əlavə ödəniş yoxdur.", "3 gün / 2 gecə", null, LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 22), 4, false, new BigDecimal("1200"), List.of("Otel", "Səhər yeməyi", "Transfer", "Bələdçi"), items);
    OptionView premium = new OptionView(UUID.randomUUID(), "Premium paket", null, null, null, null, null, null, true, new BigDecimal("2890.75"), List.of(), List.of(new ItemView("Beş ulduzlu otel", 1, new BigDecimal("2890.75"), new BigDecimal("2890.75"))));
    Brand brand = new Brand("Qafqaz Tur", "Qafqaz Tur MMC", "1234567890", null, "+994 50 123 45 67", "info@qafqaztur.az", "Bakı, Nizami küç. 10", "https://qafqaztur.az", List.of(new BankView("Kapital Bank", "Qafqaz Tur MMC", "AZ21NABZ00000000137010001944", "AZN")));
    return new QuotationView(UUID.randomUUID(), "Q-2026-1001", "Qəbələ və Şəki turu, 4 nəfər", "DRAFT", UUID.randomUUID(), "Əliyev Rəşad", null, null, null, "AZN", "Qiymətlər 4 nəfər üçündür.\nÖdəniş: 50% öncədən.", "Ləğv edildikdə 3 gün öncədən xəbər verilməlidir.",
        LocalDate.of(2026, 12, 31), null, null, null, null, null, null, Instant.parse("2026-12-09T10:00:00Z"), List.of(economy, premium), brand, null);
  }

  @Test
  void rendersValidPdf() throws Exception {
    var pdf = service.render(sample(4), LocalDate.of(2026, 12, 9));
    assertThat(pdf.filename()).isEqualTo("Q-2026-1001.pdf");
    assertThat(new String(pdf.bytes(), 0, 5, StandardCharsets.ISO_8859_1)).isEqualTo("%PDF-");
    assertThat(pdf.bytes().length).isBetween(5_000, 400_000);
    assertThat(new com.lowagie.text.pdf.PdfReader(pdf.bytes()).getNumberOfPages()).isLessThanOrEqualTo(2);
    String out = System.getProperty("pdf.sample.dir");
    if (out != null) Files.write(Path.of(out, "short.pdf"), pdf.bytes());
  }

  @Test
  void longQuotationSplitsAcrossPages() throws Exception {
    var pdf = service.render(sample(60), LocalDate.of(2026, 12, 9));
    assertThat(new com.lowagie.text.pdf.PdfReader(pdf.bytes()).getNumberOfPages()).isGreaterThan(1);
    String out = System.getProperty("pdf.sample.dir");
    if (out != null) Files.write(Path.of(out, "long.pdf"), pdf.bytes());
  }

  private static QuotationView withLogo(UUID logoId) {
    QuotationView q = sample(2);
    Brand b = q.brand();
    return new QuotationView(q.id(), q.code(), q.title(), q.status(), q.customerId(), q.customerName(), q.customerPhone(), q.customerEmail(), q.leadId(), q.currency(), q.notes(), q.terms(), q.validUntil(), q.sentAt(), q.viewedAt(),
        q.decidedAt(), q.decisionNote(), q.selectedOptionId(), q.bookingId(), q.createdAt(), q.options(),
        new Brand(b.name(), b.legalName(), b.voen(), logoId, b.phone(), b.email(), b.address(), b.website(), b.bankAccounts()), null);
  }

  private static byte[] png() throws Exception {
    var img = new java.awt.image.BufferedImage(120, 40, java.awt.image.BufferedImage.TYPE_INT_RGB);
    var g = img.createGraphics();
    g.setColor(java.awt.Color.ORANGE);
    g.fillRect(0, 0, 120, 40);
    g.dispose();
    var out = new java.io.ByteArrayOutputStream();
    javax.imageio.ImageIO.write(img, "png", out);
    return out.toByteArray();
  }

  private static int imageCount(byte[] pdf) throws Exception {
    var reader = new com.lowagie.text.pdf.PdfReader(pdf);
    var res = (com.lowagie.text.pdf.PdfDictionary) com.lowagie.text.pdf.PdfReader.getPdfObject(reader.getPageN(1).get(com.lowagie.text.pdf.PdfName.RESOURCES));
    var xo = res == null ? null : (com.lowagie.text.pdf.PdfDictionary) com.lowagie.text.pdf.PdfReader.getPdfObject(res.get(com.lowagie.text.pdf.PdfName.XOBJECT));
    if (xo == null) return 0;
    int images = 0; // the page-number template is a form XObject too, so count real images only
    for (var key : xo.getKeys()) {
      var d = (com.lowagie.text.pdf.PdfDictionary) com.lowagie.text.pdf.PdfReader.getPdfObject(xo.get(key));
      if (com.lowagie.text.pdf.PdfName.IMAGE.equals(d.get(com.lowagie.text.pdf.PdfName.SUBTYPE))) images++;
    }
    return images;
  }

  private static FileService fileOf(String contentType, byte[] data) {
    FileService files = mock(FileService.class);
    var stored = new FileService.Stored(UUID.randomUUID(), UUID.randomUUID(), "PUBLIC", "logo", contentType, data.length, "x", "k");
    when(files.find(any())).thenReturn(stored);
    when(files.open(any())).thenAnswer(i -> new java.io.ByteArrayInputStream(data));
    return files;
  }

  @Test
  void drawsAPngLogoAndFallsBackToTheNameForWebp() throws Exception {
    UUID logoId = UUID.randomUUID();
    var withPng = new QuotationPdfService(fileOf("image/png", png())).render(withLogo(logoId), LocalDate.of(2026, 12, 9));
    assertThat(imageCount(withPng.bytes())).isEqualTo(1);
    var withWebp = new QuotationPdfService(fileOf("image/webp", new byte[] {1, 2, 3})).render(withLogo(logoId), LocalDate.of(2026, 12, 9));
    assertThat(imageCount(withWebp.bytes())).isZero(); // no logo drawn, the company name stands in
    assertThat(withWebp.bytes()).isNotEmpty();
    var corrupt = new QuotationPdfService(fileOf("image/png", new byte[] {1, 2, 3})).render(withLogo(logoId), LocalDate.of(2026, 12, 9));
    assertThat(imageCount(corrupt.bytes())).isZero(); // a broken file never blocks the PDF
  }

  @Test
  void formatsMoneyAndDates() {
    assertThat(QuotationPdfService.money(new BigDecimal("1200.00"), "AZN")).isEqualTo("1 200 ₼");
    assertThat(QuotationPdfService.money(new BigDecimal("2890.75"), "USD")).isEqualTo("2 890,75 $");
    assertThat(QuotationPdfService.range(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 22))).isEqualTo("20 dekabr – 22 dekabr 2026");
    assertThat(QuotationPdfService.filename("Q-2026-1001")).isEqualTo("Q-2026-1001.pdf");
  }
}
