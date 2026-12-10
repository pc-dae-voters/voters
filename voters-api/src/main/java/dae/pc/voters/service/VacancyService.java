package dae.pc.voters.service;

import dae.pc.voters.dto.VacancyDto;
import dae.pc.voters.entity.Vacancy;
import dae.pc.voters.repository.CitizenRepository;
import dae.pc.voters.repository.ElectionRepository;
import dae.pc.voters.repository.VacancyRepository;
import dae.pc.voters.security.ResourcePolicy;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

/**
 * Service for vacant seats, read only: the election manager records deaths, and calling a by-election for a sitting
 * member records their resignation. List filters: constituencyId, open=true, the seats still vacant, and reason.
 */
@Service
public class VacancyService extends CrudService<Vacancy, VacancyDto, Integer> {

    private final CitizenRepository citizenRepository;
    private final ElectionRepository electionRepository;

    public VacancyService(VacancyRepository repository, CitizenRepository citizenRepository,
                          ElectionRepository electionRepository) {
        super(repository, "Vacancy", "vacancies");
        this.citizenRepository = citizenRepository;
        this.electionRepository = electionRepository;
    }

    @Override
    protected VacancyDto toDto(Vacancy v) {
        String member = v.getMemberCitizenId() != null
                ? citizenRepository.findById(v.getMemberCitizenId()).map(Names::of).orElse(null) : null;
        var byElection = v.getByElectionId() != null ? electionRepository.findById(v.getByElectionId()).orElse(null) : null;
        return new VacancyDto(v.getId(), v.getConstituency().getId(), v.getConstituency().getName(),
                v.getMemberCitizenId(), member, v.getPartyCode(), v.getContestId(), v.getVacatedOn(), v.getReason(),
                v.getByElectionId(), byElection != null ? byElection.getElectionDate() : null, v.getFilledOn());
    }

    @Override
    protected Vacancy newEntity() {
        throw new BadRequestException("Vacancies are recorded by the election manager, or by calling a by-election");
    }

    @Override
    protected void apply(VacancyDto dto, Vacancy entity) {
        throw new BadRequestException("Vacancies are recorded by the election manager, or by calling a by-election");
    }

    @Override
    protected Specification<Vacancy> filter(Filters<Vacancy> filters) {
        return filters
                .equal(filters.getInt("constituencyId"), root -> root.get("constituency").get("id"))
                .add(Boolean.TRUE.equals(filters.getBoolean("open")) ? true : null,
                        o -> (root, query, cb) -> cb.isNull(root.get("filledOn")))
                .equal(filters.get("reason"), root -> root.get("reason"))
                .build();
    }

    @Override
    protected Sort defaultSort() {
        return Sort.by(Sort.Direction.DESC, "vacatedOn");
    }

    @Override
    public ResourcePolicy<Vacancy> accessPolicy() {
        return ContestService.inConstituency(root -> root.get("constituency").get("id"));
    }
}
