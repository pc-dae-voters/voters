package dae.pc.voters.dto;

import java.time.LocalDate;

/**
 * A constituency's member of parliament, the winner of its latest declared contest.
 */
public record MemberDto(
        Integer constituencyId,
        String constituency,
        Integer citizenId,
        Long voterId,
        String name,
        String partyCode,
        String partyName,
        String partyColour,
        Integer contestId,
        Integer electionId,
        LocalDate electedOn,
        boolean byElection
) {}
