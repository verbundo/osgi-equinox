#!/bin/sh
# Builds the mock support bundle into ../plugins/.
set -e
cd "$(dirname "$0")"
CP=$(ls ../plugins/*.jar | grep -v local.mocks_ | tr '\n' ':')
rm -rf target && mkdir -p target/classes
javac --release 25 -cp "$CP" -d target/classes $(find src -name '*.java')
jar --create --file ../plugins/local.mocks_1.0.0.jar --manifest META-INF/MANIFEST.MF -C target/classes .
echo "Built ../plugins/local.mocks_1.0.0.jar"
