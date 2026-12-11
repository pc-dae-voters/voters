package dae.pc.voters.dto;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

/**
 * The signed in voter's ballot in an open contest: the candidates and whether they've voted, never how.
 */
public record BallotDto(
        Integer contestId,
        Integer electionId,
        String election,
        LocalDate electionDate,
        LocalTime pollsOpen,
        LocalTime pollsClose,
        Integer constituencyId,
        String constituency,
        boolean open,
        boolean voted,
        List<CandidateDto> candidates
) {}
