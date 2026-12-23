package online.aztrip.seed;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import online.aztrip.booking.BookingDtos.*;
import online.aztrip.booking.BookingService;
import online.aztrip.catalog.TourProjection;
import online.aztrip.common.AppProperties;
import online.aztrip.common.Ids;
import online.aztrip.company.CompanyDtos.PartnerRegistrationRequest;
import online.aztrip.company.CompanyService;
import online.aztrip.crm.CrmDtos.LeadRequest;
import online.aztrip.crm.CustomerService;
import online.aztrip.crm.LeadService;
import online.aztrip.identity.UserType;
import online.aztrip.security.AuthPrincipal;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Fills an empty database with fictional companies, tours and a small CRM history so the apps have something to show
 * in development and staging. Off by default (SEED_SAMPLE_DATA=false) and a no-op once any company exists.
 */
@Slf4j
@Component
@Order(100)
@RequiredArgsConstructor
public class SampleDataSeeder implements ApplicationRunner {
  private final AppProperties props;
  private final JdbcClient jdbc;
  private final TransactionTemplate tx;
  private final CompanyService companies;
  private final CustomerService customers;
  private final LeadService leads;
  private final BookingService bookings;
  private final TourProjection projection;

  private record TourSpec(int company, String title, String category, String city, int days, int nights, String currency, int adult, int child, String hotel, Integer stars, String meal, int discount, int capacity, String summary) {}

  private static final List<String[]> COMPANIES = List.of(
      new String[] {"Qafqaz Tur", "TOUR_OPERATOR", "Qafqaz Tur Azərbaycanın dağ və təbiət istiqamətləri üzrə qrup və fərdi turlar təşkil edir."},
      new String[] {"Xəzər Səyahət", "TRAVEL_AGENCY", "Xəzər Səyahət xarici turlar, aviabilet və viza xidmətləri təklif edən turizm agentliyidir."},
      new String[] {"Şəki Yolları", "TOUR_OPERATOR", "Şəki Yolları Şimal-Qərb bölgəsi üzrə mədəni və ekskursiya turlarında ixtisaslaşıb."},
      new String[] {"Bosfor Tur", "TOUR_OPERATOR", "Bosfor Tur Türkiyə və Yaxın Şərq istiqamətlərində paket turlar təşkil edir."},
      new String[] {"Sahil Travel", "TRAVEL_AGENCY", "Sahil Travel dəniz tətilləri və şəhər turları üzrə agentlikdir."});

  private static final List<TourSpec> TOURS = List.of(
      new TourSpec(0, "Qəbələdə təbiət və dağ mənzərələri", "DOMESTIC_TOUR", "qebele", 2, 1, "AZN", 200, 120, "Qafqaz Riverside", 4, "BB", 10, 24, "Qəbələnin şəlalələri, teleferik və dağ yürüşü."),
      new TourSpec(0, "Quba, Qusar və Şahdağ turu", "DOMESTIC_TOUR", "quba", 3, 2, "AZN", 340, 200, "Şahdağ Hotel", 4, "HB", 0, 20, "Quba alma bağları, Qusar və Şahdağ kurortu."),
      new TourSpec(0, "Xınalıq dağ kəndi ekskursiyası", "DOMESTIC_TOUR", "xinaliq", 1, 0, "AZN", 90, 60, null, null, null, 0, 16, "Bir günlük Xınalıq ekskursiyası, yerli mətbəx daxil."),
      new TourSpec(2, "Şəki xan sarayı və ipək yolu", "DOMESTIC_TOUR", "seki", 2, 1, "AZN", 230, 140, "Karvansaray Hotel", 3, "BB", 0, 18, "Xan sarayı, karvansaray və Şəki halvası."),
      new TourSpec(2, "Lənkəran çay plantasiyaları və hamam turu", "DOMESTIC_TOUR", "lenkeran", 2, 1, "AZN", 210, 130, "Lənkəran Resort", 3, "BB", 5, 20, "Çay plantasiyaları, Hirkan meşəsi və dəniz sahili."),
      new TourSpec(2, "Naxçıvan: Duzdağ və Əshabi-Kəhf", "DOMESTIC_TOUR", "naxcivan", 4, 3, "AZN", 560, 350, "Duzdağ Otel", 4, "HB", 0, 12, "Duzdağ terapiya mərkəzi, Əshabi-Kəhf və Alınca qalası."),
      new TourSpec(3, "İstanbulda şəhər tətili", "INTERNATIONAL_TOUR", "istanbul", 5, 4, "USD", 540, 380, "Sultan Palace", 4, "BB", 8, 30, "Boğaz gəzintisi, Ayasofya və Böyük Bazar."),
      new TourSpec(3, "Antalya: hər şey daxil tətil", "INTERNATIONAL_TOUR", "antalya", 8, 7, "USD", 820, 600, "Lara Beach Resort", 5, "AI", 12, 40, "Sahil kurortu, aquapark və Köhnə Antalya."),
      new TourSpec(1, "Dubay: səhra safari və şəhər turu", "INTERNATIONAL_TOUR", "dubay", 6, 5, "USD", 1180, 850, "Marina Stay", 4, "BB", 0, 20, "Burj Xəlifə, səhra safari və Dubay Mall."),
      new TourSpec(1, "Tbilisi və Batumi həftəsonu", "INTERNATIONAL_TOUR", "tbilisi", 3, 2, "EUR", 250, 170, "Old Town Inn", 3, "BB", 0, 25, "Tbilisinin köhnə şəhəri, kükürd hamamları və Batumi."),
      new TourSpec(4, "Şarm əl-Şeyx: dəniz və dalğıc", "INTERNATIONAL_TOUR", "sarm-el-seyx", 8, 7, "USD", 910, 650, "Red Sea Palace", 5, "UAI", 10, 36, "Qırmızı dəniz, mərcan rifləri və Naama Bay."));

  @Override
  public void run(ApplicationArguments args) {
    if (!props.getDev().isSeedSampleData()) return;
    if (jdbc.sql("SELECT count(*) FROM companies").query(Long.class).single() > 0) return;
    String password = System.getenv().getOrDefault("SEED_PASSWORD", "Aztrip12345");
    List<UUID> companyIds = new ArrayList<>();
    List<UUID> owners = new ArrayList<>();
    for (int i = 0; i < COMPANIES.size(); i++) {
      String[] c = COMPANIES.get(i);
      String email = "owner" + (i + 1) + "@aztrip.example";
      var reg = tx.execute(s -> companies.register(new PartnerRegistrationRequest(email, password, "Rəhbər " + c[0], "05012345" + (60 + owners.size()), c[0] + " MMC", c[0], String.format("%010d", 1_100_000_000L + owners.size()), c[1], List.of()), null));
      UUID companyId = reg.me().company().id();
      jdbc.sql("UPDATE users SET email_verified_at = now() WHERE lower(email) = :e").param("e", email).update();
      jdbc.sql("UPDATE companies SET status = 'APPROVED', approved_at = now(), description = :d, address = 'Bakı şəhəri', phone = :p, email = :e WHERE id = :c").param("d", c[2]).param("p", "+99412" + (3000000 + i)).param("e", "info" + (i + 1) + "@aztrip.example").param("c", companyId).update();
      jdbc.sql("INSERT INTO company_status_history (id, company_id, from_status, to_status) VALUES (:id, :c, 'DRAFT', 'APPROVED')").param("id", Ids.next()).param("c", companyId).update();
      jdbc.sql("INSERT INTO company_service_categories (company_id, category_id) SELECT :c, id FROM service_categories WHERE active ON CONFLICT DO NOTHING").param("c", companyId).update();
      companyIds.add(companyId);
      owners.add(reg.me().user().id());
    }
    List<UUID> tourIds = new ArrayList<>();
    for (TourSpec t : TOURS) tourIds.add(insertTour(companyIds.get(t.company()), owners.get(t.company()), t));
    log.info("Sample data: {} companies, {} tours (owner logins owner1..owner{}@aztrip.example)", companyIds.size(), tourIds.size(), companyIds.size());
    try {
      seedCrm(companyIds.get(0), owners.get(0), tourIds);
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  private UUID insertTour(UUID companyId, UUID ownerUser, TourSpec t) {
    UUID id = Ids.next();
    UUID category = jdbc.sql("SELECT id FROM service_categories WHERE code = :c").param("c", t.category()).query(UUID.class).single();
    var city = jdbc.sql("SELECT id, country_id FROM cities WHERE slug = :s").param("s", t.city()).query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).single();
    String slug = online.aztrip.common.Text.slugify(t.title());
    tx.executeWithoutResult(s -> {
      jdbc.sql(
              """
              INSERT INTO tours (id, company_id, category_id, title, slug, summary, description, country_id, city_id, duration_days, duration_nights, currency, price_mode, discount_percent, hotel_name, hotel_stars, meal_plan,
                transfer_included, payment_terms, cancellation_terms, status, published_at, created_by)
              VALUES (:id, :c, :cat, :t, :slug, :sum, :desc, :co, :ci, :d, :n, :cur, 'PER_PERSON', :disc, :h, :st, :m, true, 'Ödəniş birbaşa şirkətə edilir, bank köçürməsi və ya nağd.', 'Yola düşməyə 7 gün qalana qədər ləğv pulsuzdur, sonrakı ləğvlər şirkətin qaydalarına uyğundur.', 'PUBLISHED', now(), :u)
              """)
          .param("id", id).param("c", companyId).param("cat", category).param("t", t.title()).param("slug", slug).param("sum", t.summary()).param("desc", t.summary() + " Proqram, nəqliyyat və yerləşmə şirkət tərəfindən təşkil olunur. Dəqiq vaxtlar rezervasiyadan sonra təsdiqlənir.")
          .param("co", city[1]).param("ci", city[0]).param("d", t.days()).param("n", t.nights()).param("cur", t.currency()).param("disc", t.discount()).param("h", t.hotel()).param("st", t.stars()).param("m", t.meal()).param("u", ownerUser).update();
      for (int d = 1; d <= t.days(); d++)
        jdbc.sql("INSERT INTO itinerary_days (id, tour_id, day_number, title, description) VALUES (:id, :t, :n, :ti, :de)").param("id", Ids.next()).param("t", id).param("n", d)
            .param("ti", d == 1 ? "Gəliş və yerləşmə" : d == t.days() ? "Qayıdış" : "Gün " + d + " proqramı").param("de", "Gün üzrə proqram rezervasiya zamanı dəqiqləşdirilir.").update();
      int p = 0;
      for (String inc : List.of("Nəqliyyat", t.hotel() == null ? "Bələdçi xidməti" : "Otel yerləşməsi", "Bələdçi"))
        jdbc.sql("INSERT INTO tour_inclusions (id, tour_id, kind, text, position) VALUES (:id, :t, 'INCLUDED', :x, :p)").param("id", Ids.next()).param("t", id).param("x", inc).param("p", p++).update();
      jdbc.sql("INSERT INTO tour_inclusions (id, tour_id, kind, text, position) VALUES (:id, :t, 'EXCLUDED', 'Şəxsi xərclər', 0)").param("id", Ids.next()).param("t", id).update();
      for (int offset : new int[] {14, 28, 45, 70}) {
        UUID dep = Ids.next();
        LocalDate date = LocalDate.now().plusDays(offset);
        jdbc.sql("INSERT INTO tour_departures (id, tour_id, departure_date, return_date, capacity) VALUES (:id, :t, :d, :r, :c)").param("id", dep).param("t", id).param("d", date).param("r", date.plusDays(Math.max(t.days() - 1, 0))).param("c", t.capacity()).update();
        for (Object[] row : new Object[][] {{"ADULT", t.adult()}, {"CHILD", t.child()}, {"INFANT", 0}})
          jdbc.sql("INSERT INTO departure_prices (id, departure_id, passenger_type, amount) VALUES (:id, :d, :t, :a)").param("id", Ids.next()).param("d", dep).param("t", row[0]).param("a", BigDecimal.valueOf((int) row[1])).update();
      }
      projection.refresh(id);
      projection.refreshSearchText(id);
    });
    return id;
  }

  private void seedCrm(UUID companyId, UUID ownerUser, List<UUID> tourIds) {
    UUID memberId = jdbc.sql("SELECT id FROM company_members WHERE company_id = :c AND user_id = :u").param("c", companyId).param("u", ownerUser).query(UUID.class).single();
    SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(new AuthPrincipal(ownerUser, UserType.BUSINESS, companyId, memberId, Ids.next(), "APPROVED"), null, List.of()));
    String[][] people = {{"Aysel Quliyeva", "0502001001"}, {"Elnur Hüseynov", "0552002002"}, {"Nigar Əliyeva", "0702003003"}, {"Kamran Məmmədov", "0512004004"}, {"Səbinə Rzayeva", "0772005005"}, {"Tural Abdullayev", "0502006006"}};
    String[] statuses = {"NEW", "CONTACTED", "REQUIREMENTS_DEFINED", "OFFER_SENT", "NEGOTIATION", "NEW", "CONTACTED", "OFFER_SENT"};
    String[] sources = {"INSTAGRAM", "WHATSAPP", "PHONE", "OFFICE", "WHATSAPP", "INSTAGRAM", "PHONE", "OFFICE"};
    for (int i = 0; i < statuses.length; i++) {
      String[] p = people[i % people.length];
      var lead = leads.create(companyId, new LeadRequest("Tur sorğusu: " + p[0], p[0], p[1], null, null, sources[i], null, "İstiqamət və tarix barədə məlumat istəyir", i % 2 == 0 ? "Qəbələ" : "İstanbul", 2 + i % 3, LocalDate.now().plusDays(20 + i * 3), BigDecimal.valueOf(300 + i * 120), i % 2 == 0 ? "AZN" : "USD", null, java.time.Instant.now().plusSeconds(3600L * (i - 2))));
      if (!statuses[i].equals("NEW")) leads.move(companyId, lead.card().id(), new online.aztrip.crm.CrmDtos.MoveRequest(statuses[i], null, null, null, null));
    }
    List<String> codes = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      UUID tourId = tourIds.get(i);
      UUID dep = jdbc.sql("SELECT id FROM tour_departures WHERE tour_id = :t ORDER BY departure_date LIMIT 1").param("t", tourId).query(UUID.class).single();
      String[] p = people[i];
      var c = bookings.createPublic(new CreateBookingRequest(tourId, dep, null, 2, i, 0, null, new Contact(p[0], p[1], "musteri" + i + "@example.com"), null, "Mərkəzə yaxın yerləşmə", true, null, null), null, null);
      codes.add(c.code());
    }
    for (int i = 0; i < codes.size(); i++) {
      UUID id = jdbc.sql("SELECT id FROM bookings WHERE code = :c").param("c", codes.get(i)).query(UUID.class).single();
      if (i == 0) bookings.act(companyId, id, "CONFIRM", null);
      if (i == 1) {
        bookings.act(companyId, id, "CONFIRM", null);
        BigDecimal total = jdbc.sql("SELECT total FROM bookings WHERE id = :i").param("i", id).query(BigDecimal.class).single();
        bookings.recordPayment(companyId, id, new PaymentRequest(total.divide(BigDecimal.valueOf(2), 2, java.math.RoundingMode.HALF_UP), "CASH", null, "kassa", null));
      }
    }
    bookings.createManual(companyId, new ManualBookingRequest("PHONE", null, new Contact("Fidan Orucova", "0502007007", null), tourIds.get(1), jdbc.sql("SELECT id FROM tour_departures WHERE tour_id = :t ORDER BY departure_date OFFSET 1 LIMIT 1").param("t", tourIds.get(1)).query(UUID.class).single(),
        null, 2, 0, 0, null, null, null, null, null, null, null, "CONFIRMED", null, "Telefonla sifariş", null, null, null, null), null);
  }
}
