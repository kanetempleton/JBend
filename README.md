# JBend

[![CI](https://github.com/kanetempleton/JBend/actions/workflows/ci.yml/badge.svg)](https://github.com/kanetempleton/JBend/actions/workflows/ci.yml)

A Java backend written from the socket up. No Spring, no Netty, no servlet container: JBend has its own
non-blocking socket server, its own HTTP and WebSocket implementations, a database layer with callback
queries, accounts and sessions, an operator console, and a small config language that ties them together.

I wrote it between 2020 and 2022 to find out what a framework does for you by building one, and used it for a
multiplayer game and a repair shop's ticketing system. Version 2.0 is the release that starts entirely from a
config file and is fit to leave running on the internet.

- **Documentation:** https://kanetempleton.com/JBend/docs/
- **Live demo:** https://kanetempleton.com/JBend/demo/ (one JBend process serving two multiplayer games)
- **Project page:** https://kanetempleton.com/jbend

## An application is a config file

`com.Main` is two lines. What runs is decided by `config/application.conf`:

```
app-id:shop

dataserver:
source env:DB_DSN

login:
sessions 7d

webserver:
listen 8080
home res/front
handler com.shop.Site
upgrade /ws 8081

websocket:
listen 8081
bind 127.0.0.1
handler com.shop.LiveUpdates

app:
class com.shop.NightlyReport
```

Each block becomes a thread. They start in order, each waiting for the one before to be ready, so the web
server never takes a request before the database is connected. A line JBend does not understand stops the
startup with its line number. Full reference:
[Configuration](https://kanetempleton.com/JBend/docs/configuration.html).

## Quick start

Needs a JDK, version 11 or newer. Nothing else.

```sh
git clone https://github.com/kanetempleton/JBend
cd JBend
./init.sh      # creates universe/config/application.conf and builds
./run.sh       # http://localhost:8080
```

Type `status` into the terminal to see what is running, `help` for the other commands.

## Writing code for it

Application code extends JBend's protocols and is named in the config with `handler`.

A page with logic:

```java
public class Site extends HTTP {
    public Site(String home, int port) { super(home, port); }

    @Override
    public Response handle(ServerConnection c, Request req) {
        if (req.path.equals("/hello"))
            return Response.text("Hello, " + req.param("name", "world") + "!");
        return null;                       // not mine: fall through to routes and static files
    }
}
```

A WebSocket endpoint:

```java
public class Chat extends WebSocket {
    public Chat(int port) { super(port); }

    @Override
    public void processCustomMessage(ServerConnection c, String message) {
        getServer().broadcast((c.getUser() != null ? c.getUser() : "guest") + ": " + message);
    }
}
```

A database query. It is queued, runs on the database thread, and `done()` is called with the result, so
nothing blocks while MySQL works:

```java
new ServerQuery(c, "SELECT x, y FROM players WHERE username = ?", name) {
    public void done() {
        if (responseSize() == 0) { c.sendMessage("no such player"); return; }
        c.sendMessage("pos:" + value("x") + "," + value("y"));
    }
};
```

## What is in it

| Piece | Notes |
|---|---|
| Server core | One thread and one NIO selector per port. Per-connection read buffers and write queues, so partial reads, large responses and slow clients are handled once, for every protocol. |
| HTTP | HTTP/1.1 with keep-alive. Static files confined to their directory, routes, mounts, page variables, cookies, a `handle` hook with `Request`/`Response`, deferred responses for database-backed pages. |
| WebSocket | RFC 6455 by hand: handshake, masking, fragmentation, frames of any size, ping/pong, close, origin checks. |
| TCP | Line-based out of the box, or your own framing by extending `Protocol`. |
| Bridge | WebSocket in, TCP out. Puts a plain TCP server in a browser without changing it. |
| Proxy | Routes connections to local ports by `Host` header. |
| Database | MySQL/MariaDB. One thread, one queue, prepared statements, automatic reconnect. |
| Accounts | Registration, login, sessions, lockout, bans. PBKDF2 password hashes; session tokens stored hashed. A JSON API at `/api/login` and friends. |
| CRUD | Experimental object-to-table mapping with automatic schema updates. |
| Console | Operator commands in the terminal (`status`, `connections`, `kick`, `ban`, `mysql ...`) and your own. |
| Config | A lexer, parser and interpreter for `application.conf`, with values from environment variables. |

About 8,100 lines of Java, comments included. The only dependency is the MySQL JDBC driver, which is included.

## Tests

```sh
./build.sh test        # build, then run the tests
./build.sh coverage    # the same, with a JaCoCo report in build/coverage/html
```

About 440 JUnit 5 tests, 7,100 lines, covering 96% of the lines in `universe/src`. Most of them start real servers on
spare ports and talk to them over sockets the way clients do: HTTP requests split across packets, pipelined and
malformed; WebSocket frames of every length, fragmented, unmasked and oversized, plus the JDK's own WebSocket client
as a second opinion; the bridge, the proxy, connection limits, kicks and floods. The launcher is tested by running
`com.Main` on config files, good and bad.

The database, account and CRUD tests need MySQL or MariaDB. They are skipped unless `JBEND_TEST_DSN` names a
database they may empty:

```sh
JBEND_TEST_DSN='root:password@tcp(127.0.0.1:3306)/jbend_test' ./build.sh test
```

JUnit and JaCoCo are downloaded into `build/lib` on the first run and checked against pinned SHA-256 sums; nothing
needs installing. [GitHub Actions](.github/workflows/ci.yml) runs the whole suite on every push: Java 11, 17, 21 and
25 against MySQL 8.4 and MariaDB 11.4, and on macOS. The live demo deploys only commits that pass.

## Repository layout

```
build.sh, run.sh, init.sh     build, test, run, first-time setup
universe/config/              application.conf.example, routes.cfg, version.conf
universe/res/front/           the default web root
universe/src/com/             the source
universe/test/com/            the tests
.github/workflows/ci.yml      CI: the tests on every push
demo/                         the live demo: config, pages, build script, systemd unit
docs/                         the documentation site (./build.sh docs adds the API reference)
```

## The live demo

`demo/` is the application behind https://kanetempleton.com/JBend/demo/. Its
[config file](demo/config/application.conf) starts, in one process:

- a web server for the demo page, both game clients and these docs;
- [ByteMon](https://github.com/kanetempleton/JBGame) (2021, as JBGame), a multiplayer creature-battling game: a WebSocket handler and a game loop;
- my [2018 game server](https://github.com/kanetempleton/TCPServer), which speaks a packet format of its own over TCP,
  running as a thread, with a WebSocket bridge in front so the
  [browser port of its client](https://github.com/kanetempleton/client) can reach it.

To run it yourself, clone the four repositories side by side and:

```sh
cd JBend/demo
./build.sh
DB_DSN='user:password@tcp(localhost:3306)/database' ./run.sh     # http://localhost:8090
```

## Built on JBend

- **ByteMon (JBGame)**: https://github.com/kanetempleton/JBGame
- **rz-main**: the repair-ticket system I built at RZ Tech & Web. https://github.com/kanetempleton/rz-main

## Version history

- **2.0** (2026): startup from configuration; rebuilt network core, HTTP, WebSocket, database and login layers.
  [What changed and why](https://kanetempleton.com/JBend/docs/upgrading.html).
- **1.4** (2022): configuration language begun.
- **1.3**: proxy server. **1.2**: CRUD and schema checking. **1.1**: usable as a jar by other projects.
- **1.0** (2020): TCP, HTTP and WebSocket servers, database, login.

The 2020 development notes are still served by the default web root, under `/dev`.
