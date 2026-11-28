#!/bin/bash
# Build JBend.
#   ./build.sh          compile universe/src into universe/out and package JBend.jar
#   ./build.sh docs     generate the API reference into docs/api (needs javadoc)
#   ./build.sh clean    remove everything this script creates
set -e
cd "$(dirname "$0")"
LIB=universe/res/lib/mysql-connector-java-8.0.19/mysql-connector-java-8.0.19.jar

case "${1:-}" in
clean)
    rm -rf universe/out JBend.jar docs/api
    echo "Clean."
    ;;
docs)
    rm -rf docs/api
    javadoc -quiet -Xdoclint:none -d docs/api -sourcepath universe/src -classpath "$LIB" \
        -windowtitle "JBend API" -doctitle "JBend API reference" \
        -header '<a href="../index.html" target="_top">JBend documentation</a>' \
        -subpackages com
    echo "API reference written to docs/api/index.html"
    ;;
*)
    rm -rf universe/out
    mkdir -p universe/out
    javac --release 11 -nowarn -d universe/out -cp "$LIB" $(find universe/src -name '*.java')
    jar cfe JBend.jar com.Main -C universe/out com
    echo "Built universe/out and JBend.jar"
    ;;
esac
