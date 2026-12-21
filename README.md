# Paper Web Console

Paper Web Console is a PaperMC plugin for running Minecraft server commands, watching live logs and health, managing player access, and exploring Plan analytics from a browser. The web server and interface are built into the plugin. Use it on a trusted network or through a private connection.

## Screenshots

The screenshots use a local test server and fictional players. Analytics screenshots show synthetic Plan data.

![Activity report with first-time and returning player trends, comparisons, and a weekday heatmap](docs/screenshots/analytics-desktop.webp)

<img src="docs/screenshots/analytics-mobile.webp" width="320" alt="Mobile Performance view with sample coverage, the TPS threshold, direct chart details and a daily data table" />

<img src="docs/screenshots/rankings-mobile.webp" width="320" alt="Mobile Rankings with fictional player awards, a shared first place and separate PvP scores" />

![Desktop Players page showing the searchable directory, last-seen timestamps, and server access controls](docs/screenshots/players-desktop.png)

<img src="docs/screenshots/player-profile-mobile.png" width="390" alt="Mobile player profile showing saved activity and archived sign-ins" />

## Stack

- Java 21
- Gradle Kotlin DSL
- Paper API `1.21.x`
- Javalin
- Gson
- JUnit 5
- Plain HTML, CSS, and JavaScript

## Features

- live console streaming over WebSocket
- bounded in-memory history bootstrap for new clients
- first-run setup with a one-time setup token
- Authenticated Server Health in the status panel: 1-minute TPS, average tick time, player count, process uptime, Java heap and Linux cgroup v2 service RAM.
  The service RAM row uses the process's own cgroup and shows its configured hard cap when available. It does not substitute Java heap or host RAM when unavailable.
  The browser refreshes every five seconds while visible; delayed Paper tick readings are marked stale.
  Open **View health history** for rolling 30-minute charts of average tick time and service RAM. Sampling continues on the server when the browser is closed. Unavailable samples leave gaps. History is held in memory and starts over after a plugin reload or server restart.
- PBKDF2 password hashing
- server-side sessions bound to client IP
- same-origin checks for non-GET HTTP requests and WebSocket upgrades
- per-IP login rate limiting
- console log timestamps show the server date and time
- browser command input with multiline paste support
- mobile-friendly terminal UI with reconnect, clear, wrap, and logout actions
- authenticated analytics workspace with Activity, Engagement and Performance tabs, sharing the console’s navigation and mobile layout
- dedicated Players page with a searchable directory, connection filters, and separate whitelist and ban views
- per-player activity and session history, with moderation actions targeted by UUID
- last join and last recorded disconnect directly in the Players list, in the viewer's time zone

## Analytics

Open **Analytics** in the workspace header after signing in. Choose **7**, **30** or **90 days**. You can bookmark a view, for example `/analytics?days=30#performance`.

| Tab | What it shows |
| --- | --- |
| Activity | Comparable period changes, a daily first-time/returning or Active/AFK chart, and a UTC weekday and time-of-day join heatmap. |
| Engagement | Seven-day return cohorts, active/AFK time, average visit and game-mode breakdown. |
| Performance | Days with low TPS and sample coverage, with one switchable trend for concurrent players, mean and low TPS, CPU or RAM. |
| Rankings | Five playful, admin-only server awards for active time, PvP kills, mob kills, completed visits and deaths. |

**Source and scope.** Optional integration with the local **Plan (Player Analytics)** plugin using its SQLite backend, verified against **Plan 5.6 build 2965**. Sign-in is required for both the page and API. The console opens Plan’s existing database in read-only mode and scopes reports to the local server UUID. It never calls the Plan web port or exposes raw data. Overview reports contain aggregates only. The signed-in Rankings tab includes player display names and aggregate scores, not identifiers, addresses, opponents, or raw events. Plan’s own webserver can be disabled; its access settings remain separate. The console, health panel and player management still work without Plan; Analytics explains when the source is unavailable. MySQL and network-wide reporting are not supported.

**Metric definitions.** The selected window contains the last 7, 30, or 90 *complete* UTC days. Counters compare like-length windows; the separately marked partial today is not included. A visit is a completed Plan session attributed to the date it started. Distinct players cannot be added across days; first-time and returning status uses the local Plan registration date. The join heatmap shows the mean number of recorded session starts per occurrence of each weekday and time slot, not unique players or uptime. Click a cell, or use arrow keys while one is focused. Each chart always shows the complete selected period. Point to or tap any date to update its readout, or Tab to the chart and inspect dates with the arrow keys. A **View daily data** disclosure provides the same values as a native table.

The return cohort is shifted seven days earlier to allow a full observation window; a return is a completed session that started between 24 hours and seven days after first registration. An empty cohort has no percentage. Performance counts actual saved samples: below 18 TPS is a dip and below 10 TPS is severe, matching Plan’s documented threshold defaults. Days without samples are unknown, not healthy or down. CPU and RAM are Plan measurements, distinct from live Paper health. Reports are cached for up to 60 seconds; Plan’s own recording schedule may introduce additional delay.

**Rankings.** Open `/analytics?days=30#rankings` for the same complete-day window. Active time is ranked by whole seconds after tracked AFK; PvP uses Plan’s player-kill events on their UTC date, separate from mob kills. Session-based scores are attributed to the completed session’s start date. There are no ranks for a zero score. Ties use competition ranks (1, 1, 3), with up to 20 visible entries across the top 10 places and any excluded names at the tied cutoff counted. Lack of recorded events is not evidence the event never happened.

The presentation draws on [Plan’s Day by Day, Punchcard, and performance graph data](https://github.com/plan-player-analytics/Plan/blob/master/Plan/json-endpoints.md) and [Plan’s documented TPS thresholds](https://github.com/plan-player-analytics/Plan/wiki/Bukkit-Configuration), not Plan's HTTP service.

## Player Management

Open **Players** in the console header or visit `/players` after signing in. Search the directory by name or UUID, filter for online or offline players, and open a profile to see its last recorded activity. Whitelist or ban entries that have never played stay in their own views. From a profile, you can add or remove its UUID from the whitelist, ban or unban it, or kick a connected player. You can also add a new username using **Server access**.

### Player history

The directory shows **Last join** and **Last disconnect** without opening a profile. The newest recorded join can come from the tracked history, Paper's login record, or an archived sign-in. Only a tracked quit can supply a disconnect; saves, server shutdowns, and tracking gaps never count. After a player reconnects, an earlier disconnect is marked **Previous session**. **Not recorded** means the retained data has no matching event.

- **Saved Paper activity** shows timestamps found in Paper's player saves. Approximate file timestamps are labeled separately from recorded logins.
- **Session timeline** records new joins and quits to disk, keeping the latest 100 sessions per player across server restarts. An interrupted session may have an unknown end time.
- **Archived sign-ins** shows older successful logins only when retained Paper logs link them to a UUID with enough evidence. It does not infer logout times or durations.

Player information is available only in the authenticated console. Do not expose this HTTP service directly to the public Internet.

Use **Turn on** or **Turn off** beside **Server whitelist** to change the server's admission setting. Paper saves the setting across restarts and applies its operator exemptions, enforcement setting, and plugin hooks. Whitelist entries remain available when the switch is off. Bans use Paper's native player profile list.

Paper uses the UUID it knows for the player. In online mode, Paper can look up an uncached Minecraft username. In offline mode, including servers using AuthMe for sign-in, enter the exact in-game username, including capitalization. On a standard offline server, this also works before first join. A forwarded or nonstandard identity must already be known to Paper. If Paper cannot resolve a name or the stored profiles disagree, the UI reports the problem before making a change. AuthMe accounts and passwords are managed by AuthMe. Player UUIDs can differ across authentication modes.

## Requirements

- Java 21 JDK
- Paper (built against the 1.21.11 API; the Players workflow was verified on Paper 26.1.2). Use the Java runtime required by your Paper version.
- Gradle 8.x if you are not using the wrapper

Verify that you have a full JDK, not just a Java runtime:

```bash
java -version
javac -version
```

Both should report Java 21.

## Build

From the repository root:

```bash
./gradlew test
./gradlew shadowJar
```

The shaded plugin jar is written to:

```text
build/libs/paper-web-console-<version>.jar
```

This project uses the Shadow plugin and produces a single plugin jar with runtime dependencies bundled inside it.

## Release Automation

Pushes to `main` now create a GitHub release automatically through [.github/workflows/release.yml](.github/workflows/release.yml).

The workflow behavior is:

- it runs on every push to `main`
- it finds the latest semantic version tag in the repository
- it bumps the minor version and resets patch to `0`
- it builds `build/libs/paper-web-console-<version>.jar`
- it publishes a GitHub release with generated notes and uploads that jar

Examples:

- if the latest semver tag is `v0.1.0`, the next push to `main` releases `v0.2.0`
- if the latest semver tag is `v0.2.0`, the next push to `main` releases `v0.3.0`

The current non-semver tag `release` is ignored by the workflow, so the next automated release will start from `0.2.0` unless you create a semantic version tag first.

If you rerun the workflow for a commit that already has a semver tag, it will detect that and skip creating a second release.

### If the Gradle wrapper is incomplete

Some checkouts may be missing `gradle-wrapper.jar`. If that happens, use a modern local Gradle installation and regenerate the wrapper or build directly with that Gradle version.

Example:

```bash
gradle --version
gradle wrapper --gradle-version 8.10.2
./gradlew shadowJar
```

If you only need an artifact immediately:

```bash
gradle shadowJar
```

Use Java 21 for all compile and test work. The build is configured with `options.release = 21`.

If Gradle reports that it cannot find a Java 21 toolchain, your shell is likely using a JRE or the wrong `JAVA_HOME`. Point `JAVA_HOME` at a Java 21 JDK and retry:

```bash
export JAVA_HOME=/path/to/jdk-21
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew test
./gradlew shadowJar
```

On Linux, if `java -version` works but Gradle still cannot find the toolchain, resolve the real JDK path and export that exact directory:

```bash
readlink -f "$(which java)"
# example output: /usr/lib/jvm/java-21-openjdk-amd64/bin/java

export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew test
./gradlew shadowJar
```

This repository also tells Gradle to look at `JAVA_HOME` explicitly through `gradle.properties`, so once `JAVA_HOME` points at a Java 21 JDK, the wrapper should use it.

## Install On A Paper Server

1. Build the shaded jar.
2. Copy `build/libs/paper-web-console-<version>.jar` into your server `plugins/` directory.
3. Start or restart the Paper server.
4. Watch the server log for the web console URL and first-run setup token.

On successful startup the plugin logs a line like:

```text
[PaperWebConsole] Web console listening on http://0.0.0.0:28765
```

On first run it also logs a setup URL like:

```text
http://0.0.0.0:28765/setup?token=...
```

Open that URL once to create the shared admin password.

## Access Model

By default the web server binds to:

```text
0.0.0.0:28765
```

That means:

- the web server listens on all network interfaces on port `28765`
- you can reach it from the server machine with `http://127.0.0.1:28765`
- other LAN devices can use the server's LAN IP unless a firewall blocks the port

If you want LAN access, edit the generated server config at:

```text
plugins/PaperWebConsole/config.yml
```

Example:

```yml
bindAddress: "0.0.0.0"
port: 28765
```

Then restart the server and allow the port through any local firewall.

## Security Notes

This plugin is intentionally conservative, but it is not designed to be internet-safe.

- HTTP only by design
- default bind address is `0.0.0.0`
- single shared admin password
- password hash only, never plaintext
- setup uses a one-time token with expiration
- session cookie is `HttpOnly` and `SameSite=Strict`
- sessions are bound to client IP
- login attempts are rate-limited per IP
- web-issued commands are logged with client IP context

Treat reverse-proxy support, public exposure, and HTTPS termination as security-sensitive changes rather than routine setup.

## Admin Command

The plugin registers:

```text
/webconsole <status|reload|reset-auth>
```

Permission:

```text
webconsole.admin
```

Subcommands:

- `status`: show the current bind address, port, auth state, active sessions, and buffered line count
- `reload`: reload plugin configuration by rebuilding the runtime
- `reset-auth`: clear auth state and print a fresh setup URL to the server console

## Configuration

Default config keys:

- `bindAddress`
- `port`
- `historyLimit`
- `sessionHours`
- `setupTokenTtlMinutes`
- `loginRateLimitWindowMinutes`
- `loginRateLimitMaxAttempts`
- `ui.showTimestamps`
- `ui.maxBufferedLines`
- `ui.defaultWrapMode`

Default resource file:

- [src/main/resources/config.yml](/home/dimitarbez/Dev/mc-web-cli/src/main/resources/config.yml)

The generated runtime config lives under your server's plugin data folder:

```text
plugins/PaperWebConsole/config.yml
```

## HTTP And WebSocket Contract

HTTP routes:

- `GET /analytics` (signed-in workspace)
- `GET /api/analytics?days=7|30|90` (aggregate report, private/no-store)
- `GET /api/analytics/rankings?days=7|30|90` (admin-only names and positive scores, private/no-store)

- `GET /`
- `GET /players` (authenticated Players page)
- `GET /api/players` and `GET /api/players/{uuid}` (authenticated directory and history)
- `GET /login`
- `GET /setup`
- `GET /api/status`
- `POST /api/auth/login`
- `POST /api/auth/logout`
- `POST /api/setup`

WebSocket endpoint:

- `WS /ws/console`

Client-to-server WebSocket messages:

- `type = "ping"`
- `type = "command"`

Server-to-client WebSocket messages:

- `type = "history"`
- `type = "log"`
- `type = "status"`
- `type = "error"`

## Development Notes

### Runtime architecture

- `WebConsolePlugin` is the composition root
- `LogTailer` preloads and tails `logs/latest.log`
- `ConsoleLineParser` normalizes log lines into `ConsoleEntry`
- `ConsoleBuffer` stores bounded in-memory history
- `WebConsoleServer` serves the static UI and WebSocket endpoint
- `AuthManager` handles setup, password verification, sessions, and login throttling

### Important behavior

- Bukkit command dispatch must stay on the main server thread
- console history must remain bounded in memory
- browser and backend message contracts must stay in sync
- static assets are bundled inside the plugin jar; there is no frontend build pipeline

### Tests

Current unit tests cover:

- password hashing
- session registry behavior
- login rate limiting
- console line parsing

Run them with:

```bash
./gradlew test
```

## Repository Layout

```text
build.gradle.kts                         Build configuration and dependencies
settings.gradle.kts                      Gradle project name and plugin management
src/main/java/dev/dimo/paperwebconsole   Plugin source
src/main/resources/config.yml            Default plugin config
src/main/resources/plugin.yml            Paper plugin metadata
src/main/resources/web                   Bundled static web UI
src/test/java/dev/dimo/paperwebconsole   Unit tests
AGENTS.md                                Repository guide for coding agents
```

## Suggested Local Verification

When your environment supports it:

1. Run `./gradlew test`
2. Run `./gradlew shadowJar`
3. Drop the jar into a Paper test server
4. Verify first-run setup
5. Verify login and logout
6. Verify history preload and live streaming
7. Verify command dispatch and audit logging
8. Verify `/webconsole reload` and `/webconsole reset-auth`
