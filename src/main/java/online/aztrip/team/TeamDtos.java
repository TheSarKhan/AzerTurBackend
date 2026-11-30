package online.aztrip.team;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class TeamDtos {
  private TeamDtos() {}

  public record MemberView(UUID id, UUID userId, String fullName, String email, String phone, String jobTitle, UUID roleId, String roleName, String roleCode, String status, Instant joinedAt, Instant lastLoginAt) {}

  public record InviteRequest(@NotBlank @Email @Size(max = 254) String email, @NotBlank @Size(max = 160) String fullName, @NotNull UUID roleId, @Size(max = 100) String jobTitle) {}

  public record UpdateMemberRequest(UUID roleId, @Size(max = 100) String jobTitle, String status) {}

  public record RoleView(UUID id, String code, String name, String description, boolean system, int members, List<String> permissions) {}

  public record RoleRequest(@NotBlank @Size(max = 80) String name, @Size(max = 250) String description, @NotNull List<String> permissions) {}

  public record PermissionView(String code, String module, String description) {}
}
