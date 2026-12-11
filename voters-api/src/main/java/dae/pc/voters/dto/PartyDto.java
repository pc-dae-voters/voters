package dae.pc.voters.dto;

import jakarta.validation.constraints.*;

/**
 * A political party.
 */
public record PartyDto(
        @NotBlank @Size(max = 10) String code,
        @NotBlank @Size(max = 255) String name,
        @NotBlank @Pattern(regexp = "^#[0-9A-Fa-f]{6}$", message = "must be a colour, e.g. #E4003B") String colour,
        Boolean abstains
) {}
