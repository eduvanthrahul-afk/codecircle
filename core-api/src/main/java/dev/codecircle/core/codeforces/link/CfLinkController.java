package dev.codecircle.core.codeforces.link;

import dev.codecircle.core.codeforces.CodeforcesClient;
import dev.codecircle.core.common.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@RestController
@RequestMapping("/api/codeforces")
public class CfLinkController {

    private final CfLinkService links;
    private final CfAccountRepository accounts;

    public CfLinkController(CfLinkService links, CfAccountRepository accounts) {
        this.links = links;
        this.accounts = accounts;
    }

    public record StartRequest(@NotBlank String handle) {}

    public record AccountResponse(String handle, Integer cfRating, Instant verifiedAt) {
        static AccountResponse of(CfAccount a) {
            return new AccountResponse(a.getHandle(), a.getCfRating(), a.getVerifiedAt());
        }
    }

    @PostMapping("/link")
    public CfLinkService.Challenge start(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody StartRequest req) {
        return links.start(userId(jwt), req.handle());
    }

    @PostMapping("/link/confirm")
    public AccountResponse confirm(@AuthenticationPrincipal Jwt jwt) {
        return AccountResponse.of(links.confirm(userId(jwt)));
    }

    @GetMapping("/account")
    public AccountResponse account(@AuthenticationPrincipal Jwt jwt) {
        return accounts.findById(userId(jwt)).map(AccountResponse::of)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "not_linked", "No Codeforces handle linked"));
    }

    @DeleteMapping("/account")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unlink(@AuthenticationPrincipal Jwt jwt) {
        links.unlink(userId(jwt));
    }

    private static UUID userId(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }

    @Configuration
    static class Wiring {
        @Bean
        CfLinkService cfLinkService(CodeforcesClient codeforces, CfAccountRepository accounts,
                                    PendingVerificationStore pending) {
            return new CfLinkService(codeforces, accounts, pending, Clock.systemUTC());
        }
    }
}
