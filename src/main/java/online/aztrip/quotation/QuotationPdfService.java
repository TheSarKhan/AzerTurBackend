package online.aztrip.quotation;

import com.lowagie.text.Chunk;
import com.lowagie.text.Document;
import com.lowagie.text.DocumentException;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.Image;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfContentByte;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfPageEventHelper;
import com.lowagie.text.pdf.PdfTemplate;
import com.lowagie.text.pdf.PdfWriter;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import online.aztrip.file.FileService;
import online.aztrip.quotation.QuotationDtos.Brand;
import online.aztrip.quotation.QuotationDtos.ItemView;
import online.aztrip.quotation.QuotationDtos.OptionView;
import online.aztrip.quotation.QuotationDtos.QuotationView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Renders a quotation as a branded A4 PDF on the server, so the file the company downloads, the file the customer
 * downloads from the public link, and any later e-mail attachment are the same bytes.
 */
@Service
@RequiredArgsConstructor
public class QuotationPdfService {
  private static final Logger log = LoggerFactory.getLogger(QuotationPdfService.class);

  public record Pdf(String filename, byte[] bytes) {}

  private static final Color PRIMARY = new Color(0xC2, 0x41, 0x0C);
  private static final Color FG = new Color(0x18, 0x21, 0x2F);
  private static final Color FG2 = new Color(0x4B, 0x55, 0x63);
  private static final Color MUTED = new Color(0x6B, 0x72, 0x80);
  private static final Color LINE = new Color(0xE5, 0xE7, 0xEB);
  private static final Color TINT = new Color(0xFF, 0xF7, 0xED);
  private static final Color HEAD = new Color(0xF5, 0xF6, 0xF8);

  private static final String[] MONTHS = {"yanvar", "fevral", "mart", "aprel", "may", "iyun", "iyul", "avqust", "sentyabr", "oktyabr", "noyabr", "dekabr"};
  private static final Map<String, String> SYMBOLS = Map.of("AZN", "₼", "USD", "$", "EUR", "€");

  private final FileService files;

  private volatile byte[] regularBytes;
  private volatile byte[] boldBytes;

  private byte[] font(boolean bold) {
    byte[] cached = bold ? boldBytes : regularBytes;
    if (cached != null) return cached;
    String path = bold ? "/fonts/NotoSans-Bold.ttf" : "/fonts/NotoSans-Regular.ttf";
    try (InputStream in = QuotationPdfService.class.getResourceAsStream(path)) {
      if (in == null) throw new IllegalStateException("PDF font missing: " + path);
      byte[] data = in.readAllBytes();
      if (bold) boldBytes = data;
      else regularBytes = data;
      return data;
    } catch (IOException e) {
      throw new IllegalStateException("PDF font unreadable: " + path, e);
    }
  }

  // ---------------- formatting ----------------
  static String money(BigDecimal amount, String currency) {
    DecimalFormatSymbols sym = new DecimalFormatSymbols(Locale.ROOT);
    sym.setGroupingSeparator(' ');
    sym.setDecimalSeparator(',');
    boolean whole = amount.stripTrailingZeros().scale() <= 0;
    DecimalFormat f = new DecimalFormat(whole ? "#,##0" : "#,##0.00", sym);
    return f.format(amount) + " " + SYMBOLS.getOrDefault(currency, currency);
  }

  static String date(LocalDate d, boolean withYear) {
    if (d == null) return "";
    return d.getDayOfMonth() + " " + MONTHS[d.getMonthValue() - 1] + (withYear ? " " + d.getYear() : "");
  }

  static String range(LocalDate from, LocalDate to) {
    if (from == null) return "";
    if (to == null || to.equals(from)) return date(from, true);
    return from.getYear() == to.getYear() ? date(from, false) + " – " + date(to, true) : date(from, true) + " – " + date(to, true);
  }

  static String filename(String code) {
    return code.replaceAll("[^A-Za-z0-9._-]", "_") + ".pdf";
  }

  // ---------------- rendering ----------------
  public Pdf render(QuotationView q, LocalDate issuedOn) {
    try {
      return new Pdf(filename(q.code()), build(q, issuedOn));
    } catch (DocumentException | IOException e) {
      throw new IllegalStateException("Quotation PDF failed: " + q.code(), e);
    }
  }

  private byte[] build(QuotationView q, LocalDate issuedOn) throws DocumentException, IOException {
    BaseFont reg = BaseFont.createFont("NotoSans-Regular.ttf", BaseFont.IDENTITY_H, BaseFont.EMBEDDED, true, font(false), null);
    BaseFont bold = BaseFont.createFont("NotoSans-Bold.ttf", BaseFont.IDENTITY_H, BaseFont.EMBEDDED, true, font(true), null);
    Fonts f = new Fonts(reg, bold);

    ByteArrayOutputStream out = new ByteArrayOutputStream(32 * 1024);
    Document doc = new Document(PageSize.A4, 42, 42, 40, 56);
    PdfWriter writer = PdfWriter.getInstance(doc, out);
    writer.setPdfVersion(PdfWriter.VERSION_1_6);
    writer.setCompressionLevel(9);
    writer.setPageEvent(new Footer(f));
    doc.addTitle(q.title());
    doc.addSubject("Təklif " + q.code());
    doc.addCreator("AzTrip");
    if (q.brand() != null && q.brand().name() != null) doc.addAuthor(q.brand().name());
    doc.open();

    doc.add(header(q, f, issuedOn));
    doc.add(rule());
    doc.add(intro(q, f));
    for (OptionView o : q.options()) {
      doc.add(optionTable(o, q.currency(), f));
      doc.add(spacer(14));
    }
    textSection(doc, "Qeydlər", q.notes(), f);
    textSection(doc, "Şərtlər", q.terms(), f);
    banks(doc, q.brand(), f);
    doc.close();
    return out.toByteArray();
  }

  private record Fonts(BaseFont reg, BaseFont bold) {
    Font r(float size, Color c) { return new Font(reg, size, Font.NORMAL, c); }
    Font b(float size, Color c) { return new Font(bold, size, Font.NORMAL, c); }
  }

  private PdfPTable header(QuotationView q, Fonts f, LocalDate issuedOn) throws DocumentException {
    Brand b = q.brand();
    PdfPTable t = new PdfPTable(new float[] {62, 38});
    t.setWidthPercentage(100);

    PdfPCell left = noBorder();
    Image logo = logo(b);
    if (logo != null) {
      logo.scaleToFit(150, 54);
      left.addElement(logo);
      Paragraph name = new Paragraph(b.name(), f.b(11, FG)); name.setLeading(14);
      name.setSpacingBefore(6);
      left.addElement(name);
    } else if (b != null && b.name() != null) {
      left.addElement(new Paragraph(b.name(), f.b(20, FG)));
    }
    if (b != null) {
      if (notBlank(b.legalName()) && !b.legalName().equalsIgnoreCase(b.name())) left.addElement(small(b.legalName(), f));
      if (notBlank(b.voen())) left.addElement(small("VÖEN: " + b.voen(), f));
      if (notBlank(b.phone())) left.addElement(small(b.phone(), f));
      if (notBlank(b.email())) left.addElement(small(b.email(), f));
      if (notBlank(b.website())) left.addElement(small(b.website(), f));
      if (notBlank(b.address())) left.addElement(small(b.address(), f));
    }
    t.addCell(left);

    PdfPCell right = noBorder();
    Paragraph label = new Paragraph("TƏKLİF", f.b(22, PRIMARY));
    label.setAlignment(Element.ALIGN_RIGHT);
    right.addElement(label);
    right.addElement(rightLine("№ " + q.code(), f.b(10, FG)));
    if (issuedOn != null) right.addElement(rightLine("Tarix: " + date(issuedOn, true), f.r(9, FG2)));
    if (q.validUntil() != null) right.addElement(rightLine("Etibarlıdır: " + date(q.validUntil(), true) + " tarixinədək", f.r(9, FG2)));
    t.addCell(right);
    return t;
  }

  private Paragraph rightLine(String text, Font font) {
    Paragraph p = new Paragraph(text, font);
    p.setAlignment(Element.ALIGN_RIGHT);
    p.setSpacingBefore(2);
    return p;
  }

  private Paragraph small(String text, Fonts f) {
    Paragraph p = new Paragraph(text, f.r(8.5f, MUTED));
    p.setSpacingBefore(1);
    return p;
  }

  private PdfPTable rule() throws DocumentException {
    PdfPTable t = new PdfPTable(1);
    t.setWidthPercentage(100);
    t.setSpacingBefore(14);
    t.setSpacingAfter(16);
    PdfPCell c = new PdfPCell(new Phrase(" ", new Font(Font.HELVETICA, 1)));
    c.setBorder(Rectangle.BOTTOM);
    c.setBorderColorBottom(PRIMARY);
    c.setBorderWidthBottom(2f);
    c.setFixedHeight(2);
    c.setPadding(0);
    t.addCell(c);
    return t;
  }

  private Element intro(QuotationView q, Fonts f) {
    Paragraph p = new Paragraph();
    if (notBlank(q.customerName())) {
      p.add(new Chunk("Hazırlanıb: ", f.r(9.5f, MUTED)));
      p.add(new Chunk(q.customerName(), f.b(10.5f, FG)));
      p.add(Chunk.NEWLINE);
    }
    p.add(new Chunk(q.title(), f.b(16, FG)));
    p.setSpacingAfter(12);
    p.setLeading(21);
    return p;
  }

  private Element spacer(float h) {
    Paragraph p = new Paragraph(" ", new Font(Font.HELVETICA, 1));
    p.setLeading(h);
    p.setSpacingAfter(0);
    return p;
  }

  private PdfPTable optionTable(OptionView o, String currency, Fonts f) throws DocumentException {
    PdfPTable t = new PdfPTable(new float[] {54, 10, 18, 18});
    t.setWidthPercentage(100);
    // Short options stay on one page; a long one splits and repeats its title and column headings.
    t.setKeepTogether(o.items().size() <= 12);
    t.setHeaderRows(2);

    PdfPCell head = new PdfPCell();
    head.setColspan(4);
    head.setBackgroundColor(TINT);
    head.setBorder(Rectangle.BOX);
    head.setBorderColor(LINE);
    head.setPadding(9);
    Paragraph title = new Paragraph();
    title.add(new Chunk(o.title(), f.b(12, FG)));
    if (o.recommended()) title.add(new Chunk("   Tövsiyə olunur", f.b(8.5f, PRIMARY)));
    head.addElement(title);
    List<String> meta = new ArrayList<>();
    if (notBlank(o.duration())) meta.add(o.duration());
    String dates = range(o.startDate(), o.endDate());
    if (!dates.isEmpty()) meta.add(dates);
    if (o.travelers() != null) meta.add(o.travelers() + " nəfər");
    if (!meta.isEmpty()) {
      Paragraph m = new Paragraph(String.join("  ·  ", meta), f.r(9, FG2));
      m.setSpacingBefore(3);
      head.addElement(m);
    }
    if (o.inclusions() != null && !o.inclusions().isEmpty()) {
      Paragraph inc = new Paragraph();
      inc.setLeading(13);
      inc.setSpacingBefore(6);
      inc.add(new Chunk("Daxildir:  ", f.b(9, PRIMARY)));
      inc.add(new Chunk(String.join("   •   ", o.inclusions()), f.r(9.5f, FG)));
      head.addElement(inc);
    }
    if (notBlank(o.description())) {
      Paragraph d = new Paragraph(o.description().strip(), f.r(9.5f, FG2));
      d.setLeading(13);
      d.setSpacingBefore(6);
      head.addElement(d);
    }
    t.addCell(head);

    t.addCell(colHead("Təsvir", Element.ALIGN_LEFT, f));
    t.addCell(colHead("Say", Element.ALIGN_RIGHT, f));
    t.addCell(colHead("Vahid qiymət", Element.ALIGN_RIGHT, f));
    t.addCell(colHead("Məbləğ", Element.ALIGN_RIGHT, f));

    for (ItemView i : o.items()) {
      t.addCell(body(i.description(), Element.ALIGN_LEFT, f.r(9.5f, FG)));
      t.addCell(body(String.valueOf(i.quantity()), Element.ALIGN_RIGHT, f.r(9.5f, FG)));
      t.addCell(body(money(i.unitPrice(), currency), Element.ALIGN_RIGHT, f.r(9.5f, FG)));
      t.addCell(body(money(i.total(), currency), Element.ALIGN_RIGHT, f.r(9.5f, FG)));
    }

    PdfPCell totalLabel = body("Cəmi", Element.ALIGN_RIGHT, f.b(10.5f, FG));
    totalLabel.setColspan(3);
    totalLabel.setBackgroundColor(HEAD);
    t.addCell(totalLabel);
    PdfPCell total = body(money(o.total(), currency), Element.ALIGN_RIGHT, f.b(11.5f, PRIMARY));
    total.setBackgroundColor(HEAD);
    t.addCell(total);
    return t;
  }

  private PdfPCell colHead(String text, int align, Fonts f) {
    PdfPCell c = new PdfPCell(new Phrase(text, f.b(8, MUTED)));
    c.setHorizontalAlignment(align);
    c.setBorder(Rectangle.LEFT | Rectangle.RIGHT | Rectangle.BOTTOM);
    c.setBorderColor(LINE);
    c.setPaddingTop(7);
    c.setPaddingBottom(5);
    c.setPaddingLeft(9);
    c.setPaddingRight(9);
    return c;
  }

  private PdfPCell body(String text, int align, Font font) {
    PdfPCell c = new PdfPCell(new Phrase(text, font));
    c.setHorizontalAlignment(align);
    c.setBorder(Rectangle.LEFT | Rectangle.RIGHT | Rectangle.BOTTOM);
    c.setBorderColor(LINE);
    c.setPaddingTop(6);
    c.setPaddingBottom(6);
    c.setPaddingLeft(9);
    c.setPaddingRight(9);
    return c;
  }

  /** A heading and its body in one borderless cell: stays together when it fits a page, splits only when it is longer. */
  private PdfPTable block(String heading, List<Paragraph> body, Fonts f) {
    PdfPTable t = new PdfPTable(1);
    t.setWidthPercentage(100);
    t.setSpacingBefore(4);
    t.setSpacingAfter(10);
    PdfPCell c = noBorder();
    Paragraph h = new Paragraph(heading, f.b(10.5f, FG));
    h.setLeading(14);
    h.setSpacingAfter(3);
    c.addElement(h);
    body.forEach(c::addElement);
    t.addCell(c);
    return t;
  }

  private void textSection(Document doc, String heading, String text, Fonts f) throws DocumentException {
    if (!notBlank(text)) return;
    Paragraph p = new Paragraph(text.strip(), f.r(9.5f, FG2));
    p.setLeading(13.5f);
    doc.add(block(heading, List.of(p), f));
  }

  private void banks(Document doc, Brand b, Fonts f) throws DocumentException {
    if (b == null || b.bankAccounts() == null || b.bankAccounts().isEmpty()) return;
    List<Paragraph> lines = new ArrayList<>();
    for (var a : b.bankAccounts()) {
      Paragraph p = new Paragraph();
      p.setLeading(13);
      p.setSpacingAfter(4);
      p.add(new Chunk(a.bankName() == null ? "Bank" : a.bankName(), f.b(9.5f, FG)));
      if (notBlank(a.currency())) p.add(new Chunk("  (" + a.currency() + ")", f.r(9, MUTED)));
      p.add(Chunk.NEWLINE);
      if (notBlank(a.accountHolder())) p.add(new Chunk(a.accountHolder() + "   ", f.r(9.5f, FG2)));
      if (notBlank(a.iban())) p.add(new Chunk("IBAN: " + a.iban(), f.r(9.5f, FG2)));
      lines.add(p);
    }
    doc.add(block("Ödəniş rekvizitləri", lines, f));
  }

  private Image logo(Brand b) {
    if (b == null || b.logoFileId() == null) return null;
    try {
      var stored = files.find(b.logoFileId());
      // OpenPDF reads JPEG and PNG; a WebP logo falls back to the company name in text.
      if (!"image/png".equals(stored.contentType()) && !"image/jpeg".equals(stored.contentType())) return null;
      try (InputStream in = files.open(stored)) {
        return Image.getInstance(in.readAllBytes());
      }
    } catch (Exception e) {
      log.warn("Quotation PDF: logo {} unavailable: {}", b.logoFileId(), e.toString());
      return null;
    }
  }

  private static PdfPCell noBorder() {
    PdfPCell c = new PdfPCell();
    c.setBorder(Rectangle.NO_BORDER);
    c.setPadding(0);
    return c;
  }

  private static boolean notBlank(String s) {
    return s != null && !s.isBlank();
  }

  /** "AzTrip vasitəsilə hazırlanıb" on the left, "Səhifə 1 / 2" on the right of every page. */
  private static final class Footer extends PdfPageEventHelper {
    private final Fonts f;
    private PdfTemplate total;

    Footer(Fonts f) {
      this.f = f;
    }

    @Override
    public void onOpenDocument(PdfWriter writer, Document document) {
      total = writer.getDirectContent().createTemplate(40, 14);
    }

    @Override
    public void onEndPage(PdfWriter writer, Document document) {
      PdfContentByte cb = writer.getDirectContent();
      float y = document.bottom() - 22;
      cb.saveState();
      cb.setColorStroke(LINE);
      cb.setLineWidth(0.6f);
      cb.moveTo(document.left(), y + 14);
      cb.lineTo(document.right(), y + 14);
      cb.stroke();
      cb.beginText();
      cb.setFontAndSize(f.reg(), 8);
      cb.setColorFill(MUTED);
      cb.setTextMatrix(document.left(), y);
      cb.showText("AzTrip vasitəsilə hazırlanıb · aztrip.online");
      cb.endText();
      String label = "Səhifə " + writer.getPageNumber() + " / ";
      float w = f.reg().getWidthPoint(label, 8);
      cb.beginText();
      cb.setFontAndSize(f.reg(), 8);
      cb.setColorFill(MUTED);
      cb.setTextMatrix(document.right() - w - 12, y);
      cb.showText(label);
      cb.endText();
      cb.addTemplate(total, document.right() - 12, y);
      cb.restoreState();
    }

    @Override
    public void onCloseDocument(PdfWriter writer, Document document) {
      total.beginText();
      total.setFontAndSize(f.reg(), 8);
      total.setColorFill(MUTED);
      total.setTextMatrix(0, 0);
      total.showText(String.valueOf(writer.getPageNumber() - 1));
      total.endText();
    }
  }
}
