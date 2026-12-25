#!/bin/sh
set -eu

cd "$(dirname "$0")"
npm --prefix client ci
npm --prefix client run build
mvn -f server/pom.xml clean package
exec java -jar server/target/dumpythread-analyzer.jar "$@"
