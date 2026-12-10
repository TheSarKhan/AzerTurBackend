package online.aztrip.catalog;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;
import online.aztrip.common.BaseEntity;

@Getter
@Setter
@Entity
@Table(name = "tours")
public class Tour extends BaseEntity {
  @Column(name = "company_id") private UUID companyId;
  @Column(name = "category_id") private UUID categoryId;
  private String title;
  private String slug;
  private String summary;
  private String description;
  @Column(name = "country_id") private UUID countryId;
  @Column(name = "city_id") private UUID cityId;
  @Column(name = "origin_city_id") private UUID originCityId;
  @Column(name = "departure_point") private String departurePoint;
  @Column(name = "duration_days") private Integer durationDays;
  @Column(name = "duration_nights") private Integer durationNights;
  private String currency;
  @Column(name = "price_mode") private String priceMode;
  @Column(name = "discount_percent") private BigDecimal discountPercent;
  @Column(name = "child_percent") private Integer childPercent;
  @Column(name = "infant_percent") private Integer infantPercent;
  @Column(name = "hotel_name") private String hotelName;
  @Column(name = "hotel_stars") private Integer hotelStars;
  @Column(name = "hotel_id") private UUID hotelId;
  @Column(name = "meal_plan") private String mealPlan;
  @Column(name = "flight_info") private String flightInfo;
  @Column(name = "baggage_info") private String baggageInfo;
  @Column(name = "transfer_included") private boolean transferIncluded;
  @Column(name = "transfer_info") private String transferInfo;
  @Column(name = "payment_terms") private String paymentTerms;
  @Column(name = "cancellation_terms") private String cancellationTerms;
  private String status;
  @Column(name = "status_reason") private String statusReason;
  @Column(name = "previous_status") private String previousStatus;
  @Column(name = "unreviewed_changes") private boolean unreviewedChanges;
  @Column(name = "cover_file_id") private UUID coverFileId;
  @Column(name = "published_at") private Instant publishedAt;
  @Column(name = "submitted_at") private Instant submittedAt;
  @Column(name = "created_by") private UUID createdBy;
  @Version private long version;
}
