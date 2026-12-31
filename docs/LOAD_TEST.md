# Load test: 2,000 users

Run on 31 December 2026 on one laptop (Intel i7-13650HX, 20 threads, 16 GB RAM; Docker Desktop
with about 7.6 GB). The app, its databases and the simulated users all shared that machine.

## Result

- **Normal use is fine.** With 2,000 people online, 95% of requests finished in under 10 ms.
- **`core-api` needed more than 768 MB.** With that limit, about half of 2,000 users failed to reconnect
  when everyone dropped at once. The limit is now 2 GB, and nobody did.
- **Code runs, logins and lost live updates were the other problems.** They are fixed below.

### Before and after, `core-api` at 2 GB

| | Before | After |
|---|---|---|
| 60 people press Run together: median wait | 24.4 s | **7.7 s and 8.8 s** (two runs) |
| ... the last one | 7 of 60 still missing after 45 s | **all 60 done in 15.6 s and 14.8 s** |
| 300 logins together: other requests, median | about 1,000 ms | **about 4 ms** |
| ... the logins themselves, median / slowest | 1.4 s / 2.4 s | 2.8 s / 5.5 s (2.8 s / 5.3 s) |
| 2,000 live sockets reconnect at once | 2.3 s, no errors | 1.6 s and 2.8 s, no errors |
| Rooms left without live updates after a mass reconnect | 1 to 13 of 250 | **0 of 250** |

Logins in a burst take longer on purpose: they now queue instead of slowing everyone else down.

### `core-api` at 768 MB (the old limit)

| | Before | With fixes 1 to 4 below |
|---|---|---|
| 2,000 live sockets reconnect at once | 751 failed, then out of memory and a restart | 990 failed, no restart |
| 60 runs together | API down | 54 results arrived; about half the users were disconnected by then |

The simulated users don't retry a failed connection. Real browsers do, so people would see a delay
rather than a permanent failure, but the retries add load at the worst moment. The test also reconnects
everyone in the same instant, which is harsher than the browsers' new random delay.

## What we changed

1. **Code runs.** C++ runs in our own image with `<bits/stdc++.h>` precompiled (compile time about
   1.2 s to 0.33 s under the sandbox's limits). Compose starts 3 judge workers with 2 runs each
   instead of 1. While a run waits, the study room shows how many runs are ahead of it.
2. **Logins.** At most 4 password hashes run at once. Wrong passwords are limited per 15 minutes: 10 per
   account and address, 100 per address, 100 per account. `core-api` now reads the visitor's address
   from Caddy, which also stops all visitors sharing one waitlist limit.
3. **Database.** The connection pool went from 10 to 25, and a room's members load in one query
   instead of three.
4. **Live updates.** The test showed that rooms could silently stop getting events when many people
   connected at once, because Redis subscriptions were changed concurrently. They now change one at a time.

5. **Memory and reconnects.** `core-api` gets 2 GB (`CORE_MEM` changes it). Browsers reconnect at a random
   moment in the first 5 seconds, instead of all after about half a second.

## Still to do

- **Watch Caddy's memory.** It grew to 800-950 MB with 2,000 users and has no limit. We don't know yet
  whether it levels off; that needs a longer test.
- **Run judge workers on their own machine** in production. Each run can use a full core. More than 6 at
  once also needs more partitions on `code.run.requested`.

## How it was done

`loadtest/run.sh` starts a second copy of the whole stack under its own Compose project (`cc-load`) with
an empty database, runs the test, and deletes the copy. Your own data isn't touched. Codeforces is
unreachable from the copy, so the test sends their site nothing.

| File | What it does |
|---|---|
| `loadtest/run.sh` | Starts the copy, seeds it, runs the test, prints peak CPU and memory, cleans up |
| `loadtest/compose.yml` | Settings for the copy |
| `loadtest/seed.mjs` | 2,000 users, 500 rooms of 4 (half study rooms, half waiting battles), 6,000 friendships |
| `loadtest/load.mjs` | The simulated users |
| `loadtest/reconnect.mjs` | Checks that every room still gets live updates after a mass reconnect |

Each simulated user:

- loads their account, room and friends, then keeps a live room socket open;
- sends the 20-second heartbeat, like the real app;
- opens the leaderboard, friends, room or a profile every 5 to 15 seconds;
- in study rooms, also opens the shared editor and whiteboard, and one person per room types a
  character every second.

The test then goes through these steps:

1. Users join in stages: 500, 1,000, then 2,000, with a steady period after each.
2. Everyone's live socket drops, and they all reconnect at once, as after a deploy.
3. 60 people in 60 rooms press Run together (30 C++, 20 Python, 10 Java).
4. 300 people log in together.

### Run it yourself

You need Docker, Node 20 or newer, and a `.env` file. Stop your running copy first.

```bash
docker compose --profile app build
(cd collab-server && npm ci)
docker compose --profile app stop

./loadtest/run.sh                         # the settings we ship
CORE_MEM=768m ./loadtest/run.sh           # the same test with the old memory limit
SCRIPT=reconnect.mjs ./loadtest/run.sh    # only the live update check

docker compose --profile app up -d
```

A full run takes about 3 minutes.

## What it doesn't cover

- Running battles, ranked matchmaking and Codeforces lookups.
- Slow leaks: each stage lasts 10 to 60 seconds.
- A real server. A small cloud machine will be slower than this laptop.
- The "before" numbers come from an earlier version of the script with the same users and bursts, but
  shorter stages (45 s instead of 60 s of waiting for runs; the 2 GB run went straight to 2,000 users).
