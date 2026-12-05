package com.seatlock.auth.api;

import com.seatlock.auth.api.dto.LoginRequest;
import com.seatlock.auth.api.dto.LogoutRequest;
import com.seatlock.auth.api.dto.RefreshRequest;
import com.seatlock.auth.api.dto.RegisterRequest;
import com.seatlock.auth.api.dto.TokenResponse;
import com.seatlock.auth.api.dto.UserResponse;
import com.seatlock.auth.api.dto.WebTokenResponse;
import com.seatlock.auth.domain.User;
import com.seatlock.auth.service.AuthService;
import com.seatlock.auth.service.InvalidRefreshTokenException;
import com.seatlock.auth.service.TokenPair;
import com.seatlock.auth.service.TokenService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.net.URI;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Registration and the token lifecycle, in two client modes on the same paths:
 * <ul>
 *   <li><b>API mode</b> (default: curl, scripts, other services): the refresh token travels in the JSON body.</li>
 *   <li><b>Web mode</b> (header {@code X-Auth-Client: web}, sent by the SPA): the refresh token travels only in an
 *       {@code HttpOnly} cookie ({@link RefreshCookies}) and is left out of the body.</li>
 * </ul>
 * Spring MVC picks the web handler when the header is present (a {@code headers} condition is more specific than
 * none), so the API-mode handlers are untouched by the browser support. The API-mode handlers never read the cookie:
 * a cross-site form, which cannot set a custom header, can therefore never use it (CSRF, see {@code SecurityConfig}).
 */
@Tag(name = "Authentication", description = "Register, log in, refresh and revoke tokens")
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final AuthService authService;
    private final TokenService tokenService;
    private final UserMapper userMapper;
    private final RefreshCookies refreshCookies;

    public AuthController(AuthService authService, TokenService tokenService, UserMapper userMapper,
            RefreshCookies refreshCookies) {
        this.authService = authService;
        this.tokenService = tokenService;
        this.userMapper = userMapper;
        this.refreshCookies = refreshCookies;
    }

    @Operation(summary = "Create a USER account")
    @ApiResponse(responseCode = "201", description = "Account created")
    @ApiResponse(responseCode = "400", description = "Invalid request body")
    @ApiResponse(responseCode = "409", description = "Email already registered")
    @PostMapping("/register")
    public ResponseEntity<UserResponse> register(@Valid @RequestBody RegisterRequest request) {
        User user = authService.register(request.name(), request.email(), request.password());
        // The new resource is the caller's own profile once they log in
        return ResponseEntity.created(URI.create("/api/v1/users/me")).body(userMapper.toResponse(user));
    }

    @Operation(summary = "Log in", description = "Returns an access token (15 min) and a refresh token (7 days).")
    @ApiResponse(responseCode = "200", description = "Logged in")
    @ApiResponse(responseCode = "401", description = "Invalid email or password")
    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest request) {
        return TokenResponse.from(authService.login(request.email(), request.password()));
    }

    @Operation(summary = "Exchange a refresh token for a new token pair",
            description = "Refresh tokens rotate: each one can be used once. Reusing an old one revokes the session.")
    @ApiResponse(responseCode = "200", description = "New token pair")
    @ApiResponse(responseCode = "401", description = "Refresh token invalid, expired or already used")
    @PostMapping("/refresh")
    public TokenResponse refresh(@Valid @RequestBody RefreshRequest request) {
        return TokenResponse.from(tokenService.rotate(request.refreshToken()));
    }

    @Operation(summary = "Log out", description = "Revokes the session's refresh tokens. Always 204 (idempotent). "
            + "Already-issued access tokens stay valid until they expire (at most 15 minutes).")
    @ApiResponse(responseCode = "204", description = "Logged out")
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@Valid @RequestBody LogoutRequest request) {
        tokenService.revoke(request.refreshToken());
    }

    // ---- Web mode (X-Auth-Client: web): the refresh token lives in an HttpOnly cookie, never in the body ----------

    @Operation(summary = "Log in (browser)", description = "Web mode: the refresh token is set as an HttpOnly cookie "
            + "and left out of the body.")
    @ApiResponse(responseCode = "200", description = "Logged in; Set-Cookie carries the refresh token")
    @ApiResponse(responseCode = "401", description = "Invalid email or password")
    @Parameter(name = RefreshCookies.CLIENT_HEADER, in = ParameterIn.HEADER, required = true,
            description = "`web` selects browser mode")
    @PostMapping(path = "/login", headers = RefreshCookies.WEB_MODE)
    public ResponseEntity<WebTokenResponse> webLogin(@Valid @RequestBody LoginRequest request) {
        return withCookie(authService.login(request.email(), request.password()));
    }

    @Operation(summary = "Refresh (browser)", description = "Web mode: reads the refresh token from the cookie, "
            + "rotates it and sets the new one as a cookie. A failed refresh leaves the cookie alone: a late 401 must "
            + "never overwrite the newer cookie a concurrent, successful refresh has just set.")
    @ApiResponse(responseCode = "200", description = "New access token; Set-Cookie carries the new refresh token")
    @ApiResponse(responseCode = "401", description = "No refresh cookie, or it is invalid, expired or already used")
    @Parameter(name = RefreshCookies.CLIENT_HEADER, in = ParameterIn.HEADER, required = true,
            description = "`web` selects browser mode")
    @PostMapping(path = "/refresh", headers = RefreshCookies.WEB_MODE)
    public ResponseEntity<WebTokenResponse> webRefresh(
            @CookieValue(name = RefreshCookies.NAME, required = false) String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new InvalidRefreshTokenException("no refresh cookie");
        }
        return withCookie(tokenService.rotate(refreshToken));
    }

    @Operation(summary = "Log out (browser)", description = "Web mode: revokes the session of the refresh cookie (if "
            + "any) and deletes the cookie. Always 204.")
    @ApiResponse(responseCode = "204", description = "Logged out; Set-Cookie deletes the refresh cookie")
    @Parameter(name = RefreshCookies.CLIENT_HEADER, in = ParameterIn.HEADER, required = true,
            description = "`web` selects browser mode")
    @PostMapping(path = "/logout", headers = RefreshCookies.WEB_MODE)
    public ResponseEntity<Void> webLogout(
            @CookieValue(name = RefreshCookies.NAME, required = false) String refreshToken) {
        if (refreshToken != null && !refreshToken.isBlank()) {
            tokenService.revoke(refreshToken);
        }
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, refreshCookies.clear()).build();
    }

    private ResponseEntity<WebTokenResponse> withCookie(TokenPair pair) {
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, refreshCookies.issue(pair.refreshToken()))
                .body(WebTokenResponse.from(pair));
    }
}
