package online.aztrip.team;

import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import online.aztrip.common.PageResponse;
import online.aztrip.common.Paging;
import online.aztrip.security.CurrentUser;
import online.aztrip.team.TeamDtos.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

public class TeamControllers {
  private TeamControllers() {}

  @RestController
  @RequestMapping("/api/v1/business")
  @RequiredArgsConstructor
  public static class BusinessTeam {
    private final TeamService team;
    private final JdbcClient jdbc;

    @GetMapping("/employees")
    @PreAuthorize("hasAuthority('employees.view')")
    public PageResponse<MemberView> members(@RequestParam(required = false) String q, @RequestParam(required = false) String status,
        @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return team.members(CurrentUser.companyId(), q, status, Paging.of(page, size));
    }

    @PostMapping("/employees")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('employees.invite')")
    public MemberView invite(@Valid @RequestBody InviteRequest r) {
      String name = jdbc.sql("SELECT brand_name FROM companies WHERE id = :c").param("c", CurrentUser.companyId()).query(String.class).single();
      return team.invite(CurrentUser.companyId(), r, name);
    }

    @PatchMapping("/employees/{id}")
    @PreAuthorize("hasAuthority('employees.update')")
    public MemberView update(@PathVariable UUID id, @Valid @RequestBody UpdateMemberRequest r) {
      return team.updateMember(CurrentUser.companyId(), id, r);
    }

    @GetMapping("/permissions")
    @PreAuthorize("hasAuthority('roles.view')")
    public List<PermissionView> permissions() {
      return team.permissions(CurrentUser.companyId());
    }

    @GetMapping("/roles")
    @PreAuthorize("hasAnyAuthority('roles.view','employees.view')")
    public List<RoleView> roles() {
      return team.roles(CurrentUser.companyId());
    }

    @PostMapping("/roles")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('roles.manage')")
    public RoleView createRole(@Valid @RequestBody RoleRequest r) {
      return team.createRole(CurrentUser.companyId(), r);
    }

    @PutMapping("/roles/{id}")
    @PreAuthorize("hasAuthority('roles.manage')")
    public RoleView updateRole(@PathVariable UUID id, @Valid @RequestBody RoleRequest r) {
      return team.updateRole(CurrentUser.companyId(), id, r);
    }

    @DeleteMapping("/roles/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('roles.manage')")
    public void deleteRole(@PathVariable UUID id) {
      team.deleteRole(CurrentUser.companyId(), id);
    }
  }

  @RestController
  @RequestMapping("/api/v1/admin")
  @RequiredArgsConstructor
  public static class AdminTeam {
    private final TeamService team;

    @GetMapping("/admins")
    @PreAuthorize("hasAuthority('platform.admins.view')")
    public PageResponse<MemberView> admins(@RequestParam(required = false) String q, @RequestParam(required = false) String status,
        @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
      return team.members(null, q, status, Paging.of(page, size));
    }

    @PostMapping("/admins")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('platform.admins.manage')")
    public MemberView invite(@Valid @RequestBody InviteRequest r) {
      return team.invite(null, r, "AzTrip");
    }

    @PatchMapping("/admins/{userId}")
    @PreAuthorize("hasAuthority('platform.admins.manage')")
    public MemberView update(@PathVariable UUID userId, @Valid @RequestBody UpdateMemberRequest r) {
      return team.updateMember(null, userId, r);
    }

    @GetMapping("/permissions")
    @PreAuthorize("hasAuthority('platform.admins.view')")
    public List<PermissionView> permissions() {
      return team.permissions(null);
    }

    @GetMapping("/roles")
    @PreAuthorize("hasAuthority('platform.admins.view')")
    public List<RoleView> roles() {
      return team.roles(null);
    }

    @PostMapping("/roles")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('platform.roles.manage')")
    public RoleView createRole(@Valid @RequestBody RoleRequest r) {
      return team.createRole(null, r);
    }

    @PutMapping("/roles/{id}")
    @PreAuthorize("hasAuthority('platform.roles.manage')")
    public RoleView updateRole(@PathVariable UUID id, @Valid @RequestBody RoleRequest r) {
      return team.updateRole(null, id, r);
    }

    @DeleteMapping("/roles/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAuthority('platform.roles.manage')")
    public void deleteRole(@PathVariable UUID id) {
      team.deleteRole(null, id);
    }
  }
}
