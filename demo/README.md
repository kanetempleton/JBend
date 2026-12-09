# The JBend live demo

This directory is the application running at https://kanetempleton.com/JBend/demo/.

It is an ordinary JBend application: [config/application.conf](config/application.conf) describes everything it
starts. What makes it a demo is what it starts: two games from two other repositories, in one Java process.

| Part | From | How it is wired in |
|---|---|---|
| Demo page, live status | `pages/` here | the `webserver` block |
| ByteMon (2021, as JBGame) | [kanetempleton/JBGame](https://github.com/kanetempleton/JBGame) | a `websocket` block with JBGame's handler, an `app` block for its game loop, its client mounted at `/jbgame` |
| The Floor Is Lava (2018) server | [kanetempleton/TCPServer](https://github.com/kanetempleton/TCPServer) | an `app` block runs it as a thread on TCP port 10018; a `bridge` block lets browsers reach it |
| The Floor Is Lava browser client | [kanetempleton/client](https://github.com/kanetempleton/client) (`web/`) | mounted at `/game2018` |
| Documentation | `../docs` | mounted at `/docs` |

## Run it

Clone the four repositories next to each other, then:

```sh
./build.sh
DB_DSN='user:password@tcp(localhost:3306)/database' ./run.sh
```

Open http://localhost:8090. The database is any MySQL or MariaDB database the user can create tables in; JBend
keeps to tables named `jbend_*` and `jbgame_*`. Without a reachable database the demo still starts and guests can
play ByteMon; accounts, saved positions and saved ByteMon need it. The Floor Is Lava (the 2018 game) keeps its accounts and records in files under `data/game2018`.

## Ports

Everything listens on 127.0.0.1 only.

| Port | What |
|---|---|
| 8090 | HTTP. The only one a reverse proxy needs to reach; it forwards the two WebSocket paths itself. |
| 8091 | ByteMon's WebSocket (`/ws/jbgame`) |
| 8092 | WebSocket-to-TCP bridge (`/ws/game2018`) |
| 10018 | The 2018 server, plain TCP |

## As a service

[jbend-demo.service](jbend-demo.service) is the systemd unit used on kanetempleton.com.

## Deploying

The server deploys itself. [jbend-autodeploy.timer](jbend-autodeploy.timer) runs
[autodeploy.sh](autodeploy.sh) every minute: it fetches the four repositories from GitHub, and if any of them has
new commits it fast-forwards them, runs `./build.sh` and restarts `jbend-demo`. So a `git push` to JBGame,
TCPServer or client is live within about a minute.

JBend's commits wait for [CI](../.github/workflows/ci.yml): the script asks GitHub for the commit's check runs and
deploys it only once they have all passed, a few minutes after the push. A commit whose checks fail is never
deployed; the demo stays on the last good one until a newer commit passes. (The script needs `curl` and `python3`,
which Debian has.) A failed build also leaves the running demo as it was, and `journalctl -u jbend-autodeploy` shows
what each run did.
