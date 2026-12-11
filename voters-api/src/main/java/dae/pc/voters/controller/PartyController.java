package dae.pc.voters.controller;

import dae.pc.voters.dto.PartyDto;
import dae.pc.voters.service.PartyService;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST controller for political parties, see CrudController and PartyService.
 */
@RestController
@RequestMapping("/api/parties")
public class PartyController extends CrudController<PartyDto, String> {

    public PartyController(PartyService service) {
        super(service);
    }
}
