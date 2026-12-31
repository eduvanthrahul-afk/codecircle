package dev.codecircle.core;

import dev.codecircle.core.auth.LoginLimiter;
import dev.codecircle.core.codeforces.link.CfAccount;
import dev.codecircle.core.codeforces.link.CfAccountRepository;
import dev.codecircle.core.common.ApiException;
import dev.codecircle.core.room.MemberRow;
import dev.codecircle.core.room.Room;
import dev.codecircle.core.room.RoomMember;
import dev.codecircle.core.room.RoomMemberRepository;
import dev.codecircle.core.room.RoomRepository;
import dev.codecircle.core.run.RunQueue;
import dev.codecircle.core.user.User;
import dev.codecircle.core.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Login limits, the run queue count and the room member query, against real Redis and Postgres. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class LimitsAndQueueTest {

    @Autowired StringRedisTemplate redis;
    @Autowired LoginLimiter limiter;
    @Autowired UserRepository users;
    @Autowired CfAccountRepository cfAccounts;
    @Autowired RoomRepository rooms;
    @Autowired RoomMemberRepository members;

    private static String unique() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private void guess(String account, String ip, int times) {
        for (int i = 0; i < times; i++) {
            limiter.check(account, ip);
            limiter.failed(account, ip);
        }
    }

    private void assertBlocked(String account, String ip) {
        assertThatThrownBy(() -> limiter.check(account, ip))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.getCode()).isEqualTo("too_many_attempts"));
    }

    @Test
    void blocksGuessingFromOneAddressWithoutLockingOutTheOwner() {
        String account = unique(), attacker = unique(), owner = unique();
        guess(account, attacker, LoginLimiter.PER_ACCOUNT_AND_IP);
        assertBlocked(account, attacker);
        limiter.check(account, owner);
    }

    @Test
    void aCorrectPasswordStartsTheCountOver() {
        String account = unique(), ip = unique();
        guess(account, ip, LoginLimiter.PER_ACCOUNT_AND_IP - 1);
        limiter.check(account, ip);
        limiter.succeeded(account, ip);
        guess(account, ip, LoginLimiter.PER_ACCOUNT_AND_IP);
        assertBlocked(account, ip);
    }

    @Test
    void blocksOneAddressTryingManyAccountsAndManyAddressesTryingOne() {
        String ip = unique(), account = unique();
        for (int i = 0; i < LoginLimiter.PER_IP; i++) guess(unique(), ip, 1);
        assertBlocked(unique(), ip);
        for (int i = 0; i < LoginLimiter.PER_ACCOUNT; i++) guess(account, unique(), 1);
        assertBlocked(account, unique());
    }

    @Test
    void queueCountsUnfinishedRunsAndForgetsLostOnes() {
        redis.delete("runs:unfinished");
        Clock now = Clock.systemUTC();
        new RunQueue(redis, Clock.offset(now, Duration.ofMinutes(-11))).add(UUID.randomUUID()); // its result never came

        RunQueue first = new RunQueue(redis, Clock.offset(now, Duration.ofSeconds(-2)));
        RunQueue second = new RunQueue(redis, Clock.offset(now, Duration.ofSeconds(-1)));
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        assertThat(first.add(a)).isZero();
        assertThat(second.add(b)).isEqualTo(1);
        second.remove(a);
        assertThat(second.ahead(b)).isZero();
        assertThat(second.ahead(a)).isZero();
        second.remove(b);
    }

    @Test
    void memberRowsCarryNamesAndOptionalHandlesInJoinOrder() {
        Instant t = Instant.parse("2026-12-01T10:00:00Z");
        User a = users.saveAndFlush(new User("ma" + unique(), unique() + "@x.dev", "hash"));
        User b = users.saveAndFlush(new User("mb" + unique(), unique() + "@x.dev", "hash"));
        String handle = "cf" + unique();
        cfAccounts.saveAndFlush(new CfAccount(b.getId(), handle, 1500, t));
        Room room = rooms.saveAndFlush(Room.study(unique().substring(0, 6).toUpperCase(), a.getId(), t));
        members.save(new RoomMember(room.getId(), b.getId(), t.plusSeconds(5)));
        members.saveAndFlush(new RoomMember(room.getId(), a.getId(), t));

        assertThat(members.findRows(room.getId())).containsExactly(
                new MemberRow(a.getId(), a.getUsername(), null), new MemberRow(b.getId(), b.getUsername(), handle));
    }
}
