package dae.pc.voters.repository;

import dae.pc.voters.entity.Contest;
import org.springframework.stereotype.Repository;

/**
 * Repository for Contest entity operations.
 */
@Repository
public interface ContestRepository extends BaseRepository<Contest, Integer> {
}
