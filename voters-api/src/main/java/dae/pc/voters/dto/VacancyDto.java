package dae.pc.voters.dto;

import java.time.LocalDate;

/**
 * A seat left vacant by its member's death or resignation, and the by-election that fills it.
 */
public record VacancyDto(
        Integer id,
        Integer constituencyId,
        String constituency,
        Integer memberCitizenId,
        String member,
        String partyCode,
        Integer contestId,
        LocalDate vacatedOn,
        String reason,
        Integer byElectionId,
        LocalDate byElectionDate,
        LocalDate filledOn
) {}
