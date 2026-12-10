package dae.pc.voters.dto;

import jakarta.validation.constraints.*;

/**
 * A candidate in a contest. votes, share and shareChange, the change in the party's share since the constituency's previous contest, are only given once the election is declared.
 */
public record CandidateDto(
        Integer id,
        @NotNull Integer contestId,
        Integer electionId,
        String election,
        Integer constituencyId,
        String constituency,
        @NotBlank String partyCode,
        String partyName,
        String partyColour,
        Integer citizenId,
        Long voterId,
        String name,
        Integer votes,
        Double share,
        Double shareChange,
        Boolean elected,
        String nominatedBy
) {}
