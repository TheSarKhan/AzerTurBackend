package online.aztrip.company;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.common.*;
import online.aztrip.company.CompanyDtos.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read side for company listings (public marketplace and admin). */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CompanyQueryService {
  private final JdbcClient jdbc;

  public record AdminCompanyRow(UUID id, String brandName, String legalName, String voen, String status, Instant submittedAt, Instant createdAt, String ownerEmail, long tours) {}

  public PageResponse<CompanyCard> publicList(String q, UUID categoryId, UUID cityId, Paging paging, String sort) {
    SqlQuery query = new SqlQuery(
        """
        c.id, c.brand_name, c.slug, c.description, c.logo_file_id, c.cover_file_id, ci.name_az AS city,
        (SELECT count(*) FROM tours t WHERE t.company_id = c.id AND t.status = 'PUBLISHED') AS tours
        """,
        "companies c LEFT JOIN cities ci ON ci.id = c.city_id")
        .where("c.status = 'APPROVED'");
    if (q != null && !q.isBlank()) query.where("lower(c.brand_name) LIKE :q", "q", "%" + q.trim().toLowerCase() + "%");
    query.whereIf(cityId, "c.city_id = :city", "city");
    if (categoryId != null) query.where("EXISTS (SELECT 1 FROM company_service_categories x WHERE x.company_id = c.id AND x.category_id = :cat)", "cat", categoryId);
    String order = Sorts.order(sort, Map.of("name", "c.brand_name", "newest", "c.approved_at", "tours", "tours"), "c.brand_name ASC", "c.id");
    return query.page(jdbc, paging, order, (rs, n) -> new CompanyCard(rs.getObject("id", UUID.class), rs.getString("brand_name"), rs.getString("slug"),
        shorten(rs.getString("description")), rs.getObject("logo_file_id", UUID.class), rs.getObject("cover_file_id", UUID.class), rs.getString("city"), rs.getLong("tours")));
  }

  private static String shorten(String s) {
    if (s == null) return null;
    return s.length() <= 200 ? s : s.substring(0, 197) + "...";
  }

  public PublicCompany publicDetail(String slug) {
    PublicCompany c = jdbc.sql(
            """
            SELECT c.*, ci.name_az AS city,
              (SELECT count(*) FROM tours t WHERE t.company_id = c.id AND t.status = 'PUBLISHED') AS tours
            FROM companies c LEFT JOIN cities ci ON ci.id = c.city_id
            WHERE c.slug = :s AND c.status = 'APPROVED'
            """)
        .param("s", slug)
        .query((rs, n) -> new PublicCompany(rs.getObject("id", UUID.class), rs.getString("brand_name"), rs.getString("slug"), rs.getString("description"),
            rs.getString("activity_type"), rs.getString("address"), rs.getString("city"), rs.getString("phone"), rs.getString("email"), rs.getString("website"),
            rs.getString("instagram"), rs.getString("facebook"), rs.getString("whatsapp"), rs.getObject("logo_file_id", UUID.class), rs.getObject("cover_file_id", UUID.class),
            rs.getLong("tours"), rs.getTimestamp("approved_at") == null ? null : rs.getTimestamp("approved_at").toInstant(), List.of()))
        .optional().orElseThrow(() -> ApiException.notFound("COMPANY_NOT_FOUND", "Şirkət tapılmadı"));
    List<String> categories = jdbc.sql("SELECT sc.name_az FROM company_service_categories x JOIN service_categories sc ON sc.id = x.category_id WHERE x.company_id = :c ORDER BY sc.sort_order")
        .param("c", c.id()).query(String.class).list();
    return new PublicCompany(c.id(), c.brandName(), c.slug(), c.description(), c.activityType(), c.address(), c.city(), c.phone(), c.email(), c.website(),
        c.instagram(), c.facebook(), c.whatsapp(), c.logoFileId(), c.coverFileId(), c.activeTours(), c.verifiedSince(), categories);
  }

  public PageResponse<AdminCompanyRow> adminList(String status, String q, Paging paging, String sort) {
    SqlQuery query = new SqlQuery(
        """
        c.id, c.brand_name, c.legal_name, c.voen, c.status, c.submitted_at, c.created_at, u.email AS owner_email,
        (SELECT count(*) FROM tours t WHERE t.company_id = c.id) AS tours
        """,
        "companies c LEFT JOIN users u ON u.id = c.created_by");
    query.whereIf(status, "c.status = :status", "status");
    if (q != null && !q.isBlank())
      query.where("(lower(c.brand_name) LIKE :q OR lower(c.legal_name) LIKE :q OR c.voen LIKE :q OR lower(u.email) LIKE :q)", "q", "%" + q.trim().toLowerCase() + "%");
    String order = Sorts.order(sort, Map.of("name", "c.brand_name", "submittedAt", "c.submitted_at", "createdAt", "c.created_at", "status", "c.status"), "c.created_at DESC", "c.id");
    return query.page(jdbc, paging, order, (rs, n) -> new AdminCompanyRow(rs.getObject("id", UUID.class), rs.getString("brand_name"), rs.getString("legal_name"),
        rs.getString("voen"), rs.getString("status"), rs.getTimestamp("submitted_at") == null ? null : rs.getTimestamp("submitted_at").toInstant(),
        rs.getTimestamp("created_at").toInstant(), rs.getString("owner_email"), rs.getLong("tours")));
  }
}
