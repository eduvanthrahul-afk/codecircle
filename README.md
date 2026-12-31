# CodeCircle

Compete and study DSA with friends.

- **Battle rooms:** create a room, invite friends, everyone gets the same Codeforces
  problems. Pick the rating range, time limit, tags and 1–5 problems per round. Verdicts
  and the scoreboard update live, and spectators can watch.
- **Ranked matchmaking:** 1v1 against players of similar rating, with Elo ratings,
  leaderboards and rematches.
- **Friends:** add friends, see who's online and where, and invite them into rooms.
- **Profiles:** record, rating graph, recent battles and problems solved in battles.
- **Study rooms:** a shared live code editor with a Run button (sandboxed in Docker),
  Codeforces problems with their sample tests, an infinite whiteboard, and export.

## Tech stack
Java 21 · Spring Boot 4 · PostgreSQL · Redis · Kafka · WebSockets · Docker · Yjs (CRDT) · React

## Architecture
Designed for 1,000 concurrent users; see [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).
Click the picture for the interactive 3D map, which steps through every journey from login to result.

[![3D map of the CodeCircle architecture](docs/architecture.png)](https://eduvanthrahul-afk.github.io/codecircle/)

Its source is [docs/architecture.html](docs/architecture.html). The live page is served from the `gh-pages` branch, so copy
changes there as `index.html`.

| Service | Role |
|---|---|
| `core-api` | Auth, rooms, matchmaking, ratings, leaderboards, battle WebSockets |
| `cf-poller` | Rate-limited Codeforces verdict detection |
| `judge-worker` | Sandboxed code execution in Docker |
| `collab-server` | Real-time shared editor and whiteboard sync |
| `frontend` | React UI |

## Running locally
Only Docker Desktop is needed to run the whole app:

```bash
cp .env.example .env                                # then put your own secrets in it
docker compose --profile app up -d --build          # http://localhost:8080
docker compose --profile app down                   # stop; your data is kept
```

To work on one service, start only the infrastructure and run that service yourself
(JDK 21 for `core-api` and `judge-worker`, Node 20+ for `collab-server`):

```bash
docker compose up -d                                # Postgres, Redis, Kafka
docker compose --profile app build judge-cpp-image  # the C++ sandbox image judge-worker uses
node frontend/serve.cjs                             # the web app on http://localhost:5173
```

## Load testing
`./loadtest/run.sh` simulates 2,000 users on a throwaway copy of the stack. How it works and the
latest results: [docs/LOAD_TEST.md](docs/LOAD_TEST.md).

## Status
Work in progress. See the commit history.

Problem data comes from the [Codeforces API](https://codeforces.com/apiHelp).
CodeCircle is not affiliated with Codeforces.
