package dae.pc.voters.service;

import dae.pc.voters.dto.MarriageDto;
import dae.pc.voters.entity.Marriage;
import dae.pc.voters.repository.CitizenRepository;
import dae.pc.voters.repository.MarriageRepository;
import dae.pc.voters.security.ResourcePolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.util.Set;

/**
 * Service for marriages. List filters: q, words in either partner's name, citizenId, either partner, and current, true
 * for marriages that have not ended in divorce.
 */
@Service
public class MarriageService extends CrudService<Marriage, MarriageDto, Integer> {

    private final CitizenRepository citizenRepository;

    @Autowired
    public MarriageService(MarriageRepository repository, CitizenRepository citizenRepository) {
        super(repository, "Marriage", "marriages");
        this.citizenRepository = citizenRepository;
    }

    @Override
    protected MarriageDto toDto(Marriage m) {
        var p1 = m.getPartner1();
        var p2 = m.getPartner2();
        return new MarriageDto(m.getId(),
                p1 != null ? p1.getId() : null, Names.of(p1),
                p2 != null ? p2.getId() : null, Names.of(p2),
                m.getMarriedDate(), m.getDivorcedDate());
    }

    @Override
    protected Marriage newEntity() {
        return new Marriage();
    }

    @Override
    protected void apply(MarriageDto dto, Marriage m) {
        if (dto.partner1Id().equals(dto.partner2Id())) {
            throw new BadRequestException("A citizen can't marry themselves");
        }
        if (dto.divorcedDate() != null && dto.divorcedDate().isBefore(dto.marriedDate())) {
            throw new BadRequestException("The divorce date is before the marriage date");
        }
        m.setPartner1(reference(citizenRepository, dto.partner1Id(), "Citizen"));
        m.setPartner2(reference(citizenRepository, dto.partner2Id(), "Citizen"));
        m.setMarriedDate(dto.marriedDate());
        m.setDivorcedDate(dto.divorcedDate());
    }

    @Override
    protected Specification<Marriage> filter(Filters<Marriage> filters) {
        return filters
                .add(filters.get("q"), q -> Specification.anyOf(Names.matching(q, root -> root.join("partner1")),
                        Names.matching(q, root -> root.join("partner2"))))
                .add(filters.getInt("citizenId"), id -> (root, query, cb) -> cb.or(
                        cb.equal(root.get("partner1").get("id"), id), cb.equal(root.get("partner2").get("id"), id)))
                .add(filters.getBoolean("current"), current -> (root, query, cb) ->
                        current ? cb.isNull(root.get("divorcedDate")) : cb.isNotNull(root.get("divorcedDate")))
                .build();
    }

    /**
     * A marriage is in both partners' domiciles' constituencies, and is both partners' own record.
     */
    @Override
    public ResourcePolicy<Marriage> accessPolicy() {
        return new ResourcePolicy<>() {
            @Override
            public Specification<Marriage> in(Set<Integer> constituencies) {
                return (root, query, cb) -> cb.or(
                        Domicile.citizenIn(root.get("partner1").get("id"), constituencies, query, cb),
                        Domicile.citizenIn(root.get("partner2").get("id"), constituencies, query, cb));
            }

            @Override
            public Specification<Marriage> own(Set<Integer> citizenIds) {
                return (root, query, cb) -> cb.or(root.get("partner1").get("id").in(citizenIds),
                        root.get("partner2").get("id").in(citizenIds));
            }
        };
    }
}
