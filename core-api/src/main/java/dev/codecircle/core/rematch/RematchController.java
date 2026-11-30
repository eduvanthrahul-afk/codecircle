package dev.codecircle.core.rematch;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
public class RematchController {

    private final RematchService rematches;

    public RematchController(RematchService rematches) {
        this.rematches = rematches;
    }

    @PostMapping("/api/rooms/{code}/rematch")
    public RematchService.Status request(@AuthenticationPrincipal Jwt jwt, @PathVariable String code) {
        return rematches.request(UUID.fromString(jwt.getSubject()), code);
    }

    @GetMapping("/api/rooms/{code}/rematch")
    public RematchService.Status status(@PathVariable String code) {
        return rematches.status(code);
    }
}
