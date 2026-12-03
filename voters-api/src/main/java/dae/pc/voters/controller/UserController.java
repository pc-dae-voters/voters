package dae.pc.voters.controller;

import dae.pc.voters.dto.UserDto;
import dae.pc.voters.service.UserService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * REST controller for users, see CrudController and UserService for the list filters. PUT /api/users/{id}/context
 * changes a user's roles, with the GRANT or REVOKE role, without needing UPDATE.
 */
@RestController
@RequestMapping("/api/users")
public class UserController extends CrudController<UserDto, Integer> {

    private final UserService userService;

    @Autowired
    public UserController(UserService service) {
        super(service);
        this.userService = service;
    }

    @PutMapping("/{id}/context")
    public UserDto setContext(@PathVariable Integer id, @RequestBody Map<String, Object> context) {
        return userService.setContext(id, context);
    }
}
