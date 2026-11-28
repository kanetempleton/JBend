#!/bin/bash
# First-time setup: create the config file from the example and build.
set -e
cd "$(dirname "$0")"
if [ -f universe/config/application.conf ]; then
    echo "universe/config/application.conf already exists; leaving it alone."
else
    cp universe/config/application.conf.example universe/config/application.conf
    echo "Created universe/config/application.conf"
fi
./build.sh
echo "Run ./run.sh and open http://localhost:8080"
