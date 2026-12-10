package online.aztrip.file;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.common.ApiException;
import online.aztrip.common.Ids;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

@Service
@RequiredArgsConstructor
public class FileService {
  public record FileView(UUID id, String name, String contentType, long size, String visibility, String purpose) {}

  public record Stored(UUID id, UUID ownerCompanyId, String visibility, String name, String contentType, long size, String sha256, String key) {}

  private static final Set<String> PURPOSES = Set.of("LOGO", "COVER", "DOCUMENT", "TOUR_MEDIA", "BANNER", "AVATAR", "OTHER");
  private static final Set<String> IMAGE_PURPOSES = Set.of("LOGO", "COVER", "TOUR_MEDIA", "BANNER", "AVATAR");

  private final StorageService storage;
  private final JdbcClient jdbc;
  private final AuditService audit;

  private static String sniff(byte[] h) {
    if (h.length >= 3 && (h[0] & 0xFF) == 0xFF && (h[1] & 0xFF) == 0xD8 && (h[2] & 0xFF) == 0xFF) return "image/jpeg";
    if (h.length >= 8 && (h[0] & 0xFF) == 0x89 && h[1] == 'P' && h[2] == 'N' && h[3] == 'G') return "image/png";
    if (h.length >= 12 && h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F' && h[8] == 'W' && h[9] == 'E' && h[10] == 'B' && h[11] == 'P') return "image/webp";
    if (h.length >= 5 && h[0] == '%' && h[1] == 'P' && h[2] == 'D' && h[3] == 'F') return "application/pdf";
    return null;
  }

  @Transactional
  public FileView upload(MultipartFile file, String purpose, UUID companyId, UUID uploader) {
    if (file == null || file.isEmpty()) throw ApiException.invalid("file", "FILE_REQUIRED", "Fayl seçilməyib");
    try {
      return save(file.getBytes(), file.getOriginalFilename(), purpose, companyId, uploader);
    } catch (IOException e) {
      throw new IllegalStateException("Upload failed", e);
    }
  }

  /** The same checks as an upload, for content the server obtained itself. */
  @Transactional
  public FileView save(byte[] data, String originalName, String purpose, UUID companyId, UUID uploader) {
    if (!PURPOSES.contains(purpose)) throw ApiException.invalid("purpose", "INVALID_PURPOSE", "Fayl təyinatı yanlışdır");
    try {
      String type = sniff(data);
      boolean imageOnly = IMAGE_PURPOSES.contains(purpose);
      if (type == null || (imageOnly && type.equals("application/pdf")))
        throw ApiException.invalid("file", "UNSUPPORTED_FILE", imageOnly ? "Yalnız JPG, PNG və WebP şəkilləri qəbul olunur" : "Yalnız PDF, JPG, PNG və WebP qəbul olunur");
      if (imageOnly && data.length > 10 * 1024 * 1024) throw ApiException.invalid("file", "FILE_TOO_LARGE", "Şəkil 10 MB-dan böyük ola bilməz");
      String ext = switch (type) { case "image/jpeg" -> "jpg"; case "image/png" -> "png"; case "image/webp" -> "webp"; default -> "pdf"; };
      boolean isPublic = imageOnly;
      UUID id = Ids.next();
      LocalDate d = LocalDate.now();
      String key = (isPublic ? "public/" : "private/") + d.getYear() + "/" + String.format("%02d", d.getMonthValue()) + "/" + id + "." + ext;
      String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
      storage.put(key, new ByteArrayInputStream(data));
      String name = originalName == null ? "file." + ext : originalName.replaceAll("[\\\\/]", "_");
      if (name.length() > 255) name = name.substring(name.length() - 255);
      jdbc.sql(
              """
              INSERT INTO file_assets (id, owner_company_id, uploader_user_id, purpose, visibility, storage_key, original_name, content_type, size_bytes, sha256)
              VALUES (:id, :c, :u, :p, :v, :k, :n, :t, :s, :h)
              """)
          .param("id", id).param("c", companyId).param("u", uploader).param("p", purpose).param("v", isPublic ? "PUBLIC" : "PRIVATE")
          .param("k", key).param("n", name).param("t", type).param("s", (long) data.length).param("h", sha).update();
      return new FileView(id, name, type, data.length, isPublic ? "PUBLIC" : "PRIVATE", purpose);
    } catch (IOException | java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException("Upload failed", e);
    }
  }

  public Stored find(UUID id) {
    return jdbc.sql("SELECT * FROM file_assets WHERE id = :id AND deleted_at IS NULL").param("id", id)
        .query((rs, n) -> new Stored(rs.getObject("id", UUID.class), rs.getObject("owner_company_id", UUID.class), rs.getString("visibility"),
            rs.getString("original_name"), rs.getString("content_type"), rs.getLong("size_bytes"), rs.getString("sha256"), rs.getString("storage_key")))
        .optional().orElseThrow(() -> ApiException.notFound("FILE_NOT_FOUND", "Fayl tapılmadı"));
  }

  public InputStream open(Stored f) {
    try {
      return storage.open(f.key());
    } catch (IOException e) {
      throw ApiException.notFound("FILE_NOT_FOUND", "Fayl tapılmadı");
    }
  }

  @Transactional
  public void delete(UUID id, UUID companyId) {
    int n = jdbc.sql("UPDATE file_assets SET deleted_at = now() WHERE id = :id AND owner_company_id = :c AND deleted_at IS NULL").param("id", id).param("c", companyId).update();
    if (n == 0) throw ApiException.notFound("FILE_NOT_FOUND", "Fayl tapılmadı");
    audit.log("file.deleted", "FILE", id, companyId, null);
  }
}
