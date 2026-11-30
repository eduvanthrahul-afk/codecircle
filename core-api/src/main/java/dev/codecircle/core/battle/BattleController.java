package dev.codecircle.core.battle;

import dev.codecircle.core.battle.BattleEvents.VerdictDetected;
import dev.codecircle.core.codeforces.link.CfAccountRepository;
import dev.codecircle.core.events.KafkaEvents;
import dev.codecircle.core.events.Topics;
import dev.codecircle.core.room.RoomEvents;
import dev.codecircle.core.room.RoomMemberRepository;
import dev.codecircle.core.room.RoomProblems;
import dev.codecircle.core.room.RoomRepository;
import dev.codecircle.core.room.RoomService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.util.List;
import java.util.UUID;

@RestController
public class BattleController {

    private final BattleService battles;

    public BattleController(BattleService battles) {
        this.battles = battles;
    }

    @GetMapping("/api/rooms/{code}/submissions")
    public List<BattleService.SubmissionView> submissions(@AuthenticationPrincipal Jwt jwt, @PathVariable String code) {
        return battles.submissions(code, UUID.fromString(jwt.getSubject()));
    }

    /** Consumes verdicts from the poller. */
    @Component
    static class VerdictConsumer {
        private final BattleService battles;
        private final KafkaEvents events;

        VerdictConsumer(BattleService battles, KafkaEvents events) {
            this.battles = battles;
            this.events = events;
        }

        @KafkaListener(topics = Topics.CF_VERDICT_DETECTED, groupId = "core-api-battles")
        void on(String payload) {
            battles.onVerdict(events.read(payload, VerdictDetected.class));
        }
    }

    /** Ends battles that ran out of time. */
    @Component
    static class Timeouts {
        private static final Logger log = LoggerFactory.getLogger(Timeouts.class);
        private final BattleService battles;

        Timeouts(BattleService battles) {
            this.battles = battles;
        }

        @Scheduled(fixedDelayString = "PT10S")
        void run() {
            int n = battles.finishExpired();
            if (n > 0) {
                log.info("Finished {} battles that ran out of time", n);
            }
        }
    }

    @Configuration
    static class Wiring {
        @Bean
        BattleService battleService(RoomRepository rooms, RoomMemberRepository members,
                                    RoomSubmissionRepository submissions, RoomProblems problems,
                                    CfAccountRepository cfAccounts, RoomService roomService, RoomEvents roomEvents,
                                    CfWatchStore watches, KafkaEvents kafka, PlatformTransactionManager txManager) {
            return new BattleService(rooms, members, submissions, problems, cfAccounts, roomService, roomEvents,
                    watches, kafka, new TransactionTemplate(txManager), Clock.systemUTC());
        }
    }
}
