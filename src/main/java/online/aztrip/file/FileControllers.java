package online.aztrip.file;

import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.audit.AuditService;
import online.aztrip.common.ApiException;
import online.aztrip.file.FileService.FileView;
import online.aztrip.file.FileService.Stored;
import online.aztrip.security.CurrentUser;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

public class FileControllers {
  private FileControllers() {}

  static ResponseEntity<InputStreamResource> stream(FileService files, Stored f, boolean publicCache) {
    InputStream in = files.open(f);
    var builder = ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(f.contentType()))
        .contentLength(f.size())
        .eTag("\"" + f.sha256() + "\"")
        .header("X-Content-Type-Options", "nosniff")
        .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().filename(f.name(), java.nio.charset.StandardCharsets.UTF_8).build().toString());
    builder.cacheControl(publicCache ? CacheControl.maxAge(java.time.Duration.ofDays(365)).cachePublic().immutable() : CacheControl.noStore());
    return builder.body(new InputStreamResource(in));
  }

  @RestController
  @RequestMapping("/api/v1/public/files")
  @RequiredArgsConstructor
  public static class PublicFiles {
    private final FileService files;

    @GetMapping("/{id}")
    public ResponseEntity<InputStreamResource> get(@PathVariable UUID id) {
      Stored f = files.find(id);
      if (!"PUBLIC".equals(f.visibility())) throw ApiException.notFound("FILE_NOT_FOUND", "Fayl tapılmadı");
      return stream(files, f, true);
    }
  }

  @RestController
  @RequestMapping("/api/v1/business/files")
  @RequiredArgsConstructor
  public static class BusinessFiles {
    private final FileService files;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public FileView upload(@RequestParam("file") MultipartFile file, @RequestParam("purpose") String purpose) {
      return files.upload(file, purpose, CurrentUser.companyId(), CurrentUser.userId());
    }

    @GetMapping("/{id}")
    public ResponseEntity<InputStreamResource> get(@PathVariable UUID id) {
      Stored f = files.find(id);
      if (!CurrentUser.companyId().equals(f.ownerCompanyId())) throw ApiException.notFound("FILE_NOT_FOUND", "Fayl tapılmadı");
      return stream(files, f, false);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id) {
      files.delete(id, CurrentUser.companyId());
    }
  }

  @RestController
  @RequestMapping("/api/v1/admin/files")
  @RequiredArgsConstructor
  public static class AdminFiles {
    private final FileService files;
    private final AuditService audit;

    /** Private company documents are readable for review; every access is audited. */
    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('platform.companies.review') or hasAuthority('platform.listings.moderate')")
    public ResponseEntity<InputStreamResource> get(@PathVariable UUID id) throws IOException {
      Stored f = files.find(id);
      audit.log("file.admin_access", "FILE", id, f.ownerCompanyId(), f.name());
      return stream(files, f, false);
    }
  }
}
