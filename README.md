# CodeCircle

Compete and study DSA with friends.

- **Battle rooms:** create a room, invite friends, everyone gets the same Codeforces
  problem, and the first accepted solution wins. Verdicts update live.
- **Ranked matchmaking:** 1v1 against players of similar rating, with Elo ratings and leaderboards.
- **Study rooms:** a shared live code editor with a Run button (sandboxed in Docker),
  an infinite whiteboard, and shared notes.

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

## Status
Work in progress. See the commit history.

Problem data comes from the [Codeforces API](https://codeforces.com/apiHelp).
CodeCircle is not affiliated with Codeforces.
