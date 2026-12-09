#!/bin/sh
# Compiles the example against the jars in ../../plugins and packages it as an OSGi bundle.
set -e
cd "$(dirname "$0")"
CP=$(ls ../../plugins/*.jar | tr '\n' ':')
rm -rf target && mkdir -p target/classes
javac --release 17 -cp "$CP" -d target/classes $(find src -name '*.java')
jar --create --file target/com.example.hellocamel_1.0.0.jar --manifest META-INF/MANIFEST.MF -C target/classes .
echo "Built target/com.example.hellocamel_1.0.0.jar"
