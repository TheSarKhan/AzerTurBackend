package online.aztrip.security;

import java.util.Set;
import java.util.UUID;

public record PrincipalSnapshot(UUID userId, UUID companyId, String companyStatus, String roleCode, Set<String> permissions) {}
