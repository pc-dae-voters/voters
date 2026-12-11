package dae.pc.voters.repository;

import dae.pc.voters.entity.Election;
import org.springframework.stereotype.Repository;

/**
 * Repository for Election entity operations.
 */
@Repository
public interface ElectionRepository extends BaseRepository<Election, Integer> {
}
