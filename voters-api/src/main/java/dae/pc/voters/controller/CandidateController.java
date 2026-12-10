package dae.pc.voters.controller;

import dae.pc.voters.dto.CandidateDto;
import dae.pc.voters.service.CandidateService;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST controller for candidates, see CrudController and CandidateService.
 */
@RestController
@RequestMapping("/api/candidates")
public class CandidateController extends CrudController<CandidateDto, Integer> {

    public CandidateController(CandidateService service) {
        super(service);
    }
}
