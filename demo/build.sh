#!/bin/bash
# Build the live demo: JBend, JBGame and the 2018 game server in one classes
# directory. The other repositories are expected next to JBend:
#
#   somewhere/JBend      (this repository)
#   somewhere/JBGame     https://github.com/kanetempleton/JBGame
#   somewhere/TCPServer  https://github.com/kanetempleton/TCPServer
#   somewhere/client     https://github.com/kanetempleton/client
#
# Set JBGAME_DIR, TCPSERVER_DIR or CLIENT_DIR if yours live elsewhere.
set -e
cd "$(dirname "$0")"
JBEND=..
JBGAME="${JBGAME_DIR:-../../JBGame}"
TCPSERVER="${TCPSERVER_DIR:-../../TCPServer}"
CLIENT="${CLIENT_DIR:-../../client}"
for d in "$JBGAME/universe/src" "$TCPSERVER/src" "$CLIENT/web"; do
    if [ ! -d "$d" ]; then
        echo "Missing $d. Clone JBGame, TCPServer and client next to JBend (see the comment at the top of this script)."
        exit 1
    fi
done
LIB="$JBEND/universe/res/lib/mysql-connector-java-8.0.19/mysql-connector-java-8.0.19.jar"
rm -rf build
mkdir -p build/classes
javac --release 11 -nowarn -d build/classes -cp "$LIB" \
    $(find "$JBEND/universe/src" "$JBGAME/universe/src" "$TCPSERVER/src" -name '*.java')
# The config mounts the other repositories' web files through these links.
ln -sfn "$(cd "$JBGAME/universe/res/front" && pwd)" build/jbgame
ln -sfn "$(cd "$CLIENT/web" && pwd)" build/game2018
ln -sfn "$(cd "$JBEND/docs" && pwd)" build/docs
echo "Demo built. Start it with ./run.sh"
