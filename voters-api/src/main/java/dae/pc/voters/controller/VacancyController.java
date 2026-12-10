package dae.pc.voters.controller;

import dae.pc.voters.dto.VacancyDto;
import dae.pc.voters.service.VacancyService;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST controller for vacant seats, read only, see VacancyService.
 */
@RestController
@RequestMapping("/api/vacancies")
public class VacancyController extends ReadController<VacancyDto, Integer> {

    public VacancyController(VacancyService service) {
        super(service);
    }
}
