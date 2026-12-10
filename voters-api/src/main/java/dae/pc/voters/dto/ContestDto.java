package dae.pc.voters.dto;

import java.time.LocalDate;
import java.util.List;

/**
 * An election in one constituency, with its candidates. Once declared, the votes cast, turnout and majority, and the previous contest in the constituency, which the candidates' share changes are from.
 */
public record ContestDto(
        Integer id,
        Integer electionId,
        String election,
        LocalDate electionDate,
        String electionType,
        String status,
        Integer constituencyId,
        String constituency,
        Integer electorate,
        Integer votesCast,
        Double turnout,
        Integer majority,
        Integer winnerCandidateId,
        Integer previousContestId,
        List<CandidateDto> candidates
) {}
