#!/bin/bash
# Run the application described by universe/config/application.conf.
# Any argument is passed on as the path of a different config file.
set -e
cd "$(dirname "$0")"
[ -f JBend.jar ] || ./build.sh
cd universe
if [ ! -f config/application.conf ] && [ $# -eq 0 ]; then
    cp config/application.conf.example config/application.conf
    echo "Created universe/config/application.conf from the example."
fi
exec java -cp "../JBend.jar:res/lib/mysql-connector-java-8.0.19/mysql-connector-java-8.0.19.jar" com.Main "$@"
