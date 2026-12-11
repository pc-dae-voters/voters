package dae.pc.voters.controller;

import dae.pc.voters.dto.ElectionDto;
import dae.pc.voters.service.ElectionService;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST controller for elections, see CrudController and ElectionService. A by-election is created with its constituencyId.
 */
@RestController
@RequestMapping("/api/elections")
public class ElectionController extends CrudController<ElectionDto, Integer> {

    public ElectionController(ElectionService service) {
        super(service);
    }
}
