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

| Service | Role |
|---|---|
| `core-api` | Auth, rooms, matchmaking, ratings, leaderboards, battle WebSockets |
| `cf-poller` | Rate-limited Codeforces verdict detection |
| `judge-worker` | Sandboxed code execution in Docker |
| `collab-server` | Real-time shared editor and whiteboard sync |
| `frontend` | React UI |

## Running locally
Requirements: Docker Desktop and JDK 21.

```bash
cp .env.example .env
docker compose up -d        # Postgres, Redis, Kafka
```

## Load testing
`./loadtest/run.sh` simulates 2,000 users on a throwaway copy of the stack. How it works and the
latest results: [docs/LOAD_TEST.md](docs/LOAD_TEST.md).

## Status
Work in progress. See the commit history.

Problem data comes from the [Codeforces API](https://codeforces.com/apiHelp).
CodeCircle is not affiliated with Codeforces.
