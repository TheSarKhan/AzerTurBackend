package online.aztrip.security;

import java.io.Serializable;
import java.util.UUID;
import online.aztrip.identity.UserType;

/** Authenticated caller. companyId and memberId are only set for business users and come from the signed token. */
public record AuthPrincipal(UUID userId, UserType type, UUID companyId, UUID memberId, UUID sessionId, String companyStatus)
    implements Serializable {}
