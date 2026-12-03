package dae.pc.voters.repository;

import dae.pc.voters.entity.Birth;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Repository for Birth entity operations.
 */
@Repository
public interface BirthRepository extends BaseRepository<Birth, Integer> {

    Optional<Birth> findFirstByCitizenId(Integer citizenId);

    /**
     * The citizen ids of the parent's children born after the date, e.g. their children under 18.
     */
    @Query("select b.citizen.id from Birth b where (b.father.id = :parentId or b.mother.id = :parentId)"
            + " and b.date > :bornAfter and b.citizen is not null")
    List<Integer> findChildIdsBornAfter(Integer parentId, LocalDate bornAfter);
}
