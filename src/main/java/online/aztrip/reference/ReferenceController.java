package online.aztrip.reference;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.common.ApiException;
import online.aztrip.common.Ids;
import online.aztrip.common.Text;
import online.aztrip.security.CurrentUser;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

/** Reference data used by every client: categories, geography, currencies, languages. */
public class ReferenceController {
  private ReferenceController() {}

  public record CategoryView(UUID id, String code, String slug, String nameAz, String nameEn, String nameRu, String mode, boolean active) {}
  public record CountryView(UUID id, String code, String slug, String nameAz, String nameEn, String nameRu, boolean active) {}
  public record CityView(UUID id, UUID countryId, String slug, String nameAz, String nameEn, String nameRu, BigDecimal latitude, BigDecimal longitude, boolean popular, boolean active) {}
  public record CurrencyView(String code, String name, String symbol, BigDecimal rateToAzn, boolean active) {}
  public record LanguageView(String code, String name, boolean active, boolean isDefault) {}

  public record CityRequest(@NotNull UUID countryId, @NotBlank @Size(max = 100) String nameAz, @NotBlank @Size(max = 100) String nameEn, @NotBlank @Size(max = 100) String nameRu,
      BigDecimal latitude, BigDecimal longitude, boolean popular, boolean active) {}
  public record CountryRequest(@NotBlank @Size(min = 2, max = 2) String code, @NotBlank @Size(max = 100) String nameAz, @NotBlank @Size(max = 100) String nameEn, @NotBlank @Size(max = 100) String nameRu, boolean active) {}
  public record CategoryUpdate(@NotBlank @Size(max = 100) String nameAz, @NotBlank @Size(max = 100) String nameEn, @NotBlank @Size(max = 100) String nameRu, boolean active) {}
  public record RateRequest(@NotNull @DecimalMin("0.000001") BigDecimal rateToAzn, boolean active) {}
  public record LanguageRequest(boolean active, boolean isDefault) {}
  public record ConfigRequest(@NotBlank @Size(max = 500) String value) {}
  public record ConfigView(String key, String value, String description) {}

  @RestController
  @RequestMapping("/api/v1/public/reference")
  @RequiredArgsConstructor
  public static class Public {
    private final JdbcClient jdbc;

    private <T> ResponseEntity<T> cached(T body) {
      return ResponseEntity.ok().cacheControl(CacheControl.maxAge(java.time.Duration.ofMinutes(5)).cachePublic()).body(body);
    }

    @GetMapping("/categories")
    public ResponseEntity<List<CategoryView>> categories() {
      return cached(jdbc.sql("SELECT * FROM service_categories WHERE active ORDER BY sort_order").query((rs, n) -> new CategoryView(rs.getObject("id", UUID.class), rs.getString("code"),
          rs.getString("slug"), rs.getString("name_az"), rs.getString("name_en"), rs.getString("name_ru"), rs.getString("mode"), rs.getBoolean("active"))).list());
    }

    @GetMapping("/countries")
    public ResponseEntity<List<CountryView>> countries() {
      return cached(jdbc.sql("SELECT * FROM countries WHERE active ORDER BY sort_order, name_az").query((rs, n) -> new CountryView(rs.getObject("id", UUID.class), rs.getString("code"),
          rs.getString("slug"), rs.getString("name_az"), rs.getString("name_en"), rs.getString("name_ru"), rs.getBoolean("active"))).list());
    }

    @GetMapping("/cities")
    public ResponseEntity<List<CityView>> cities(@RequestParam(required = false) UUID countryId, @RequestParam(required = false) Boolean popular) {
      return cached(jdbc.sql("SELECT * FROM cities WHERE active AND (CAST(:country AS uuid) IS NULL OR country_id = CAST(:country AS uuid)) AND (CAST(:popular AS boolean) IS NULL OR popular = CAST(:popular AS boolean)) ORDER BY sort_order, name_az")
          .param("country", countryId).param("popular", popular)
          .query((rs, n) -> new CityView(rs.getObject("id", UUID.class), rs.getObject("country_id", UUID.class), rs.getString("slug"), rs.getString("name_az"), rs.getString("name_en"),
              rs.getString("name_ru"), rs.getBigDecimal("latitude"), rs.getBigDecimal("longitude"), rs.getBoolean("popular"), rs.getBoolean("active"))).list());
    }

    @GetMapping("/currencies")
    public ResponseEntity<List<CurrencyView>> currencies() {
      return cached(jdbc.sql("SELECT * FROM currencies WHERE active ORDER BY code").query((rs, n) -> new CurrencyView(rs.getString("code"), rs.getString("name"), rs.getString("symbol"),
          rs.getBigDecimal("rate_to_azn"), rs.getBoolean("active"))).list());
    }

    @GetMapping("/languages")
    public ResponseEntity<List<LanguageView>> languages() {
      return cached(jdbc.sql("SELECT * FROM languages WHERE active ORDER BY is_default DESC, code").query((rs, n) -> new LanguageView(rs.getString("code"), rs.getString("name"), rs.getBoolean("active"), rs.getBoolean("is_default"))).list());
    }
  }

  @RestController
  @RequestMapping("/api/v1/admin/reference")
  @RequiredArgsConstructor
  public static class Admin {
    private final JdbcClient jdbc;
    private final AuditService audit;

    @GetMapping("/config")
    @PreAuthorize("hasAuthority('platform.config.manage')")
    public List<ConfigView> config() {
      return jdbc.sql("SELECT key, value, description FROM system_config ORDER BY key").query((rs, n) -> new ConfigView(rs.getString(1), rs.getString(2), rs.getString(3))).list();
    }

    @GetMapping("/categories")
    @PreAuthorize("hasAuthority('platform.config.manage')")
    public List<CategoryView> allCategories() {
      return jdbc.sql("SELECT * FROM service_categories ORDER BY sort_order").query((rs, n) -> new CategoryView(rs.getObject("id", UUID.class), rs.getString("code"),
          rs.getString("slug"), rs.getString("name_az"), rs.getString("name_en"), rs.getString("name_ru"), rs.getString("mode"), rs.getBoolean("active"))).list();
    }

    @GetMapping("/countries")
    @PreAuthorize("hasAuthority('platform.config.manage')")
    public List<CountryView> allCountries() {
      return jdbc.sql("SELECT * FROM countries ORDER BY sort_order, name_az").query((rs, n) -> new CountryView(rs.getObject("id", UUID.class), rs.getString("code"),
          rs.getString("slug"), rs.getString("name_az"), rs.getString("name_en"), rs.getString("name_ru"), rs.getBoolean("active"))).list();
    }

    @GetMapping("/cities")
    @PreAuthorize("hasAuthority('platform.config.manage')")
    public List<CityView> allCities() {
      return jdbc.sql("SELECT * FROM cities ORDER BY name_az").query((rs, n) -> new CityView(rs.getObject("id", UUID.class), rs.getObject("country_id", UUID.class), rs.getString("slug"), rs.getString("name_az"),
          rs.getString("name_en"), rs.getString("name_ru"), rs.getBigDecimal("latitude"), rs.getBigDecimal("longitude"), rs.getBoolean("popular"), rs.getBoolean("active"))).list();
    }

    @GetMapping("/currencies")
    @PreAuthorize("hasAuthority('platform.config.manage')")
    public List<CurrencyView> allCurrencies() {
      return jdbc.sql("SELECT * FROM currencies ORDER BY code").query((rs, n) -> new CurrencyView(rs.getString("code"), rs.getString("name"), rs.getString("symbol"),
          rs.getBigDecimal("rate_to_azn"), rs.getBoolean("active"))).list();
    }

    @GetMapping("/languages")
    @PreAuthorize("hasAuthority('platform.config.manage')")
    public List<LanguageView> allLanguages() {
      return jdbc.sql("SELECT * FROM languages ORDER BY is_default DESC, code").query((rs, n) -> new LanguageView(rs.getString("code"), rs.getString("name"), rs.getBoolean("active"), rs.getBoolean("is_default"))).list();
    }

    @PutMapping("/languages/{code}")
    @PreAuthorize("hasAuthority('platform.config.manage')")
    @Transactional
    public LanguageView setLanguage(@PathVariable String code, @RequestBody LanguageRequest r) {
      if (r.isDefault() && !r.active()) throw ApiException.invalid("active", "DEFAULT_LANGUAGE_INACTIVE", "Əsas dil deaktiv edilə bilməz");
      Boolean wasDefault = jdbc.sql("SELECT is_default FROM languages WHERE code = :c").param("c", code).query(Boolean.class).optional()
          .orElseThrow(() -> ApiException.notFound("LANGUAGE_NOT_FOUND", "Dil tapılmadı"));
      if (wasDefault && !r.isDefault()) throw ApiException.invalid("isDefault", "DEFAULT_REQUIRED", "Əsas dili dəyişmək üçün başqa dili əsas edin");
      if (r.isDefault()) jdbc.sql("UPDATE languages SET is_default = false WHERE is_default AND code <> :c").param("c", code).update();
      jdbc.sql("UPDATE languages SET active = :a, is_default = :d WHERE code = :c").param("a", r.active()).param("d", r.isDefault()).param("c", code).update();
      audit.log("language.updated", "LANGUAGE", code, null, r.active() + "/" + r.isDefault());
      return allLanguages().stream().filter(l -> l.code().equals(code)).findFirst().orElseThrow();
    }

    @PutMapping("/config/{key}")
    @PreAuthorize("hasAuthority('platform.config.manage')")
    @Transactional
    public ConfigView setConfig(@PathVariable String key, @Valid @RequestBody ConfigRequest r) {
      int n = jdbc.sql("UPDATE system_config SET value = :v, updated_by = :u, updated_at = now() WHERE key = :k").param("v", r.value()).param("u", CurrentUser.userId()).param("k", key).update();
      if (n == 0) throw ApiException.notFound("CONFIG_NOT_FOUND", "Parametr tapılmadı");
      audit.log("config.updated", "CONFIG", key, null, r.value());
      return config().stream().filter(c -> c.key().equals(key)).findFirst().orElseThrow();
    }

    @PutMapping("/currencies/{code}")
    @PreAuthorize("hasAuthority('platform.config.manage')")
    @Transactional
    public CurrencyView rate(@PathVariable String code, @Valid @RequestBody RateRequest r) {
      if ("AZN".equals(code) && r.rateToAzn().compareTo(BigDecimal.ONE) != 0) throw ApiException.invalid("rateToAzn", "INVALID_RATE", "AZN məzənnəsi 1 olmalıdır");
      int n = jdbc.sql("UPDATE currencies SET rate_to_azn = :r, active = :a, updated_at = now() WHERE code = :c").param("r", r.rateToAzn()).param("a", r.active()).param("c", code).update();
      if (n == 0) throw ApiException.notFound("CURRENCY_NOT_FOUND", "Valyuta tapılmadı");
      jdbc.sql("UPDATE tours SET min_price_azn = ROUND(min_price * :r, 2) WHERE currency = :c AND min_price IS NOT NULL").param("r", r.rateToAzn()).param("c", code).update();
      audit.log("currency.updated", "CURRENCY", code, null, r.rateToAzn().toPlainString());
      return jdbc.sql("SELECT * FROM currencies WHERE code = :c").param("c", code).query((rs, i) -> new CurrencyView(rs.getString("code"), rs.getString("name"), rs.getString("symbol"), rs.getBigDecimal("rate_to_azn"), rs.getBoolean("active"))).single();
    }

    @PutMapping("/categories/{id}")
    @PreAuthorize("hasAuthority('platform.config.manage')")
    @Transactional
    public Map<String, String> category(@PathVariable UUID id, @Valid @RequestBody CategoryUpdate r) {
      int n = jdbc.sql("UPDATE service_categories SET name_az = :a, name_en = :e, name_ru = :r, active = :act WHERE id = :id").param("a", r.nameAz()).param("e", r.nameEn()).param("r", r.nameRu()).param("act", r.active()).param("id", id).update();
      if (n == 0) throw ApiException.notFound("CATEGORY_NOT_FOUND", "Kateqoriya tapılmadı");
      audit.log("category.updated", "CATEGORY", id, null, null);
      return Map.of("status", "ok");
    }

    @PostMapping("/countries")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('platform.config.manage')")
    @Transactional
    public CountryView addCountry(@Valid @RequestBody CountryRequest r) {
      UUID id = Ids.next();
      jdbc.sql("INSERT INTO countries (id, code, slug, name_az, name_en, name_ru, active) VALUES (:id, :c, :s, :a, :e, :r, :act)").param("id", id).param("c", r.code().toUpperCase())
          .param("s", Text.slugify(r.nameAz())).param("a", r.nameAz()).param("e", r.nameEn()).param("r", r.nameRu()).param("act", r.active()).update();
      audit.log("country.created", "COUNTRY", id, null, r.code());
      return jdbc.sql("SELECT * FROM countries WHERE id = :id").param("id", id).query((rs, n) -> new CountryView(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("slug"),
          rs.getString("name_az"), rs.getString("name_en"), rs.getString("name_ru"), rs.getBoolean("active"))).single();
    }

    @PutMapping("/countries/{id}")
    @PreAuthorize("hasAuthority('platform.config.manage')")
    @Transactional
    public Map<String, String> updateCountry(@PathVariable UUID id, @Valid @RequestBody CountryRequest r) {
      int n = jdbc.sql("UPDATE countries SET name_az = :a, name_en = :e, name_ru = :r, active = :act WHERE id = :id").param("a", r.nameAz()).param("e", r.nameEn()).param("r", r.nameRu()).param("act", r.active()).param("id", id).update();
      if (n == 0) throw ApiException.notFound("COUNTRY_NOT_FOUND", "Ölkə tapılmadı");
      return Map.of("status", "ok");
    }

    @PostMapping("/cities")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('platform.config.manage')")
    @Transactional
    public CityView addCity(@Valid @RequestBody CityRequest r) {
      UUID id = Ids.next();
      String base = Text.slugify(r.nameAz());
      String slug = base;
      int i = 2;
      while (jdbc.sql("SELECT 1 FROM cities WHERE slug = :s").param("s", slug).query(Integer.class).optional().isPresent()) slug = base + "-" + i++;
      jdbc.sql("INSERT INTO cities (id, country_id, slug, name_az, name_en, name_ru, latitude, longitude, popular, active) VALUES (:id, :c, :s, :a, :e, :r, :lat, :lng, :p, :act)")
          .param("id", id).param("c", r.countryId()).param("s", slug).param("a", r.nameAz()).param("e", r.nameEn()).param("r", r.nameRu()).param("lat", r.latitude()).param("lng", r.longitude())
          .param("p", r.popular()).param("act", r.active()).update();
      audit.log("city.created", "CITY", id, null, r.nameAz());
      return jdbc.sql("SELECT * FROM cities WHERE id = :id").param("id", id).query((rs, n) -> new CityView(rs.getObject("id", UUID.class), rs.getObject("country_id", UUID.class), rs.getString("slug"),
          rs.getString("name_az"), rs.getString("name_en"), rs.getString("name_ru"), rs.getBigDecimal("latitude"), rs.getBigDecimal("longitude"), rs.getBoolean("popular"), rs.getBoolean("active"))).single();
    }

    @PutMapping("/cities/{id}")
    @PreAuthorize("hasAuthority('platform.config.manage')")
    @Transactional
    public Map<String, String> updateCity(@PathVariable UUID id, @Valid @RequestBody CityRequest r) {
      int n = jdbc.sql("UPDATE cities SET country_id = :c, name_az = :a, name_en = :e, name_ru = :r, latitude = :lat, longitude = :lng, popular = :p, active = :act WHERE id = :id")
          .param("c", r.countryId()).param("a", r.nameAz()).param("e", r.nameEn()).param("r", r.nameRu()).param("lat", r.latitude()).param("lng", r.longitude()).param("p", r.popular()).param("act", r.active()).param("id", id).update();
      if (n == 0) throw ApiException.notFound("CITY_NOT_FOUND", "Şəhər tapılmadı");
      return Map.of("status", "ok");
    }
  }
}
