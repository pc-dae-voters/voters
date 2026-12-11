package dae.pc.voters.controller;

import dae.pc.voters.dto.BallotDto;
import dae.pc.voters.dto.VoteRequest;
import dae.pc.voters.security.AccessControl;
import dae.pc.voters.service.BallotService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/**
 * The signed in citizen's ballot, see BallotService.
 * <ul>
 *   <li>GET /api/ballot - the open, or next, contest in their constituency, its candidates and whether they've voted</li>
 *   <li>POST /api/ballot {contestId, candidateId} - vote, 201, 403 if they can't vote in the contest, 409 if they've
 *   voted already or the polls aren't open</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/ballot")
@CrossOrigin(origins = "*")
public class BallotController {

    private final BallotService service;

    public BallotController(BallotService service) {
        this.service = service;
    }

    @GetMapping
    public BallotDto ballot() {
        return service.ballot(AccessControl.requireUser());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public BallotDto vote(@Valid @RequestBody VoteRequest request) {
        return service.vote(AccessControl.requireUser(), request.contestId(), request.candidateId());
    }
}
