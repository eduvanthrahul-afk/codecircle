package dev.codecircle.core.codeforces;

import dev.codecircle.core.codeforces.CfModels.CfSubmission;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class CodeforcesClientTest {

    private static final String BASE = "https://cf.test/api";

    private MockRestServiceServer server;
    private CodeforcesClient client;
    private final AtomicInteger permits = new AtomicInteger();

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new CodeforcesClient(builder, BASE, permits::incrementAndGet);
    }

    @Test
    void parsesUserInfo() {
        server.expect(requestTo(BASE + "/user.info?handles=tourist"))
                .andRespond(withSuccess("""
                        {"status":"OK","result":[{"handle":"tourist","rating":3408,"maxRating":4009,
                          "rank":"legendary grandmaster","country":"Belarus"}]}""", MediaType.APPLICATION_JSON));

        var user = client.userInfo("tourist").orElseThrow();

        assertThat(user.handle()).isEqualTo("tourist");
        assertThat(user.rating()).isEqualTo(3408);
        assertThat(permits).hasValue(1);
    }

    @Test
    void unknownHandleIsEmptyNotAnError() {
        server.expect(requestTo(BASE + "/user.info?handles=nobody_zz"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON).body("""
                        {"status":"FAILED","comment":"handles: User with handle nobody_zz not found"}"""));

        assertThat(client.userInfo("nobody_zz")).isEmpty();
    }

    @Test
    void parsesSubmissionsAndMatchesAuthor() {
        server.expect(requestTo(BASE + "/user.status?handle=rahul&from=1&count=10"))
                .andRespond(withSuccess("""
                        {"status":"OK","result":[{"id":1,"contestId":4,"creationTimeSeconds":1795843205,
                          "problem":{"contestId":4,"index":"A","name":"Watermelon","type":"PROGRAMMING","rating":800,"tags":["math"]},
                          "author":{"contestId":4,"members":[{"handle":"Rahul"}],"participantType":"PRACTICE"},
                          "programmingLanguage":"Java 21","verdict":"COMPILATION_ERROR","passedTestCount":0}]}""",
                        MediaType.APPLICATION_JSON));

        List<CfSubmission> subs = client.userStatus("rahul", 10);

        assertThat(subs).singleElement().satisfies(s -> {
            assertThat(s.verdict()).isEqualTo("COMPILATION_ERROR");
            assertThat(s.problem().key()).isEqualTo("4A");
            assertThat(s.isBy("rahul")).isTrue();
            assertThat(s.isBy("someone_else")).isFalse();
        });
    }

    @Test
    void failedStatusBecomesException() {
        server.expect(requestTo(BASE + "/problemset.recentStatus?count=1000"))
                .andRespond(withSuccess("""
                        {"status":"FAILED","comment":"Call limit exceeded"}""", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.recentStatus(1000))
                .isInstanceOf(CodeforcesException.class)
                .hasMessageContaining("Call limit exceeded");
    }

    @Test
    void serverErrorBecomesException() {
        server.expect(requestTo(BASE + "/problemset.problems"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        assertThatThrownBy(() -> client.problemset()).isInstanceOf(CodeforcesException.class);
    }
}
