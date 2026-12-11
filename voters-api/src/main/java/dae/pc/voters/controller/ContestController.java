package dae.pc.voters.controller;

import dae.pc.voters.dto.ContestDto;
import dae.pc.voters.service.ContestService;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST controller for contests, read only, see ContestService.
 */
@RestController
@RequestMapping("/api/contests")
public class ContestController extends ReadController<ContestDto, Integer> {

    public ContestController(ContestService service) {
        super(service);
    }
}
