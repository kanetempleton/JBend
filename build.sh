#!/bin/bash
# Build JBend.
#   ./build.sh          compile universe/src into universe/out and package JBend.jar
#   ./build.sh test     build, then run the JUnit tests in universe/test
#   ./build.sh coverage the tests again, with a JaCoCo coverage report in build/coverage
#   ./build.sh docs     generate the API reference into docs/api (needs javadoc)
#   ./build.sh clean    remove everything this script creates
#
# The tests need nothing installed: JUnit and JaCoCo are downloaded into build/lib
# the first time and checked against the SHA-256 sums below. Tests that need MySQL
# or MariaDB run when JBEND_TEST_DSN names an empty database you don't mind losing:
#   JBEND_TEST_DSN='root:password@tcp(127.0.0.1:3306)/jbend_test' ./build.sh test
set -e
cd "$(dirname "$0")"
LIB=universe/res/lib/mysql-connector-java-8.0.19/mysql-connector-java-8.0.19.jar
MAVEN=https://repo1.maven.org/maven2
JUNIT=junit-platform-console-standalone-1.14.5.jar
JUNIT_SHA256=beab16fb1a3e7d474e5831a9d6411f31c2e6f58b3b3330e4fd6dd84a296211fb
JACOCO_AGENT=org.jacoco.agent-0.8.16-runtime.jar
JACOCO_AGENT_SHA256=37ae2f374ad77e85c59c6e5b46565226c3ac3cb460ac19de0bcb844ac2f43e33
JACOCO_CLI=org.jacoco.cli-0.8.16-nodeps.jar
JACOCO_CLI_SHA256=1f2a806225623fbd9f53d1ee0e42a6975323de0adebe01c12fc464ed147d756a

compile() {
    rm -rf universe/out
    mkdir -p universe/out
    javac --release 11 -nowarn -d universe/out -cp "$LIB" $(find universe/src -name '*.java')
    jar cfe JBend.jar com.Main -C universe/out com
    echo "Built universe/out and JBend.jar"
}

# fetch <file> <path in Maven Central> <sha256>
fetch() {
    mkdir -p build/lib
    if [ ! -f "build/lib/$1" ]; then
        echo "Downloading $1"
        curl -fsSL --retry 5 --retry-delay 3 --retry-all-errors -o "build/lib/$1.part" "$MAVEN/$2/$1"
        mv "build/lib/$1.part" "build/lib/$1"
    fi
    if command -v sha256sum >/dev/null; then sum=$(sha256sum "build/lib/$1"); else sum=$(shasum -a 256 "build/lib/$1"); fi
    if [ "${sum%% *}" != "$3" ]; then
        rm -f "build/lib/$1"
        echo "build/lib/$1 does not match its checksum; deleted it. Run again to re-download."
        exit 1
    fi
}

# runtests [extra JVM options...]; leaves the JUnit exit code in $TEST_STATUS
runtests() {
    compile
    fetch "$JUNIT" org/junit/platform/junit-platform-console-standalone/1.14.5 "$JUNIT_SHA256"
    rm -rf build/test-classes build/test-results
    mkdir -p build/test-classes
    javac --release 11 -nowarn -d build/test-classes -cp "universe/out:$LIB:build/lib/$JUNIT" $(find universe/test -name '*.java')
    # Tests run from universe/, like the server does, so relative paths mean the same thing.
    cd universe
    set +e
    java "$@" -jar "../build/lib/$JUNIT" execute \
        --class-path "out:../build/test-classes:${LIB#universe/}" --scan-class-path ../build/test-classes \
        --reports-dir ../build/test-results --details "${JUNIT_DETAILS:-summary}" --disable-banner
    TEST_STATUS=$?
    set -e
    cd ..
}

case "${1:-}" in
clean)
    rm -rf universe/out JBend.jar docs/api build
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
test)
    runtests
    exit $TEST_STATUS
    ;;
coverage)
    fetch "$JACOCO_AGENT" org/jacoco/org.jacoco.agent/0.8.16 "$JACOCO_AGENT_SHA256"
    fetch "$JACOCO_CLI" org/jacoco/org.jacoco.cli/0.8.16 "$JACOCO_CLI_SHA256"
    rm -rf build/coverage
    runtests "-javaagent:../build/lib/$JACOCO_AGENT=destfile=../build/coverage/jacoco.exec"
    java -jar "build/lib/$JACOCO_CLI" report build/coverage/jacoco.exec --classfiles universe/out \
        --sourcefiles universe/src --name "JBend" --html build/coverage/html --csv build/coverage/coverage.csv --quiet
    awk -F, 'NR > 1 { lm += $8; lc += $9; bm += $6; bc += $7 }
        END { printf "Coverage: %.1f%% of lines (%d of %d), %.1f%% of branches. Report: build/coverage/html/index.html\n",
              100 * lc / (lm + lc), lc, lm + lc, 100 * bc / (bm + bc) }' build/coverage/coverage.csv
    exit $TEST_STATUS
    ;;
*)
    compile
    ;;
esac
