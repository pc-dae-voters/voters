package dae.pc.voters.service;

import dae.pc.voters.dto.CitizenChangeDto;
import dae.pc.voters.entity.CitizenChange;
import dae.pc.voters.repository.CitizenChangeRepository;
import dae.pc.voters.repository.CitizenRepository;
import dae.pc.voters.security.ResourcePolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.util.Set;

/**
 * Service for changes to citizens' records. List filters: q, words in the citizen's name, and citizenId.
 */
@Service
public class CitizenChangeService extends CrudService<CitizenChange, CitizenChangeDto, Integer> {

    private final CitizenRepository citizenRepository;

    @Autowired
    public CitizenChangeService(CitizenChangeRepository repository, CitizenRepository citizenRepository) {
        super(repository, "Citizen change", "citizen-changes");
        this.citizenRepository = citizenRepository;
    }

    @Override
    protected CitizenChangeDto toDto(CitizenChange change) {
        var citizen = change.getCitizen();
        return new CitizenChangeDto(change.getId(), citizen != null ? citizen.getId() : null, Names.of(citizen),
                change.getChangeDate(), change.getDetails());
    }

    @Override
    protected CitizenChange newEntity() {
        return new CitizenChange();
    }

    @Override
    protected void apply(CitizenChangeDto dto, CitizenChange change) {
        change.setCitizen(reference(citizenRepository, dto.citizenId(), "Citizen"));
        change.setChangeDate(dto.changeDate());
        change.setDetails(dto.details());
    }

    @Override
    protected Specification<CitizenChange> filter(Filters<CitizenChange> filters) {
        return filters
                .add(filters.get("q"), q -> Names.matching(q, root -> root.join("citizen")))
                .equal(filters.getInt("citizenId"), root -> root.get("citizen").get("id"))
                .build();
    }

    /**
     * A change is in its citizen's domicile's constituencies.
     */
    @Override
    public ResourcePolicy<CitizenChange> accessPolicy() {
        return constituencies -> (root, query, cb) ->
                Domicile.citizenIn(root.get("citizen").get("id"), constituencies, query, cb);
    }
}
