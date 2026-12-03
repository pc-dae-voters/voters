package dae.pc.voters.repository;

import dae.pc.voters.entity.AuthKey;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * Repository for AuthKey entity operations.
 */
@Repository
public interface AuthKeyRepository extends JpaRepository<AuthKey, Integer> {

    Optional<AuthKey> findFirstByOrderByIdDesc();
}
