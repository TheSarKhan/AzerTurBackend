package online.aztrip.crm;

import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import online.aztrip.common.*;
import online.aztrip.crm.CrmDtos.*;
import online.aztrip.notification.NotificationService;
import online.aztrip.security.CurrentUser;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class TaskService {
  private final JdbcClient jdbc;
  private final CustomerService customers;
  private final NotificationService notifications;

  static final String SELECT =
      "SELECT t.id, t.title, t.description, t.priority, t.assignee_member_id, au.full_name AS assignee_name, t.due_at, t.completed_at, t.lead_id, t.customer_id, t.booking_id "
          + "FROM tasks t LEFT JOIN company_members am ON am.id = t.assignee_member_id LEFT JOIN users au ON au.id = am.user_id";

  static final RowMapper<TaskView> ROW = (rs, n) -> {
    Instant due = rs.getTimestamp("due_at") == null ? null : rs.getTimestamp("due_at").toInstant();
    Instant done = rs.getTimestamp("completed_at") == null ? null : rs.getTimestamp("completed_at").toInstant();
    return new TaskView(rs.getObject("id", UUID.class), rs.getString("title"), rs.getString("description"), rs.getString("priority"), rs.getObject("assignee_member_id", UUID.class), rs.getString("assignee_name"),
        due, done, rs.getObject("lead_id", UUID.class), rs.getObject("customer_id", UUID.class), rs.getObject("booking_id", UUID.class), due != null && done == null && due.isBefore(Instant.now()));
  };

  @Transactional
  public TaskView create(UUID companyId, TaskRequest r) {
    String priority = r.priority() == null ? "MEDIUM" : r.priority();
    if (!Set.of("LOW", "MEDIUM", "HIGH").contains(priority)) throw ApiException.invalid("priority", "INVALID_PRIORITY", "Prioritet yanlışdır");
    customers.checkAssignee(companyId, r.assigneeMemberId());
    checkLinks(companyId, r);
    UUID id = Ids.next();
    UUID assignee = r.assigneeMemberId() != null ? r.assigneeMemberId() : CurrentUser.memberId();
    jdbc.sql("INSERT INTO tasks (id, company_id, title, description, priority, assignee_member_id, due_at, lead_id, customer_id, booking_id, created_by) VALUES (:id, :c, :t, :d, :p, :a, :due, :l, :cu, :b, :by)")
        .param("id", id).param("c", companyId).param("t", r.title().trim()).param("d", Text.blankToNull(r.description())).param("p", priority).param("a", assignee)
        .param("due", r.dueAt() == null ? null : java.sql.Timestamp.from(r.dueAt())).param("l", r.leadId()).param("cu", r.customerId()).param("b", r.bookingId()).param("by", CurrentUser.userId()).update();
    UUID assigneeUser = jdbc.sql("SELECT user_id FROM company_members WHERE id = :m").param("m", assignee).query(UUID.class).single();
    if (!assigneeUser.equals(CurrentUser.userId())) notifications.toUser(assigneeUser, companyId, "task.assigned", "Sizə yeni tapşırıq təyin edildi", r.title(), "/tasks");
    return get(companyId, id);
  }

  private void checkLinks(UUID companyId, TaskRequest r) {
    if (r.leadId() != null && jdbc.sql("SELECT 1 FROM leads WHERE id = :i AND company_id = :c").param("i", r.leadId()).param("c", companyId).query(Integer.class).optional().isEmpty()) throw ApiException.invalid("leadId", "LEAD_NOT_FOUND", "Müraciət tapılmadı");
    if (r.customerId() != null && jdbc.sql("SELECT 1 FROM customers WHERE id = :i AND company_id = :c").param("i", r.customerId()).param("c", companyId).query(Integer.class).optional().isEmpty()) throw ApiException.invalid("customerId", "CUSTOMER_NOT_FOUND", "Müştəri tapılmadı");
    if (r.bookingId() != null && jdbc.sql("SELECT 1 FROM bookings WHERE id = :i AND company_id = :c").param("i", r.bookingId()).param("c", companyId).query(Integer.class).optional().isEmpty()) throw ApiException.invalid("bookingId", "BOOKING_NOT_FOUND", "Rezervasiya tapılmadı");
  }

  @Transactional
  public TaskView update(UUID companyId, UUID id, TaskRequest r) {
    get(companyId, id);
    String priority = r.priority() == null ? "MEDIUM" : r.priority();
    if (!Set.of("LOW", "MEDIUM", "HIGH").contains(priority)) throw ApiException.invalid("priority", "INVALID_PRIORITY", "Prioritet yanlışdır");
    customers.checkAssignee(companyId, r.assigneeMemberId());
    jdbc.sql("UPDATE tasks SET title = :t, description = :d, priority = :p, assignee_member_id = COALESCE(:a, assignee_member_id), due_at = :due, reminded_at = NULL, updated_at = now() WHERE id = :id AND company_id = :c")
        .param("t", r.title().trim()).param("d", Text.blankToNull(r.description())).param("p", priority).param("a", r.assigneeMemberId()).param("due", r.dueAt() == null ? null : java.sql.Timestamp.from(r.dueAt()))
        .param("id", id).param("c", companyId).update();
    return get(companyId, id);
  }

  @Transactional
  public TaskView complete(UUID companyId, UUID id, boolean done) {
    int n = jdbc.sql("UPDATE tasks SET completed_at = CASE WHEN :d THEN COALESCE(completed_at, now()) ELSE NULL END, updated_at = now() WHERE id = :id AND company_id = :c").param("d", done).param("id", id).param("c", companyId).update();
    if (n == 0) throw ApiException.notFound("TASK_NOT_FOUND", "Tapşırıq tapılmadı");
    return get(companyId, id);
  }

  @Transactional
  public void delete(UUID companyId, UUID id) {
    int n = jdbc.sql("DELETE FROM tasks WHERE id = :id AND company_id = :c").param("id", id).param("c", companyId).update();
    if (n == 0) throw ApiException.notFound("TASK_NOT_FOUND", "Tapşırıq tapılmadı");
  }

  @Transactional(readOnly = true)
  public TaskView get(UUID companyId, UUID id) {
    return jdbc.sql(SELECT + " WHERE t.id = :id AND t.company_id = :c").param("id", id).param("c", companyId).query(ROW).optional().orElseThrow(() -> ApiException.notFound("TASK_NOT_FOUND", "Tapşırıq tapılmadı"));
  }

  @Transactional(readOnly = true)
  public PageResponse<TaskView> list(UUID companyId, UUID assignee, String state, UUID leadId, UUID customerId, Paging paging) {
    SqlQuery q = new SqlQuery(SELECT.substring("SELECT ".length(), SELECT.indexOf(" FROM tasks")), "tasks t LEFT JOIN company_members am ON am.id = t.assignee_member_id LEFT JOIN users au ON au.id = am.user_id")
        .where("t.company_id = :c", "c", companyId);
    q.whereIf(assignee, "t.assignee_member_id = :a", "a");
    q.whereIf(leadId, "t.lead_id = :l", "l");
    q.whereIf(customerId, "t.customer_id = :cu", "cu");
    if ("open".equals(state)) q.where("t.completed_at IS NULL");
    else if ("done".equals(state)) q.where("t.completed_at IS NOT NULL");
    else if ("overdue".equals(state)) q.where("t.completed_at IS NULL AND t.due_at < now()");
    return q.page(jdbc, paging, "t.completed_at NULLS FIRST, t.due_at NULLS LAST, t.id", ROW);
  }
}
