package dae.pc.voters.service;

import dae.pc.voters.dto.BirthDto;
import dae.pc.voters.entity.Birth;
import dae.pc.voters.repository.BirthRepository;
import dae.pc.voters.repository.CitizenRepository;
import dae.pc.voters.repository.PlaceRepository;
import dae.pc.voters.security.ResourcePolicy;
import dae.pc.voters.security.UserSync;
import jakarta.persistence.criteria.JoinType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.util.Set;

/**
 * Service for birth records. List filters: q, words in the citizen's name, parent, words in either parent's name, place,
 * part of the place's name, citizenId, fatherId, motherId, parentId, either parent, and placeId.
 */
@Service
public class BirthService extends CrudService<Birth, BirthDto, Integer> {

    private final CitizenRepository citizenRepository;
    private final PlaceRepository placeRepository;
    private final Names names;
    private final UserSync userSync;

    @Autowired
    public BirthService(BirthRepository repository, CitizenRepository citizenRepository,
                        PlaceRepository placeRepository, Names names, UserSync userSync) {
        super(repository, "Birth", "births");
        this.citizenRepository = citizenRepository;
        this.placeRepository = placeRepository;
        this.names = names;
        this.userSync = userSync;
    }

    @Override
    protected BirthDto toDto(Birth b) {
        var citizen = b.getCitizen();
        var first = b.getFirstName();
        var last = b.getSurname();
        var place = b.getPlace();
        var father = b.getFather();
        var mother = b.getMother();
        return new BirthDto(b.getId(),
                citizen != null ? citizen.getId() : null, Names.of(citizen),
                b.getDate(),
                first != null ? first.getId() : null, first != null ? first.getName() : null,
                last != null ? last.getId() : null, last != null ? last.getName() : null,
                b.getGender(),
                place != null ? place.getId() : null, place != null ? place.getName() : null,
                father != null ? father.getId() : null, Names.of(father),
                mother != null ? mother.getId() : null, Names.of(mother));
    }

    @Override
    protected Birth newEntity() {
        return new Birth();
    }

    @Override
    protected void apply(BirthDto dto, Birth b) {
        b.setCitizen(reference(citizenRepository, dto.citizenId(), "Citizen"));
        b.setDate(dto.date());
        b.setFirstName(names.firstName(dto.firstNameId(), dto.firstName(), dto.gender()));
        b.setSurname(names.surname(dto.surnameId(), dto.surname()));
        b.setGender(dto.gender());
        b.setPlace(reference(placeRepository, dto.placeId(), "Place"));
        b.setFather(reference(citizenRepository, dto.fatherId(), "Father"));
        b.setMother(reference(citizenRepository, dto.motherId(), "Mother"));
    }

    @Override
    protected Specification<Birth> filter(Filters<Birth> filters) {
        return filters
                .add(filters.get("q"), q -> Names.matching(q, root -> root.join("citizen")))
                .add(filters.get("parent"), p -> Specification.anyOf(Names.matching(p, root -> root.join("father", JoinType.LEFT)),
                        Names.matching(p, root -> root.join("mother", JoinType.LEFT))))
                .add(filters.get("place"), p -> (root, query, cb) -> Filters.contains(cb, root.join("place").get("name"), p))
                .equal(filters.getInt("citizenId"), root -> root.get("citizen").get("id"))
                .equal(filters.getInt("fatherId"), root -> root.get("father").get("id"))
                .equal(filters.getInt("motherId"), root -> root.get("mother").get("id"))
                .add(filters.getInt("parentId"), id -> (root, query, cb) -> cb.or(
                        cb.equal(root.get("father").get("id"), id), cb.equal(root.get("mother").get("id"), id)))
                .equal(filters.getInt("placeId"), root -> root.get("place").get("id"))
                .build();
    }

    /**
     * A birth is in the citizen's and their parents' domiciles' constituencies, and is the citizen's own record.
     */
    @Override
    public ResourcePolicy<Birth> accessPolicy() {
        return new ResourcePolicy<>() {
            @Override
            public Specification<Birth> in(Set<Integer> constituencies) {
                return (root, query, cb) -> cb.or(
                        Domicile.citizenIn(root.get("citizen").get("id"), constituencies, query, cb),
                        Domicile.citizenIn(root.get("father").get("id"), constituencies, query, cb),
                        Domicile.citizenIn(root.get("mother").get("id"), constituencies, query, cb));
            }

            @Override
            public Specification<Birth> own(Set<Integer> citizenIds) {
                return (root, query, cb) -> root.get("citizen").get("id").in(citizenIds);
            }
        };
    }

    /**
     * The citizen may now be, or no longer be, an adult user.
     */
    @Override
    protected void saved(Birth birth) {
        if (birth.getCitizen() != null) {
            userSync.sync(birth.getCitizen().getId());
        }
    }
}
