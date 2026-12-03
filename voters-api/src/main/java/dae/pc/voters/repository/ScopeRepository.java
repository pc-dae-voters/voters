package dae.pc.voters.repository;

import dae.pc.voters.entity.Scope;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

/**
 * Repository for Scope entity operations.
 */
@Repository
public interface ScopeRepository extends JpaRepository<Scope, Integer> {
}
