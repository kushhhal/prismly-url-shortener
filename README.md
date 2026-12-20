# prismly-url-shortener
<div align="center">

# 🔺 Prismly

**A secure, zero-dependency URL shortener with click analytics and a neon glassmorphism admin panel.**

Pure Java 17 · No frameworks · No database · 154 automated tests

</div>

<!-- Add a screenshot after you run the app:  ![Prismly dashboard](docs/dashboard.png) -->

## Why this project

Most URL shorteners in portfolios are a form and a database table. Prismly is built the way a production service would be: every layer (HTTP server, JSON parser, sessions, rate limiting, storage engine) is written from scratch on top of the JDK, so each design decision is visible and testable.

## Features

- **Short links**: random 7-character codes or custom aliases, optional title, expiry date and click limit
- **Admin-only panel**: sign in to create, search, pause, resume, delete, export (CSV) and purge expired links
- **Analytics per link**: 30-day chart plus breakdowns by browser, operating system, device type and referrer
- **Overview dashboard**: totals, clicks today, 14-day trend, most clicked links
- **Neon glass UI**: responsive, keyboard friendly, respects reduced-motion settings, no inline scripts or styles
- **Durable storage**: append-only journal with fsync, recovers from corrupt or half-written data
- **Exact under load**: lock-free atomic click counting, so click limits hold even with thousands of concurrent requests

## Quick start

**Requirements:** a JDK 17 or newer (`javac -version` to check). Free download: [adoptium.net](https://adoptium.net).

```bash
git clone https://github.com/<your-username>/prismly.git
cd prismly
```

**Mac / Linux**

```bash
chmod +x run.sh test.sh
./run.sh
```

**Windows (PowerShell)**

```powershell
.\run.bat
```

On the first start the console prints a one-time admin username and generated password:

```
 Prismly admin account created
   username: admin
   password: xxxxxxxxxxxxxxxxxxxx
Prismly is running at http://127.0.0.1:8080
```

Copy the password, open **http://localhost:8080**, and sign in.

**Choose your own password instead** (12+ characters, at least 3 of: lowercase, uppercase, digit, symbol):

```bash
ADMIN_PASSWORD='My-Own-Passw0rd!' ./run.sh          # Mac / Linux
```
```powershell
$env:ADMIN_PASSWORD = 'My-Own-Passw0rd!'; .\run.bat  # Windows PowerShell
```

> Short links must point to **public** websites. Links to `localhost` and private addresses are rejected on purpose (see [Security](#security)).

### Run the tests

```bash
./test.sh          # Windows: .\test.bat
./test.sh Store    # only test classes whose name contains "Store"
```

Expected ending: `154 passed, 0 failed`. The suite compiles the project, then runs unit tests and end-to-end tests against a real server on a random port.

### Troubleshooting

| Problem | Fix |
|---|---|
| `javac not found` | Install a JDK (not just a JRE), then open a **new** terminal |
| `Address already in use` | Port is busy: set `PORT=9000` (`$env:PORT='9000'` on PowerShell) |
| PowerShell: `run.bat is not recognized` | Use `.\run.bat` |
| Lost the admin password | Stop the app, delete `data/admin.json`, start again |
| `Missing UI file ... web` | Run the script from the project root (the folder containing `web/` and `src/`) |

## Configuration

All settings are environment variables.

| Variable | Default | Description |
|---|---|---|
| `PORT` | `8080` | HTTP port |
| `BIND` | `127.0.0.1` | Network interface. Use `0.0.0.0` to accept outside connections (put HTTPS in front) |
| `DATA_DIR` | `./data` | Where the journal and admin account are stored |
| `ADMIN_USER` | `admin` | Admin username, used only when the account is first created |
| `ADMIN_PASSWORD` | generated | Admin password, used only when the account is first created |
| `BASE_URL` | from `Host` header | Public URL used in generated short links, e.g. `https://sho.rt` |
| `COOKIE_SECURE` | `false` | Set `true` behind HTTPS: `__Host-` Secure cookie and HSTS header |
| `TRUST_PROXY` | `false` | Set `true` only behind your own reverse proxy so `X-Forwarded-For` is used |
| `REDIRECT_BURST` | `240` | Per-IP burst allowance for public redirects |
| `REDIRECT_PER_SEC` | `60` | Per-IP sustained redirect rate |
| `MAX_LINKS` | `100000` | Maximum stored links |

## Architecture

```mermaid
flowchart LR
  V[Visitor] -->|GET /code| S
  A[Admin browser] -->|/api/*| S
  subgraph S[Prismly server - JDK HttpServer]
    R[Router] --> RL[Rate limiter]
    R --> AU[Auth + CSRF + Sessions]
    RL --> ST[Store: atomic counters]
    AU --> ST
    ST --> J[(Append-only journal)]
    AU --> AD[(admin.json: password hash)]
  end
```

| Component | Responsibility |
|---|---|
| `Server` | Routing, security headers, auth checks, JSON API, static UI |
| `Store` | In-memory link index, atomic click accounting, journal replay |
| `Journal` | Append-only JSON-lines log with fsync and async click batching |
| `Sessions`, `LoginGuard` | Server-side sessions, brute-force lockouts |
| `RateLimiter` | Token-bucket limiter with bounded memory |
| `Validators` | Destination URL, alias and title validation |
| `Passwords`, `AdminStore` | PBKDF2 hashing, admin account persistence |
| `Json` | Strict JSON parser and writer |
| `UserAgents`, `Stats` | Analytics classification and capped counters |

### Data format

State lives in `data/journal.log` as one JSON object per line (`put`, `del`, `click`). On startup the log is replayed to rebuild memory. Corrupt lines are skipped and counted rather than crashing the server.

## HTTP API

All `/api/*` endpoints except `session` and `login` require a session cookie. State-changing requests (`POST`, `PATCH`, `DELETE`) also need the `X-CSRF-Token` header returned by login, and a JSON content type.

| Method | Path | Purpose |
|---|---|---|
| `GET` | `/{code}` | Public redirect (302). 404 unknown or paused, 410 expired or exhausted |
| `GET` | `/health` | Liveness check |
| `GET` | `/api/session` | Current session state and CSRF token |
| `POST` | `/api/login` | Sign in `{username, password}` |
| `POST` | `/api/logout` | Sign out |
| `POST` | `/api/password` | Change password `{currentPassword, newPassword}` |
| `GET` | `/api/links?q=&page=&size=` | List and search links |
| `POST` | `/api/links` | Create `{url, alias?, title?, expiresAt?, maxClicks?}` |
| `GET` | `/api/links/{code}` | Link details |
| `PATCH` | `/api/links/{code}` | Update `url`, `title`, `enabled`, `expiresAt`, `maxClicks` |
| `DELETE` | `/api/links/{code}` | Delete a link |
| `GET` | `/api/links/{code}/stats` | Analytics for one link |
| `GET` | `/api/links/export.csv` | CSV export |
| `POST` | `/api/links/purge-expired` | Delete all expired links |
| `GET` | `/api/overview` | Dashboard totals and trends |

Errors are JSON: `{"error": "code", "message": "human readable text"}`.

## Security

| Area | What Prismly does |
|---|---|
| Passwords | PBKDF2-HMAC-SHA256, 210,000 iterations, random salt, constant-time comparison. Only the hash is stored (file mode 600). Timing does not reveal whether a username exists |
| Sessions | 256-bit random tokens, only their SHA-256 is kept in memory. `HttpOnly`, `SameSite=Strict`, optional `Secure` and `__Host-` prefix. 30 min idle and 8 h absolute timeout. New session on every login. Changing the password signs out all sessions |
| CSRF | Per-session token on every state-changing request, `Origin` and `Sec-Fetch-Site` checks, JSON-only bodies |
| Brute force | 5 failures per IP (20 per username) locks sign-in for 15 minutes, even for the correct password |
| Destination URLs | http(s) only, ASCII only, no credentials or control characters. Blocks localhost, private, link-local, cloud-metadata, CGNAT and IPv6 private ranges, obfuscated IPs (`2130706433`, `0x7f.1`, `[::ffff:127.0.0.1]`), and links back to this service |
| Output safety | UI never uses HTML-parsing APIs. JSON escapes `< > & '`. Strict CSP (`default-src 'none'`, no inline code). CSV export neutralises spreadsheet formulas |
| Abuse limits | 16 KB body cap, strict JSON parser (depth limit, no duplicate keys), per-IP redirect rate limiting, capped analytics cardinality, bounded memory for limiters and sessions, request time limits |
| Data integrity | fsync on every link change, journal ordering preserved across deletes, tolerant recovery from torn writes |

### Known limitations

- Destination host names are not DNS-resolved, so a public domain that points at a private address (DNS rebinding) is not caught.
- One admin account and one server node. The in-memory index suits roughly 100k links.
- No built-in TLS. Run behind a reverse proxy (Caddy, nginx, cloud load balancer) and set `COOKIE_SECURE`, `TRUST_PROXY` and `BASE_URL`.
- No geographic analytics (requires an IP-to-location database).

## Testing

154 tests, no external libraries. A small JUnit-style runner (`@Test`, `@BeforeAll`, `@AfterAll`) lives in `src/test`.

- **Unit**: JSON parsing including 20,000 fuzzed inputs, password hashing and policy, URL and alias validation (SSRF and obfuscation cases), user-agent parsing, rate limiter, login guard, sessions
- **Storage**: 64 threads racing for one alias (exactly one wins), 3,200 concurrent clicks against a 250-click limit (exactly 250 succeed), restart durability, corrupt and torn journal recovery, memory caps
- **End-to-end** (real server over HTTP): authentication on every endpoint, CSRF, cross-origin blocking, session fixation, cookie tampering, brute-force lockout, injection and XSS attempts, path traversal, oversized and malformed bodies, redirects, expiry, click limits, rate limiting, proxy headers, TLS-mode cookies, password change flow, restart persistence, slow-client resilience

## Project structure

```
prismly/
├── src/main/java/prismly/    server, storage, security components
├── src/test/java/prismly/    154 tests and the test runner
├── web/                      index.html, style.css, app.js, favicon.svg
├── run.sh / run.bat          build and start
├── test.sh / test.bat        build and run all tests
└── README.md
```

## Roadmap ideas

- Two-factor login (TOTP) and multiple users with roles
- QR code generation for each link
- Pluggable database backend and multi-node deployment
- Link password protection and bulk import
- DNS-aware destination checks

## License

MIT. See [LICENSE](LICENSE).
