package dae.pc.voters.service;

import dae.pc.voters.dto.PartyDto;
import dae.pc.voters.entity.Party;
import dae.pc.voters.repository.PartyRepository;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;

/**
 * Service for political parties, identified by their code, e.g. LAB. List filters: q, part of the name or code.
 */
@Service
public class PartyService extends CrudService<Party, PartyDto, String> {

    public PartyService(PartyRepository repository) {
        super(repository, "Party", "parties");
    }

    @Override
    protected PartyDto toDto(Party p) {
        return new PartyDto(p.getCode(), p.getName(), p.getColour(), p.getAbstains());
    }

    @Override
    protected Party newEntity() {
        return new Party();
    }

    @Override
    protected void apply(PartyDto dto, Party p) {
        String code = dto.code().trim().toUpperCase();
        if (p.getCode() == null) {
            if (repository.existsById(code)) {
                throw new ConflictException("Party " + code + " already exists");
            }
            p.setCode(code);
        } else if (!p.getCode().equals(code)) {
            throw new BadRequestException("A party's code can't be changed");
        }
        p.setName(dto.name().trim());
        p.setColour(dto.colour().toUpperCase());
        p.setAbstains(Boolean.TRUE.equals(dto.abstains()));
    }

    @Override
    protected Specification<Party> filter(Filters<Party> filters) {
        return filters.add(filters.get("q"), q -> (root, query, cb) -> cb.or(
                Filters.contains(cb, root.get("name"), q), Filters.contains(cb, root.get("code"), q))).build();
    }

    @Override
    protected Sort defaultSort() {
        return Sort.by("name");
    }

    @Override
    public String idOf(PartyDto dto) {
        return dto.code();
    }

    @Override
    public void delete(String code) {
        if (code.equals("INVALID") || code.equals("IND") || code.equals("SPK")) {
            throw new BadRequestException("The " + code + " party is needed by every election");
        }
        super.delete(code);
    }
}
