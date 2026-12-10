package dae.pc.voters.dto;

import java.time.LocalDate;

/**
 * A vacant seat, with the by-election that will fill it, if one has been called.
 */
public record SeatVacancyDto(
        Integer constituencyId,
        String constituency,
        String partyCode,
        LocalDate vacatedOn,
        String reason,
        Integer byElectionId,
        LocalDate byElectionDate
) {}
