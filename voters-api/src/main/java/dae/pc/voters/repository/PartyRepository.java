package dae.pc.voters.repository;

import dae.pc.voters.entity.Party;
import org.springframework.stereotype.Repository;

/**
 * Repository for Party entity operations.
 */
@Repository
public interface PartyRepository extends BaseRepository<Party, String> {
}
