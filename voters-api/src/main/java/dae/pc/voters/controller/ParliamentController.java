package dae.pc.voters.controller;

import dae.pc.voters.dto.HistoryPointDto;
import dae.pc.voters.dto.ParliamentDto;
import dae.pc.voters.security.AccessControl;
import dae.pc.voters.security.Operation;
import dae.pc.voters.service.ParliamentService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

/**
 * The House of Commons, see docs/spec/elections.md section 11.2, for users who can read the parliament resource, every
 * signed in user through the reference scope.
 * <ul>
 *   <li>GET /api/parliament?date=&amp;compareTo= - the parliament on the date, today by default, with the change since
 *   the compareTo election, by default the latest general election</li>
 *   <li>GET /api/parliament/history?from=&amp;to= - the seats by party at each declaration and vacancy</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/parliament")
@CrossOrigin(origins = "*")
public class ParliamentController {

    private final ParliamentService service;
    private final AccessControl accessControl;

    public ParliamentController(ParliamentService service, AccessControl accessControl) {
        this.service = service;
        this.accessControl = accessControl;
    }

    @GetMapping
    public ParliamentDto parliament(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
                                    @RequestParam(required = false) Integer compareTo) {
        requireRead();
        return service.parliament(date, compareTo);
    }

    @GetMapping("/history")
    public List<HistoryPointDto> history(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        requireRead();
        return service.history(from, to);
    }

    private void requireRead() {
        if (accessControl.access(AccessControl.requireUser(), "parliament", Operation.READ).isNone()) {
            throw new AccessDeniedException("You don't have access to read the parliament");
        }
    }
}
