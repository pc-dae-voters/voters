package dae.pc.voters.controller;

import dae.pc.voters.dto.CurrentUserDto;
import dae.pc.voters.dto.LoginRequest;
import dae.pc.voters.dto.PasswordChangeRequest;
import dae.pc.voters.dto.TokenDto;
import dae.pc.voters.security.AuthService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/**
 * Signing in and out. POST /api/auth/login returns a token, which the other requests send in their Authorization
 * header, "Bearer &lt;token&gt;".
 */
@RestController
@RequestMapping("/api/auth")
@CrossOrigin(origins = "*")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/login")
    public TokenDto login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request.username(), request.password(), request.expiresInHours());
    }

    /**
     * The signed in user and what they can do.
     */
    @GetMapping("/me")
    public CurrentUserDto me() {
        return authService.currentUser();
    }

    /**
     * Changes the signed in user's password, revoking their other tokens, returns a new token.
     */
    @PostMapping("/password")
    public TokenDto changePassword(@Valid @RequestBody PasswordChangeRequest request) {
        return authService.changePassword(request.currentPassword(), request.newPassword());
    }

    /**
     * Revokes all the signed in user's tokens, signing them out everywhere.
     */
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout() {
        authService.logout();
    }
}
