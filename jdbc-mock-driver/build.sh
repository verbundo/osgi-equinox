#!/bin/sh
# Builds dist/jdbc-mock-driver.jar: a dependency-free JDBC driver (Java 8+) for BW or any JDBC client.
set -e
cd "$(dirname "$0")"
rm -rf target && mkdir -p target/classes dist
javac --release 8 -Xlint:-options -d target/classes $(find src -name '*.java')
cp -r resources/* target/classes/
printf 'Main-Class: local.jdbcmock.Sql\n' > target/manifest.txt
jar --create --file dist/jdbc-mock-driver.jar --manifest target/manifest.txt -C target/classes .
echo "Built dist/jdbc-mock-driver.jar"
