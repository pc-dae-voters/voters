package dae.pc.voters.dto;

import java.time.Instant;

/**
 * A bearer token, sent in requests' Authorization header, "Bearer &lt;token&gt;".
 */
public record TokenDto(
        String token,
        String tokenType,
        Instant expiresAt,
        CurrentUserDto user
) {
}
