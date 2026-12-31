# Interview notes: what broke, why, and how it was fixed

Read this next to the [architecture map](architecture.html) and the [load test](LOAD_TEST.md).
Open each file named here before the interview, so you can explain the code and not only the story.

## The project in 30 seconds

> CodeCircle is a real-time app for practising competitive programming with friends. You can race on
> Codeforces problems, play ranked 1v1 matches, or study together in a shared editor that runs C++, Java
> and Python. The backend is Java 21 and Spring Boot with PostgreSQL, Redis and Kafka, plus a Node server
> for the shared editor. I load-tested it with 2,000 simulated users, found that it ran out of memory when
> everyone reconnected, and fixed that along with several problems the test exposed.

## Numbers to remember

| | Before | After |
|---|---|---|
| Everyone (2,000) reconnects at once | 751 failed, then the API crashed | no failures |
| 60 people press Run together, typical wait | 24 s | about 8 s |
| ... until the last one finishes | 7 still missing after 45 s | about 15 s |
| Compiling a small C++ program | about 1.2 s | about 0.33 s |
| Other requests while 300 people log in | about 1 s | about 4 ms |
| Rooms with no live updates after a mass reconnect | up to 13 of 250 | 0 of 250 |

Everything ran on one laptop, and the "before" waits were measured with `core-api` at 2 GB.

## The bugs

### 1. The API ran out of memory when everyone reconnected
- **What happened:** with 2,000 users, normal use was fast. When every live socket dropped and came back
  at once, `core-api` stalled for about a minute, then died with `OutOfMemoryError: Java heap space`.
- **How it was found:** the load test sampled memory and garbage collection. Memory reached the 768 MB
  container limit at about 1,000 users, and total time in major collections went from 2 s to 20 s.
- **How the cause was proven:** the same test with only the memory changed to 2 GB had no errors.
- **Fix:** `mem_limit: 2g` in `docker-compose.yml`. Browsers now reconnect at a random moment in the first
  5 seconds instead of all after about 0.5 s (`frontend/app/js/live.js`).
- **The idea to name:** this is a *thundering herd*. *Jitter* (random delay) spreads it out.

### 2. Some rooms silently stopped getting live updates
- **What happened:** in a burst of 60 runs, 3 results never reached the browser.
- **How it was found:** by following a run hop by hop. The workers had judged all 60 and Kafka had no
  backlog, so the loss was after Kafka. A small test then showed up to 13 of 250 rooms getting no events
  after a mass reconnect, and 2 of 250 even on a first connect.
- **Cause:** each room subscribes to its own Redis channel. Many rooms subscribing and unsubscribing at the
  same moment on one shared listener container lost some subscriptions.
- **Fix:** a lock lets one subscription change through at a time (`LocalRoomSockets.java`).
- **Proof:** 0 of 250 silent rooms in every round since. `loadtest/reconnect.mjs` repeats the check.
- **Be honest about this one:** a unit test was tried, but it passed even without the fix, so it was
  removed. The check against the running app is the one that catches the bug.

### 3. Code runs were slow and ran one behind the other
- **Cause:** a C++ run spent most of its time compiling `<bits/stdc++.h>`, and there was only one worker
  with two slots.
- **Fix:** a custom gcc image with that header already compiled (`judge-worker/cpp/Dockerfile`), and three
  workers with two slots each. A precompiled header works only if the compiler flags match exactly.
- **Also added:** the room shows how many runs are ahead, counted in a Redis sorted set (`RunQueue.java`).

### 4. Unlimited password guesses, and logins slowed everyone down
- **What happened:** 30 wrong passwords in a row were all accepted for checking. Separately, 300 logins at
  once made every other request take about a second.
- **Cause:** there was no limit, and bcrypt is slow on purpose, so a burst used every CPU core.
- **Fix:** `LoginLimiter.java` allows 10 tries per account and address every 15 minutes, with looser limits
  per address and per account. `PasswordHasher.java` lets only 4 checks run at once, using a fair semaphore.
- **Trade-off:** in a burst of 300, the slowest login now takes about 5 s, but nobody else notices. The
  tight limit is per account *and* address, so a stranger can't easily lock you out of your own account.

### 5. All visitors shared one waitlist limit
- **Cause:** behind the Caddy proxy, the API saw Caddy's address for everyone. After 10 sign-ups in an
  hour, nobody could join.
- **Fix:** `server.forward-headers-strategy: native`, so the API reads the visitor's address from
  `X-Forwarded-For`, trusted only when it comes from a private address.

### 6. A Redis failure could erase a study room's code
- **What happened:** if reading the saved document failed, the room opened blank, and the next save
  replaced the real one.
- **How it was found:** by reading the code, then writing a test that failed on the old version.
- **Fix:** a document that didn't load is refused, so the browser tries again, and it can never be saved.
  People who join during a load now wait for it (`collab-server/src/server.js`, `load`).

### 7. Programs that printed many errors showed "Runner unavailable"
- **Cause:** the sandbox reports the exit code on the last line of stderr, but the worker kept only the
  first 16 KB. A long error output pushed that line out.
- **Fix:** stderr is cut inside the container, before the last line is written (`DockerSandbox.java`).

### 8. The landing page's links and form were broken once deployed
- **Cause:** "Open the app" pointed to a path that only worked on the dev server, and the form always
  posted to `localhost:8080`, which is the visitor's own computer.
- **Fix:** links go to `/`, and the form uses the site's own address (`frontend/landing/index.html`).

### 9. Too many database round trips
- **Cause:** showing a room's members took three queries, and there were only 10 connections, so up to 328
  requests waited for one.
- **Fix:** one joined query (`RoomMemberRepository.findRows`) and a pool of 25.
- **Why not a bigger pool:** Postgres wasn't the bottleneck, and each connection costs it memory.

### Smaller ones
- The `ws` package had a high-severity denial-of-service flaw. Updated from 8.23.1 to 8.23.4.
- `npm test` in `collab-server` failed on Node 24. The script is now `node --test`.
- The README started only the databases, not the app.

## Questions you may get

**Why Kafka, when you already have Redis?**
Running code is slow and comes in bursts. Kafka keeps the jobs safe on disk, shares them between workers and
redelivers one if a worker dies. For an app this size, Redis Streams would also work and use less memory.
Kafka earns its place if several services need the same events.

**Why is the Kafka key the room code?**
Kafka keeps order only within a partition. The same key always goes to the same partition, so one room's
runs come back in order. The cost is that two people in one room can't run code at the same time.

**What if a message is delivered twice?**
Kafka gives at-least-once delivery, so consumers must be *idempotent*. A verdict uses the Codeforces submission
id as its primary key, so a repeat does nothing. Ratings check whether the match already has rating rows.
A repeated run only shows its result again.

**What if a consumer keeps failing?**
In `core-api`, three retries (0.5, 1 and 2 seconds), then the message moves to a `.dlq` topic. Nothing
reads those topics yet. The judge worker instead always answers with `SANDBOX_ERROR`.

**Redis pub/sub loses messages. Is that a problem?**
Yes, if a browser is disconnected at that moment. On reconnect it gets a snapshot of the room, so the room's
state is right, but it would miss a run result from the gap. Saving the last result would fix that.

**How do you run strangers' code safely?**
Each run gets a new container with no network, 256 MB, one core, 64 processes, a read-only disk and no
privileges, as the user `nobody`. The weak point is that workers use the host's Docker socket, which is as
powerful as root, so in production they need their own machine. gVisor or Firecracker would be stronger.

**How do two people type at once without conflicts?**
Yjs is a CRDT: edits can arrive in any order and every copy ends up the same. The server only passes edits on,
checks permissions and saves.

**How would you scale it further?**
`core-api` keeps no sessions, so you can add instances: Redis carries events between them. Judge workers scale
up to the topic's 6 partitions, then you add partitions. The collab server holds documents in memory, so each
room must always reach the same instance. The hard limit is Codeforces, at about one call every 2 seconds.

## Known limits, if you're asked

- Battles, ranked matches and Codeforces calls were not part of the load test.
- Caddy used 800 to 950 MB with 2,000 users. The reason isn't known yet.
- Each stage of the test lasted 10 to 60 seconds, so a slow memory leak wouldn't show.
- Everything runs on one machine, with one Kafka broker and one PostgreSQL, so each is a single point of failure.
