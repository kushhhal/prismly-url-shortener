# Prismly: secure URL shortener with analytics and an admin panel

A from-scratch Java URL shortener. **Zero dependencies**: only the JDK (17+). Frosted-glass admin UI, admin-only login, click analytics, hardened against common web attacks, and 150+ automated tests.

## Run it

```bash
# 1. Install a JDK 17 or newer (check with: javac -version)
# 2. From this folder:
./run.sh            # Windows: run.bat
```

On the first start the console prints a one-time **admin username and generated password**. Open **http://localhost:8080** and sign in. Change the password from the *Account* tab.

Choose your own password instead (must be 12+ characters, 3 of 4 character types):

```bash
ADMIN_PASSWORD='My-Own-Passw0rd!' ./run.sh
```

## Run the tests

```bash
./test.sh           # Windows: test.bat
./test.sh Store     # only classes whose name contains "Store"
```

The suite compiles everything, then runs unit tests and integration tests against a real server on a random port. Exit code is non-zero if anything fails.

## Using the admin panel

- **Links**: create short links (optional custom alias, title, expiry date, click limit), search, copy, pause/resume, delete, export CSV, remove expired.
- **Overview**: totals, clicks today, 14-day chart, most clicked links.
- **Stats** (per link): 30-day chart plus browsers, operating systems, devices and referrers.
- **Account**: change the admin password (signs out all other sessions).

Visitors only ever see short links redirecting (HTTP 302). Creating, listing and editing links is admin-only.

## Configuration (environment variables)

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | `8080` | HTTP port |
| `BIND` | `127.0.0.1` | Interface. Use `0.0.0.0` to accept outside connections (put HTTPS in front) |
| `DATA_DIR` | `./data` | Journal and admin account storage |
| `ADMIN_USER` / `ADMIN_PASSWORD` | `admin` / generated | Used only the first time, when `data/admin.json` does not exist |
| `BASE_URL` | from Host header | Public URL used in short links, e.g. `https://sho.rt` |
| `COOKIE_SECURE` | `false` | Set `true` behind HTTPS: `__Host-` Secure cookie + HSTS |
| `TRUST_PROXY` | `false` | Set `true` only behind your own reverse proxy so `X-Forwarded-For` is honoured |
| `REDIRECT_BURST` / `REDIRECT_PER_SEC` | `240` / `60` | Per-IP rate limit on public redirects |
| `MAX_LINKS` | `100000` | Hard cap on stored links |

Lost the admin password? Stop the app, delete `data/admin.json`, start again. A new password is generated (links are kept).

## Security design

- **Passwords**: PBKDF2-HMAC-SHA256, 210,000 iterations, random salt, constant-time compare; username check also constant-time and always does the full hash (no user enumeration by timing). Only the hash is stored (file mode 600).
- **Sessions**: 256-bit random tokens, only their SHA-256 is kept server-side; `HttpOnly`, `SameSite=Strict`, optional `Secure`/`__Host-`; 30 min idle and 8 h absolute timeout; new session on every login (fixation defence); password change signs out everyone.
- **CSRF**: per-session token header on every state-changing request, `Origin` / `Sec-Fetch-Site` checks, JSON-only content type (blocks form posts).
- **Brute force**: 5 failures per IP (or 20 per username) locks sign-in for 15 minutes, even for the correct password.
- **Destination URLs**: http(s) only, no credentials, ASCII only, no CR/LF/control characters, blocks localhost, private, link-local, cloud-metadata, CGNAT and IPv6 private ranges, obfuscated IPs (`2130706433`, `0x7f.1`, `[::ffff:127.0.0.1]`), and links pointing back to this service.
- **Output safety**: UI never uses HTML-parsing APIs; JSON responses escape `< > & '`; CSP is `default-src 'none'; script-src 'self'; style-src 'self'` with no inline code; CSV export neutralises spreadsheet formulas.
- **Abuse limits**: 16 KB body cap, strict JSON parser (depth limit, no duplicate keys), per-IP redirect rate limit, bounded analytics cardinality, bounded memory for limiters and sessions, request time limits.
- **Durability**: append-only journal, fsync on every link change, torn or corrupt lines are skipped on startup.

### Known limitations (be honest in interviews)

- Destination host names are not DNS-resolved, so a public domain that resolves to a private IP (DNS rebinding) is not caught.
- Single admin account, single node, in-memory index (fine for ~100k links; swap `Store` for a database to scale out).
- No built-in TLS: run behind Caddy, nginx or a cloud load balancer and set `COOKIE_SECURE=true`, `TRUST_PROXY=true`, `BASE_URL`.
- No geo analytics (that needs an IP database).

## Layout

```
src/main/java/prismly/   Server, Store, Journal, Sessions, LoginGuard, RateLimiter, Validators, Json, Passwords ...
src/test/java/prismly/   154 tests + a tiny JUnit-style runner (no downloads needed)
web/                       index.html, style.css (glass design), app.js, favicon.svg
run.sh / run.bat           build + start
test.sh / test.bat         build + run all tests
```

## Resume bullets (edit to match your numbers)

- Built a zero-dependency Java 17 URL shortener with an admin dashboard, custom aliases, expiry and click limits, and per-link analytics (browser, OS, device, referrer).
- Implemented session auth with PBKDF2 hashing, CSRF defence, brute-force lockout, SSRF-aware URL validation and a strict CSP; verified by 150+ unit and end-to-end tests including concurrency and crash-recovery cases.
- Designed an append-only journal with fsync and corrupt-line recovery, and lock-free atomic click counting that stays exact under 1,400+ concurrent requests.
