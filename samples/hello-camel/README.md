# hello-camel: Camel routes in a Java OSGi bundle

For routes that are easier to write in Java than in YAML. `build.sh` compiles
`src/` against the jars in `plugins/` (run `java Bootstrap.java` first) and packages
`target/com.example.hellocamel_1.0.0.jar`. Copy that jar to `routes/`: it is installed and started
at once, and updated when the file changes.

```sh
samples/hello-camel/build.sh
cp samples/hello-camel/target/com.example.hellocamel_1.0.0.jar routes/
```
