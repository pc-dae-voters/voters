package dae.pc.voters.service;

import dae.pc.voters.dto.PlaceDto;
import dae.pc.voters.entity.Address;
import dae.pc.voters.entity.Place;
import dae.pc.voters.repository.CountryRepository;
import dae.pc.voters.repository.PlaceRepository;
import dae.pc.voters.security.ResourcePolicy;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

import java.util.Set;

/**
 * Service for places. List filters: q, part of the name, country, part of the country's name, and countryId.
 */
@Service
public class PlaceService extends CrudService<Place, PlaceDto, Integer> {

    private final CountryRepository countryRepository;

    @Autowired
    public PlaceService(PlaceRepository repository, CountryRepository countryRepository) {
        super(repository, "Place", "places");
        this.countryRepository = countryRepository;
    }

    @Override
    protected PlaceDto toDto(Place place) {
        var country = place.getCountry();
        return new PlaceDto(place.getId(), place.getName(),
                country != null ? country.getId() : null, country != null ? country.getName() : null);
    }

    @Override
    protected Place newEntity() {
        return new Place();
    }

    @Override
    protected void apply(PlaceDto dto, Place place) {
        place.setName(dto.name());
        place.setCountry(reference(countryRepository, dto.countryId(), "Country"));
    }

    @Override
    protected Specification<Place> filter(Filters<Place> filters) {
        return filters
                .add(filters.get("q"), q -> (root, query, cb) -> Filters.contains(cb, root.get("name"), q))
                .add(filters.get("country"), c -> (root, query, cb) -> Filters.contains(cb, root.join("country").get("name"), c))
                .equal(filters.getInt("countryId"), root -> root.get("country").get("id"))
                .build();
    }

    /**
     * A place is in the constituencies of its addresses.
     */
    @Override
    public ResourcePolicy<Place> accessPolicy() {
        return constituencies -> (root, query, cb) -> {
            Subquery<Integer> places = query.subquery(Integer.class);
            Root<Address> a = places.from(Address.class);
            places.select(a.get("place").get("id"))
                    .where(cb.isNotNull(a.get("place")), Domicile.addressIn(a, constituencies, places, cb));
            return root.get("id").in(places);
        };
    }
}
