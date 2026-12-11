package dae.pc.voters.dto;

import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

/**
 * A general election or a by-election. constituencyId is the by-election's constituency, given when it's created. The status is changed by the election manager.
 */
public record ElectionDto(
        Integer id,
        @NotBlank @Size(max = 255) String name,
        @NotNull LocalDate electionDate,
        @NotBlank @Pattern(regexp = "NATIONAL|BY_ELECTION", message = "must be NATIONAL or BY_ELECTION") String type,
        String status,
        LocalTime pollsOpen,
        LocalTime pollsClose,
        LocalDateTime openedAt,
        LocalDateTime closedAt,
        LocalDateTime declaredAt,
        String createdBy,
        Integer constituencyId,
        String constituency,
        Integer contests
) {}
