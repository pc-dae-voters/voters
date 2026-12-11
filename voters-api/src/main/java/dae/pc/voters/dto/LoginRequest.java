package dae.pc.voters.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

/**
 * A request to sign in. A citizen's username is their citizen id. expiresInHours is how long the token is valid for,
 * up to the API's maximum, the API's default if it's not set.
 */
public record LoginRequest(
        @NotBlank String username,
        @NotBlank String password,
        @Positive Integer expiresInHours
) {
}
