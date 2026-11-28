#!/bin/bash
# Run the live demo. Needs DB_DSN in the environment, for example
#   DB_DSN='user:password@tcp(localhost:3306)/database' ./run.sh
# (the same variable, in the same format, that kanetempleton.com's Go server uses).
set -e
cd "$(dirname "$0")"
[ -d build/classes/com ] || ./build.sh
mkdir -p data/game2018
exec java -Xmx256m -Dgame2018.port=10018 -Dgame2018.bind=127.0.0.1 -Dgame2018.data=data/game2018 -cp "build/classes:../universe/res/lib/mysql-connector-java-8.0.19/mysql-connector-java-8.0.19.jar" com.Main "$@"
