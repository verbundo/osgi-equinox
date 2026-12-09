#!/bin/sh
# Builds the routes deployer bundle into ../plugins/ (Java 25: uses the java.lang.classfile API).
set -e
cd "$(dirname "$0")"
CP=$(ls ../plugins/*.jar | grep -v local.routes.deployer | tr '\n' ':')
rm -rf target && mkdir -p target/classes
javac --release 25 -cp "$CP" -d target/classes $(find src -name '*.java')
jar --create --file ../plugins/local.routes.deployer_1.0.0.jar --manifest META-INF/MANIFEST.MF -C target/classes .
echo "Built ../plugins/local.routes.deployer_1.0.0.jar"
