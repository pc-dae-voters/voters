package dae.pc.voters.repository;

import dae.pc.voters.entity.User;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * Repository for User entity operations.
 */
@Repository
public interface UserRepository extends BaseRepository<User, Integer> {

    Optional<User> findByUsername(String username);

    Optional<User> findByCitizenId(Integer citizenId);
}
