# CodeCircle Architecture

Target: **1,000 concurrent users** (connected over WebSockets at the same time),
with headroom to grow by adding instances rather than rewriting.

## Components

```
                         ┌───────────────── Nginx (TLS, LB, WS upgrade) ─────────────────┐
                         ▼                          ▼                                    ▼
                    [frontend]            [core-api × N] (stateless)            [collab-server × 1..N]
                                           │   ▲      ▲  │                       Yjs CRDT sync
                                           │   │      │  └── Redis Pub/Sub ◄──┐  (editor + whiteboard)
                                           │   │      │      room:{id} fanout │
                                  produce  ▼   │consume                       │
                                   ┌──────────────────┐                      │
                                   │      Kafka       │                      │
                                   └──┬────────────┬──┘                      │
                                      ▼            ▼                         │
                             [judge-worker × N] [cf-poller × 1 (leader)]     │
                                      │            │                         │
                             Docker sandbox     Codeforces API ── cached in Redis
                              per code run
                   PostgreSQL ◄── users, rooms, matches, ratings, sessions
```

| Component | Responsibility | How it scales |
|---|---|---|
| **core-api** | Auth (JWT), rooms, matchmaking, ratings, leaderboards, battle WebSockets | Stateless; add instances behind Nginx |
| **judge-worker** | Runs code in throwaway Docker containers | Kafka consumer group; add workers |
| **cf-poller** | Detects Codeforces verdicts for players in live matches | Single leader (the external API limit is the bottleneck) |
| **collab-server** | Yjs sync for the shared editor and whiteboard | Rooms are sharded by room id |
| **PostgreSQL** | Durable data | One primary is plenty at this scale |
| **Redis** | Matchmaking queue, leaderboards, room state, cache, rate limits, pub/sub | One instance is plenty at this scale |
| **Kafka** | Async jobs and domain events | Partitions = max parallel consumers |

## Design decisions for 1k users

### 1. Stateless API with no sticky sessions
- JWT auth, so any instance can serve any request.
- **WebSocket fanout through Redis Pub/Sub.** A user connected to instance A must
  see events produced on instance B. Every instance subscribes to `room:{id}`
  channels for the rooms its sockets are in. Publishing an event means one
  `PUBLISH`, and each instance forwards it to its local sockets.
- Java 21 **virtual threads** (`spring.threads.virtual.enabled=true`), so blocking
  I/O (JDBC, Redis) doesn't exhaust a thread pool under load.

### 2. Kafka for work that is slow, bursty, or must not be lost
| Topic | Key | Partitions | Producer → Consumer |
|---|---|---|---|
| `code.run.requested` | roomId | 6 | core-api → judge-worker |
| `code.run.completed` | roomId | 6 | judge-worker → core-api |
| `cf.watch.requested` | matchId | 3 | core-api → cf-poller |
| `cf.verdict.detected` | matchId | 3 | cf-poller → core-api |
| `match.finished` | matchId | 3 | core-api → rating consumer |
| `*.dlq` | same | 1 | failed after retries |

- Keyed by room/match, so events for one room stay **in order**.
- Consumers are **idempotent** (they dedupe on event id), since Kafka is at-least-once.
- Retries with exponential backoff, then a dead-letter topic.
- **Backpressure:** if 300 people press Run at once, jobs wait in Kafka and workers
  drain them at a safe rate. The API never blocks on code execution.

### 3. The Codeforces rate limit is the real bottleneck
Codeforces allows about **1 API call every 2 seconds**. Polling `user.status` once
per player would take 200 s per cycle for 100 players in matches, which is far too slow.

Solution:
- **Primary:** poll `problemset.recentStatus?count=1000` (submissions across the
  whole site) **once every 2 s** and filter by the handles in live matches. A single
  call covers every player.
- **Fallback:** if a watched player's submission might have scrolled out of that
  window, a per-handle `user.status?count=10` check runs through a **global Redis token bucket**.
- The problem set is cached in Redis and refreshed daily.
- Only one poller instance is active at a time (Redis lock with TTL), so two
  pollers can never double the request rate.

### 4. Judge sandbox
Each run gets a throwaway container:
`--network none --memory 256m --cpus 1 --pids-limit 64 --read-only --user 65534:65534 --cap-drop ALL --security-opt no-new-privileges`,
with a tmpfs `/tmp` and a hard wall-clock kill.
Each worker runs at most `JUDGE_CONCURRENCY` containers (default 2), and Compose starts `JUDGE_WORKERS` workers (default 3).
Measured: 3 workers × 2 slots finished a mixed burst of 60 runs in about 15 s, so about 4 runs/s.
Users are limited to 10 runs/min.

### 5. Capacity estimate (1k concurrent users)
| Resource | Estimate |
|---|---|
| WebSocket connections | 1,000 ≈ under 100 MB heap; one instance can handle it, two give redundancy |
| Room event rate | about 2–5 msg/s per active room, a few hundred msg/s in total |
| Postgres | HikariCP pool of 20 per instance; hot reads served from Redis |
| Redis | well under 5k ops/s |
| Deployment | one 4 vCPU / 16–24 GB VM running Docker Compose |

These were estimates. [LOAD_TEST.md](LOAD_TEST.md) has measurements with 2,000 simulated users: the
heap estimate was too low, and `core-api` now gets 2 GB.

### 6. Observability
Spring Actuator + Micrometer → Prometheus → Grafana: request latency, WebSocket
sessions, Kafka consumer lag, judge queue depth, Codeforces API calls/min.

## Battle flow (implemented)

```
POST /api/rooms/{code}/start
  └─ RoomService: pick an unsolved problem, row-lock the room, RUNNING
       ├─ Redis PUBLISH room:{code}  "started"  ──► every instance ──► sockets in the room
       └─ Kafka cf.watch.requested ──► CfWatchRegistrar ──► Redis hash cf:watch

CfVerdictPoller (leader only, every 3 s)
  └─ problemset.recentStatus(1000) ∩ cf:watch ──► Kafka cf.verdict.detected

BattleService (consumer group core-api-battles)
  └─ row-lock room, insert room_submissions (PK = CF submission id, so redelivery is a no-op)
       ├─ Redis PUBLISH room:{code}  "verdict"
       └─ first OK inside the clock ─► FINISHED, winner set
            ├─ Redis PUBLISH room:{code}  "finished"
            ├─ Kafka match.finished  (ratings consumer, next)
            └─ remove watches

Timeouts (every instance, every 10 s): RUNNING rooms past ends_at + 45 s grace ─► FINISHED, no winner
```

WebSocket: `GET /ws/rooms/{code}?token=<jwt>`. The server sends a `snapshot`, then one
JSON event per change: `{"type": "...", "room": {...}, "detail": {...}}`. Clients may
send `ping` and get `pong`. An instance subscribes to `room:{code}` only while it has a
socket in that room. Each socket has a bounded send buffer (256 KB / 5 s); a client that
can't keep up is disconnected so it can't slow the rest of the room.

## Study rooms (implemented)

```
browser ── y-websocket ──► collab-server (Node) ── GET /api/rooms/{code} ──► core-api   (auth + membership, on connect)
   │                          │   ▲
   │                          │   └── Redis SUBSCRIBE room:{code}   (lock changes, members leaving, room closed)
   │                          └────── Redis SET collab:doc:{code}/{code|board}   (state, debounced 2 s, 7-day TTL)
   └── REST + /ws/rooms/{code} ──► core-api   (create, join, leave, lock)
```

- Two Yjs documents per room: `{code}/code` (Y.Text + language) and `{code}/board`
  (Y.Array of strokes). They are separate so the whiteboard can be locked without
  locking the editor.
- **Teaching lock is enforced on the server.** While locked, the collab server drops
  every sync write from non-hosts on the board document; reads (sync step 1) still work.
- Strokes are only committed on pointer-up. The stroke in progress and each pointer
  travel through Yjs awareness (not the document), so others see drawing live and the
  document only holds finished strokes.
- The client turns off y-websocket's BroadcastChannel sync, so tabs in the same browser
  can't sync past the server (and past the lock).

### Run button (implemented)

```
POST /api/rooms/{code}/runs  ─► core-api: member of a study room? ≤64 KB? ≤10 runs/min/user (Redis)?
                                  └─ Kafka code.run.requested (key = room) ──► judge-worker × N (group "judge")
                                                                                 └─ docker run (locked down, see §4)
room event "run_result" ◄── core-api ◄── Kafka code.run.completed ◄──────────────┘
```

- The API answers `202` right away; the result reaches everyone in the room as a live event.
- A shell script inside the container reports the program's own exit code and run time
  on the last line of stderr, so a timeout (exit 124, or 137 after the limit) is told
  apart from an out-of-memory kill (137 before the limit) and from Docker failing to start.
- Output is capped at 64 KB stdout / 16 KB stderr while still being drained, and the host
  kills the container after a 30 s wall clock.
- While a run waits, the study room shows how many are ahead of it. A Redis sorted set counts
  unfinished runs (`RunQueue`); the UI polls `GET /api/runs/{runId}/position` every 2 s.
- C++ uses our own image, `judge-worker/cpp`: gcc:14 with `<bits/stdc++.h>` precompiled for the
  exact flags in `Language.java`. Change one and you must change the other.
- Any failure becomes a `SANDBOX_ERROR` result instead of an exception, so one bad job
  can't block its partition. Both services declare the topics, so start order doesn't matter.
- The images' `/bin/sh` is dash, which can't parse `"$(( (e - s) / 1000000 ))"` inside
  quotes. The scripts compute every value into a variable first, and a test checks this.

### Problems and sample tests (implemented)

- Any member can set the room's problem (`POST /api/rooms/{code}/problem` with
  `{contestId, index}`, or `{random: true, minRating, maxRating}` for one nobody in the room
  has solved). Everyone gets a `problem_set` event.
- `GET /api/problems/{contestId}/{index}/samples`: the Codeforces API has no samples, so
  core-api reads the problem page once (sharing the Codeforces rate limit) and keeps the
  samples in Redis for 30 days.
- A run with `tests: [{input, expected}]` (max 10, 128 KB) compiles once and runs every
  test in one container. Each test's output goes to a file and comes back as one base64
  line on stdout, so nothing the program prints can fake a result. Comparison ignores
  trailing spaces and trailing blank lines, like Codeforces.
- Tests and stdin belong to each user; the code, board and problem are shared. Code and
  board can be downloaded (source file, PNG of the board cropped to the drawing).

## Ranked 1v1 (implemented)

- **Queue:** Redis sorted set `mm:queue` (score = rating) plus join times. One leader
  (Redis lease) pairs players every second: longest-waiting first, closest rating, and
  both players' windows must allow it (±100, +50 every 10 s waiting, max ±600).
- **Match:** a ranked room with both players, started immediately on a problem around
  their Codeforces ratings. Nobody else can join, and nobody can leave mid-match.
- **Ratings:** the `ratings` consumer of `match.finished` applies Elo (K = 40 for the first
  10 games, then 24; no winner = draw), locking both user rows in id order. `rating_changes`
  is the history and the idempotency key. Friend battles never change ratings.
- **Leaderboard:** Redis sorted set `lb:global`, rebuilt from Postgres if Redis is empty.
- **Rematch:** both players press Rematch (votes in Redis, 5 min); the second vote starts a
  new ranked match between them. At most 3 ranked rematches per pair per day, so two
  accounts can't farm rating off each other.

## Battle options and rounds (implemented)

- Friend battles take a rating range, a time limit, **1–5 problems**, up to 5 **tags**
  (a problem qualifies if it has any of them) and whether **spectators** may watch.
- All problems of a round are in `room_problems` (easiest first); `rooms.problem_*` keeps
  the first so ranked and older code read it unchanged. The poller gets one watch per
  problem, and each verdict carries its problem key.
- **Scoring:** solving every problem wins on the spot (with one problem, that's first
  Accepted). When time runs out, most solved wins, ties go to the earliest last solve, and
  an exact tie or nothing solved is a draw. Tries after a solve don't count.
- **Spectators:** anyone may see a waiting room (to join it). Once it starts, non-members
  need `allow_spectators`; the REST endpoints answer 403 and the socket closes with 4403.
  `#/room/{code}/watch` opens a room without joining it.
- **Rematch** for friend battles: the first player to ask creates one room with the same
  settings (Redis `SETNX`), and everyone who asks after lands in that same room.

## Friends, presence and invites (implemented)

- `friendships`: one row per pair (unique on the unordered pair), `PENDING` until accepted.
  Asking someone who already asked you accepts. Decline, cancel and unfriend delete the row.
- **Presence:** the web app sends `POST /api/presence {activity, roomCode}` every 20 s.
  Each user has a Redis key with a 50 s TTL, so a closed tab goes offline on its own, on
  every instance. Friends see "online", "in a battle" or "in a study room".
- **Invites:** friends only, to rooms that can still be joined. They're kept in a Redis hash
  per invitee for 10 minutes and come back in the heartbeat response, so invites need no
  extra socket. Stale ones (room started or closed, already joined) are dropped.

## Profiles (implemented)

`GET /api/users/{username}`: record (battles, wins, losses, draws, ranked W-L-D), rating
history from `rating_changes`, the last 20 battles, problems solved in battles, and the
strongest tags (joined with `cf_problems`). Every list is capped, and each query is
indexed by user.
