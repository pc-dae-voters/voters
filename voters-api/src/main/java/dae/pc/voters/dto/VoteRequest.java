package dae.pc.voters.dto;

import jakarta.validation.constraints.NotNull;

/**
 * A vote, for a candidate in a contest, the contest's INVALID candidate to spoil the ballot.
 */
public record VoteRequest(
        @NotNull Integer contestId,
        @NotNull Integer candidateId
) {}
