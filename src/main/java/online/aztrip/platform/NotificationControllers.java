package online.aztrip.platform;

import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.common.*;
import online.aztrip.platform.PlatformDtos.*;
import online.aztrip.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;

/** The same in-app notification inbox for customers, company staff and platform admins. */
public class NotificationControllers {
  private NotificationControllers() {}

  @RequiredArgsConstructor
  abstract static class Base {
    protected final JdbcClient jdbc;

    @GetMapping
    public PageResponse<NotificationView> list(@RequestParam(required = false) Boolean unread, @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      SqlQuery q = new SqlQuery("id, type, title, body, link, read_at IS NOT NULL AS read, created_at", "notifications").where("user_id = :u", "u", CurrentUser.userId());
      var p = CurrentUser.get();
      if (p.companyId() != null) q.where("(company_id = :co OR company_id IS NULL)", "co", p.companyId());
      if (Boolean.TRUE.equals(unread)) q.where("read_at IS NULL");
      return q.page(jdbc, Paging.of(page, size), "created_at DESC, id", (rs, n) -> new NotificationView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getBoolean(6), rs.getTimestamp(7).toInstant()));
    }

    @GetMapping("/unread-count")
    public UnreadCount unread() {
      var p = CurrentUser.get();
      return new UnreadCount(jdbc.sql("SELECT count(*) FROM notifications WHERE user_id = :u AND read_at IS NULL AND (CAST(:c AS uuid) IS NULL OR company_id = CAST(:c AS uuid) OR company_id IS NULL)").param("u", p.userId()).param("c", p.companyId()).query(Long.class).single());
    }

    @PostMapping("/{id}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void read(@PathVariable UUID id) {
      jdbc.sql("UPDATE notifications SET read_at = COALESCE(read_at, now()) WHERE id = :i AND user_id = :u").param("i", id).param("u", CurrentUser.userId()).update();
    }

    @PostMapping("/read-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void readAll() {
      jdbc.sql("UPDATE notifications SET read_at = now() WHERE user_id = :u AND read_at IS NULL").param("u", CurrentUser.userId()).update();
    }
  }

  @RestController
  @RequestMapping("/api/v1/me/notifications")
  public static class Customer extends Base {
    public Customer(JdbcClient jdbc) { super(jdbc); }
  }

  @RestController
  @RequestMapping("/api/v1/business/notifications")
  public static class Business extends Base {
    public Business(JdbcClient jdbc) { super(jdbc); }
  }

  @RestController
  @RequestMapping("/api/v1/admin/notifications")
  public static class Admin extends Base {
    public Admin(JdbcClient jdbc) { super(jdbc); }
  }
}
