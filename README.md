# Study Room

A real-time shared study room: friends join with a code, run **one synchronized Pomodoro timer**, see each other's live status, and tick off a **shared task list** that updates for everyone instantly. No accounts.

**Live demo:** https://studyroom.selwareapps.com (free tier: the first request after idle can take ~50 s while the server wakes up).

## What it does
- Create a room (optional name) or join one with an 8-character code; up to 20 people per room.
- One shared, server-authoritative Pomodoro timer: start, pause, reset, switch phase, optional auto-advance (focus → short/long break).
- Only the room's creator can change the timer lengths.
- Shared task list: add, rename, tick, delete, live for everyone.
- Presence: who is in the room and whether they are working or on a break.
- Every finished focus phase is saved to a session history (PostgreSQL).

## How it works
```
Browser (React + TypeScript)
   |  REST: every change (create/join room, start/pause, tasks)   -> anonymous JWT
   |  WebSocket/STOMP: /topic/rooms/{code}/timer|tasks|presence    <- server broadcasts only
   v
Spring Boot (Java 21)
   |                                   |
   v                                   v
Redis: live state, 24 h TTL          PostgreSQL (Neon): study_sessions history (Flyway)
```
- **Timer sync:** the server stores `endsAt` and sends its own `serverTime` with every snapshot; clients compute the remaining time from those two values plus the time elapsed locally since receipt, so a wrong client clock does not matter. Messages are sent only when the state changes, not every second.
- **Concurrent edits:** timer updates use optimistic concurrency, a Redis Lua compare-and-set (`KEEPTTL` keeps the room's expiry), retried up to 16 times. Tasks carry a version number; stale writes are rejected.
- **Session history:** when a focus phase finishes, only the request whose compare-and-set wins records it, so each phase is stored exactly once. A database outage never breaks the live timer (history is best-effort and logged).
- **Security:** anonymous HMAC-SHA256 JWT (48 h). STOMP CONNECT requires the token; SUBSCRIBE is allowed only to rooms the caller has joined; client SEND frames are rejected (all changes go through REST, so nobody can broadcast a forged state through the broker).
- **Abuse limits:** Redis fixed-window rate limits: anonymous sign-in 30 / 10 min per IP, room creation 20 / hour, writes 120 / min and reads 600 / min per participant; HTTP 429 with `Retry-After`. Fails open if Redis is unreachable.

## Stack
Java 21, Spring Boot 3 (Web, WebSocket/STOMP, Security, Data JPA), Redis, PostgreSQL + Flyway, React + TypeScript (Vite), Docker (one image for API + web client), GitHub Actions, Render + Neon.

## Tests
`cd backend && mvn verify`: 61 unit and integration tests (timer state machine, compare-and-set retries, exactly-once session recording, JWT, STOMP authorization, rate-limit wiring, owner-only settings). CI runs the backend tests and the web build on every push.

## Known limitations
- Single instance: the in-memory STOMP broker does not share messages across instances; scaling out needs Redis pub/sub or an external broker.
- Capacity has not been load-tested yet (`load-test/` holds the plan).
- The fixed-window limiter can let up to 2× the quota through at a window boundary; a sliding window or token bucket would be stricter.

## Repository layout
```
backend/    Spring Boot service (packages: room, timer, task, presence, session, security, config)
web/        Browser client (React + TypeScript)
load-test/  WebSocket load/latency scenarios
docs/       Scope, architecture, protocol, testing, deployment, ADRs
scripts/    Dev helpers
```

## Run locally
```
docker compose up -d                 # PostgreSQL + Redis (set POSTGRES_PASSWORD in .env)
cd backend && STUDYROOM_JWT_SECRET=<32+ random bytes> mvn spring-boot:run
cd web && npm ci && npm run dev
```

## Documentation
- [Roadmap](ROADMAP.md) · [Scope](docs/SCOPE.md) · [Architecture](docs/ARCHITECTURE.md) · [Protocol](docs/PROTOCOL.md) · [Testing](docs/TESTING.md) · [Deployment](docs/DEPLOYMENT.md)
