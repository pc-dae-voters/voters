package dae.pc.voters.repository;

import dae.pc.voters.entity.Candidate;
import org.springframework.stereotype.Repository;

/**
 * Repository for Candidate entity operations.
 */
@Repository
public interface CandidateRepository extends BaseRepository<Candidate, Integer> {
}
