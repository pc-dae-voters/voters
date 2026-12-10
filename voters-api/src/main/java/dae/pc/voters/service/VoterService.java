package dae.pc.voters.service;

import dae.pc.voters.config.SimClock;
import dae.pc.voters.dto.VoterDto;
import dae.pc.voters.entity.Voter;
import dae.pc.voters.repository.AddressRepository;
import dae.pc.voters.repository.CitizenRepository;
import dae.pc.voters.repository.VoterRepository;
import dae.pc.voters.security.AccessChecked;
import dae.pc.voters.security.Operation;
import dae.pc.voters.security.ResourcePolicy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Set;

/**
 * Service for voter registrations. List filters: q, words in the voter's name, citizenId, addressId, postcode, the
 * start of the postcode, placeId, place, part of the place's name, constituencyId, constituency, part of the
 * constituency's name, and openRegister, true or false.
 */
@Service
public class VoterService extends CrudService<Voter, VoterDto, Long> {

    private final VoterRepository voterRepository;
    private final CitizenRepository citizenRepository;
    private final AddressRepository addressRepository;
    private final AddressService addressService;
    private final SimClock clock;

    @Autowired
    public VoterService(VoterRepository repository, CitizenRepository citizenRepository,
                        AddressRepository addressRepository, AddressService addressService, SimClock clock) {
        super(repository, "Voter", "voters");
        this.clock = clock;
        this.voterRepository = repository;
        this.citizenRepository = citizenRepository;
        this.addressRepository = addressRepository;
        this.addressService = addressService;
    }

    @Override
    protected VoterDto toDto(Voter v) {
        var citizen = v.getCitizen();
        var address = v.getAddress();
        var place = address != null ? address.getPlace() : null;
        var constituency = address != null ? addressService.constituencyOf(address) : null;
        return new VoterDto(v.getId(),
                citizen != null ? citizen.getId() : null, Names.of(citizen),
                address != null ? address.getId() : null,
                address != null ? address.getAddress() : null,
                address != null ? address.getPostcode() : null,
                place != null ? place.getName() : null,
                constituency != null ? constituency.getId() : null,
                constituency != null ? constituency.getName() : null,
                v.getOpenRegister(), v.getRegistrationDate());
    }

    @Override
    protected Voter newEntity() {
        return new Voter();
    }

    @Override
    protected void apply(VoterDto dto, Voter v) {
        var citizen = reference(citizenRepository, dto.citizenId(), "Citizen");
        voterRepository.findByCitizenId(citizen.getId())
                .filter(other -> !other.getId().equals(v.getId()))
                .ifPresent(other -> {
                    throw new BadRequestException("Citizen " + citizen.getId() + " is already registered, voter " + other.getId());
                });
        v.setCitizen(citizen);
        v.setAddress(reference(addressRepository, dto.addressId(), "Address"));
        v.setOpenRegister(dto.openRegister() != null ? dto.openRegister() : Boolean.FALSE);
        v.setRegistrationDate(dto.registrationDate() != null ? dto.registrationDate() : clock.today());
    }

    @Override
    protected Specification<Voter> filter(Filters<Voter> filters) {
        return filters
                .add(filters.get("q"), q -> Names.matching(q, root -> root.join("citizen")))
                .equal(filters.getInt("citizenId"), root -> root.get("citizen").get("id"))
                .equal(filters.getInt("addressId"), root -> root.get("address").get("id"))
                .add(filters.get("postcode"), p -> (root, query, cb) ->
                        Filters.startsWith(cb, root.get("address").get("postcode"), Filters.normalisePostcode(p)))
                .equal(filters.getInt("placeId"), root -> root.get("address").get("place").get("id"))
                .add(filters.get("place"), p -> (root, query, cb) ->
                        Filters.contains(cb, root.join("address").join("place").get("name"), p))
                .add(filters.getInt("constituencyId"), id -> addressService.inConstituency(id, root -> root.join("address")))
                .add(filters.get("constituency"), name -> addressService.inConstituencyNamed(name, root -> root.get("address")))
                .equal(filters.getBoolean("openRegister"), root -> root.get("openRegister"))
                .build();
    }

    @Transactional(readOnly = true)
    @AccessChecked(operation = Operation.READ, byResult = true)
    public VoterDto getByCitizen(Integer citizenId) {
        return voterRepository.findByCitizenId(citizenId).map(this::toDto)
                .orElseThrow(() -> new NotFoundException("Voter for citizen", citizenId));
    }

    @AccessChecked(operation = Operation.UPDATE)
    public VoterDto setOpenRegister(Long id, boolean openRegister) {
        Voter voter = find(id);
        voter.setOpenRegister(openRegister);
        return toDto(repository.saveAndFlush(voter));
    }

    /**
     * A voter registration is in its address's constituency, and is its citizen's own record. Candidates' are public.
     */
    @Override
    public ResourcePolicy<Voter> accessPolicy() {
        return new ResourcePolicy<>() {
            @Override
            public Specification<Voter> in(Set<Integer> constituencies) {
                return (root, query, cb) -> Domicile.addressIn(root.get("address"), constituencies, query, cb);
            }

            @Override
            public Specification<Voter> own(Set<Integer> citizenIds) {
                return (root, query, cb) -> root.get("citizen").get("id").in(citizenIds);
            }

            /** Candidates' voter registrations are public (D11). */
            @Override
            public Specification<Voter> publicRecords() {
                return (root, query, cb) -> {
                    var sub = query.subquery(Integer.class);
                    var candidate = sub.from(dae.pc.voters.entity.Candidate.class);
                    sub.select(candidate.get("id")).where(cb.equal(candidate.get("citizen"), root.get("citizen")));
                    return cb.exists(sub);
                };
            }
        };
    }
}
