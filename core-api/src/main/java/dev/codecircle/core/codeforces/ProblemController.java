package dev.codecircle.core.codeforces;

import dev.codecircle.core.common.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

@RestController
public class ProblemController {

    private static final Pattern INDEX = Pattern.compile("^[A-Z][0-9]?$");

    private final CfSamples samples;

    public ProblemController(CfSamples samples) {
        this.samples = samples;
    }

    public record SamplesResponse(List<CfSamples.Sample> samples) {}

    @GetMapping("/api/problems/{contestId}/{index}/samples")
    public SamplesResponse samples(@PathVariable int contestId, @PathVariable String index) {
        String idx = index.toUpperCase(Locale.ROOT);
        if (contestId <= 0 || contestId >= 100_000 || !INDEX.matcher(idx).matches()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_problem", "Not a Codeforces problem id");
        }
        try {
            return new SamplesResponse(samples.get(contestId, idx));
        } catch (CodeforcesException e) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "samples_unavailable",
                    "Couldn't load the samples from Codeforces. Paste them in by hand, or try again later.");
        }
    }
}
