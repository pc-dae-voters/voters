package dae.pc.voters.service;

import dae.pc.voters.dto.ConstituencyDto;
import dae.pc.voters.entity.Constituency;
import dae.pc.voters.repository.ConstituencyRepository;
import dae.pc.voters.security.ResourcePolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;

/**
 * Service for constituencies, with their sitting member or vacancy. List filters: q, part of the name or code, nation,
 * region, partyCode, the sitting member's party, and vacant=true, the seats that are vacant.
 */
@Service
public class ConstituencyService extends CrudService<Constituency, ConstituencyDto, Integer> {

    private final ConstituencyRepository constituencyRepository;
    private final ElectionData electionData;

    @Autowired
    public ConstituencyService(ConstituencyRepository repository, ElectionData electionData) {
        super(repository, "Constituency", "constituencies");
        this.constituencyRepository = repository;
        this.electionData = electionData;
    }

    @Override
    protected ConstituencyDto toDto(Constituency c) {
        return new ConstituencyDto(c.getId(), c.getCode(), c.getName(), c.getTla(), c.getNation(), c.getRegion(),
                c.getCtype(), c.getArea(), electionData.memberToday(c.getId()), electionData.vacancyToday(c.getId()));
    }

    @Override
    protected Constituency newEntity() {
        return new Constituency();
    }

    @Override
    protected void apply(ConstituencyDto dto, Constituency c) {
        c.setCode(dto.code());
        c.setName(dto.name());
        c.setTla(dto.tla());
        c.setNation(dto.nation());
        c.setRegion(dto.region());
        c.setCtype(dto.ctype());
        c.setArea(dto.area());
    }

    @Override
    protected Specification<Constituency> filter(Filters<Constituency> filters) {
        return filters
                .add(filters.get("q"), q -> (root, query, cb) -> cb.or(
                        Filters.contains(cb, root.get("name"), q), Filters.contains(cb, root.get("code"), q)))
                .equal(filters.get("nation"), root -> root.get("nation"))
                .equal(filters.get("region"), root -> root.get("region"))
                .add(filters.get("partyCode"), party -> (root, query, cb) -> inIds(cb, root, electionData.heldBy(party)))
                .add(Boolean.TRUE.equals(filters.getBoolean("vacant")) ? true : null,
                        v -> (root, query, cb) -> inIds(cb, root, electionData.vacantSeats()))
                .build();
    }

    private static jakarta.persistence.criteria.Predicate inIds(jakarta.persistence.criteria.CriteriaBuilder cb,
                                                                jakarta.persistence.criteria.Root<Constituency> root,
                                                                Set<Integer> ids) {
        return ids.isEmpty() ? cb.disjunction() : root.get("id").in(ids);
    }

    @Transactional(readOnly = true)
    public List<String> nations() {
        return constituencyRepository.findNations();
    }

    @Transactional(readOnly = true)
    public List<String> regions() {
        return constituencyRepository.findRegions();
    }

    /**
     * A constituency is in itself.
     */
    @Override
    public ResourcePolicy<Constituency> accessPolicy() {
        return new ResourcePolicy<>() {
            @Override
            public Specification<Constituency> in(Set<Integer> constituencies) {
                return (root, query, cb) -> constituencies == null ? cb.conjunction() : root.get("id").in(constituencies);
            }

            @Override
            public Specification<Constituency> unplaced() {
                return (root, query, cb) -> cb.disjunction();
            }
        };
    }
}
