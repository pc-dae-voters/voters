package dae.pc.voters.service;

import dae.pc.voters.dto.ContestDto;
import dae.pc.voters.entity.Contest;
import dae.pc.voters.repository.ContestRepository;
import dae.pc.voters.security.ResourcePolicy;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.util.Set;

/**
 * Service for contests, an election in one constituency, read only: they're created and deleted with their election.
 * List filters: electionId, constituencyId, constituency, part of its name, and status, the election's status.
 */
@Service
public class ContestService extends CrudService<Contest, ContestDto, Integer> {

    private final ElectionData electionData;

    public ContestService(ContestRepository repository, ElectionData electionData) {
        super(repository, "Contest", "contests");
        this.electionData = electionData;
    }

    @Override
    protected ContestDto toDto(Contest c) {
        var e = c.getElection();
        ElectionData.Result result = electionData.result(c.getId());
        Double turnout = result.votesCast() != null && c.getElectorate() != null && c.getElectorate() > 0
                ? (double) result.votesCast() / c.getElectorate() : null;
        return new ContestDto(c.getId(), e.getId(), e.getName(), e.getElectionDate(), e.getType(), e.getStatus(),
                c.getConstituency().getId(), c.getConstituency().getName(), c.getElectorate(), result.votesCast(),
                turnout, result.majority(), result.declared() ? c.getWinnerCandidateId() : null,
                result.previousContestId(), result.candidates());
    }

    @Override
    protected Contest newEntity() {
        throw new BadRequestException("Contests are created with their election");
    }

    @Override
    protected void apply(ContestDto dto, Contest entity) {
        throw new BadRequestException("Contests are created with their election");
    }

    @Override
    protected Specification<Contest> filter(Filters<Contest> filters) {
        return filters
                .equal(filters.getInt("electionId"), root -> root.get("election").get("id"))
                .equal(filters.getInt("constituencyId"), root -> root.get("constituency").get("id"))
                .add(filters.get("constituency"), q -> (root, query, cb) ->
                        Filters.contains(cb, root.get("constituency").get("name"), q))
                .equal(filters.get("status"), root -> root.get("election").get("status"))
                .build();
    }

    @Override
    protected Sort defaultSort() {
        return Sort.by(Sort.Direction.DESC, "election.electionDate").and(Sort.by("constituency.name"));
    }

    /** A contest is in its constituency. */
    @Override
    public ResourcePolicy<Contest> accessPolicy() {
        return inConstituency(root -> root.get("constituency").get("id"));
    }

    static <E> ResourcePolicy<E> inConstituency(java.util.function.Function<jakarta.persistence.criteria.Root<E>,
            jakarta.persistence.criteria.Path<?>> constituency) {
        return new ResourcePolicy<>() {
            @Override
            public Specification<E> in(Set<Integer> constituencies) {
                return (root, query, cb) -> constituencies == null ? cb.conjunction()
                        : constituencies.isEmpty() ? cb.disjunction() : constituency.apply(root).in(constituencies);
            }

            @Override
            public Specification<E> unplaced() {
                return (root, query, cb) -> cb.disjunction();
            }
        };
    }
}
