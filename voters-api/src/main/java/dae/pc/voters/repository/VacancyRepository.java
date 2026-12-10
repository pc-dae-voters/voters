package dae.pc.voters.repository;

import dae.pc.voters.entity.Vacancy;
import org.springframework.stereotype.Repository;

/**
 * Repository for Vacancy entity operations.
 */
@Repository
public interface VacancyRepository extends BaseRepository<Vacancy, Integer> {
}
