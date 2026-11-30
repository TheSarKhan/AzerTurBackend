package online.aztrip.company;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;
import lombok.Getter;
import lombok.Setter;
import online.aztrip.common.BaseEntity;

@Getter
@Setter
@Entity
@Table(name = "companies")
public class Company extends BaseEntity {
  @Column(name = "legal_name") private String legalName;
  @Column(name = "brand_name") private String brandName;
  private String slug;
  private String voen;
  @Column(name = "activity_type") private String activityType;
  private String description;
  private String address;
  @Column(name = "city_id") private UUID cityId;
  private String email;
  private String phone;
  private String website;
  private String instagram;
  private String facebook;
  private String whatsapp;
  @Column(name = "representative_name") private String representativeName;
  @Column(name = "representative_phone") private String representativePhone;
  @Column(name = "representative_position") private String representativePosition;
  @Column(name = "logo_file_id") private UUID logoFileId;
  @Column(name = "cover_file_id") private UUID coverFileId;
  private String status;
  @Column(name = "status_reason") private String statusReason;
  @Column(name = "submitted_at") private Instant submittedAt;
  @Column(name = "reviewed_at") private Instant reviewedAt;
  @Column(name = "reviewed_by") private UUID reviewedBy;
  @Column(name = "approved_at") private Instant approvedAt;
  @Column(name = "hold_hours") private int holdHours;
  @Column(name = "created_by") private UUID createdBy;
  @Version private long version;
}
