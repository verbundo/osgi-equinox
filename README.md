# Equinox mock container

An Equinox OSGi container with Apache Camel for mocking the backends that TIBCO BW processes call
in unit tests: REST and SOAP over HTTP, JDBC (through a mock JDBC driver), JMS and IBM MQ.
See [samples/README.md](samples/README.md) for how mocks work and for samples, one folder each.

## Requirements

- A **JDK 25** (a JRE is not enough: the bootstrap compiles the project's own bundles).
  On a machine without admin rights, unzip a JDK (for example Eclipse Temurin) into your user folder
  and put its `bin` folder first in `PATH`. Or set the variable `EQUINOX_JAVA_HOME` to the JDK folder:
  `start.cmd` and `start.sh` then use that JDK, which leaves an older Java in `PATH` for BW alone.
- Access to Maven Central or to a company mirror of it, the first time only.

## Setup after cloning

The third-party bundles (Equinox, Felix, Camel, Spring, Netty and others, about 30 MB) are not in git.
[plugins.lock](plugins.lock) lists them with their Maven coordinates and SHA-256 checksums, and
[Bootstrap.java](Bootstrap.java) downloads them:

```sh
java Bootstrap.java
```

It:

- downloads the jars in `plugins.lock` into `plugins/` and checks each checksum;
- turns the Spring jars into OSGi bundles (they are published as plain jars);
- builds `plugins/local.routes.deployer_1.0.0.jar` and `plugins/local.mocks_1.0.0.jar`, and builds
  `jdbc-mock-driver/dist/jdbc-mock-driver.jar` for BW.

- creates `bootstrap.properties`, where you choose the **features** to install: `rest`, `soap`, `xml`,
  `swift`, `jdbc`, `ems`, `mq`. Their routes and response files are copied from `samples/` into
  `routes/`, `mocks/` and `etc/`. See [Features](samples/README.md#features).

Jars already present with the right checksum are not downloaded again, so running it again after a
`git pull` only fetches what changed. Then start the container:

```sh
./start.sh        # foreground, with a console
./start.sh -d     # detached; ./stop.sh stops it
```

Check that it answers: `curl http://localhost:8181/hello/world` returns `{"greeting": "Hello, world!"}`
from the starter mock in `routes/hello-mock.camel.yaml`. To switch on more mocks, choose features:

```sh
java Bootstrap.java features --features rest,soap   # or edit bootstrap.properties, then: java Bootstrap.java features
```

With `EQUINOX_JAVA_HOME` set, run the bootstrap as `"$EQUINOX_JAVA_HOME/bin/java" Bootstrap.java`.

On Windows (no WSL or admin rights needed):

```bat
java Bootstrap.java
start.cmd         &rem foreground, with a console
start.cmd -d      &rem detached, without a window; stop.cmd stops it
```

With `EQUINOX_JAVA_HOME` set, run the bootstrap as `"%EQUINOX_JAVA_HOME%\bin\java" Bootstrap.java`.
`start.cmd -d` runs Java in a hidden window and writes its output to `var\equinox.out`. `stop.cmd`
ends the process at once: Windows has no polite stop signal for a process without a window. That is
harmless here; for a clean stop, type `shutdown` in the SSH console instead.

### Other commands

| Command | What it does |
|---|---|
| `java Bootstrap.java features` | list the features; install the chosen ones and remove the others (`--features a,b` to choose) |
| `java Bootstrap.java download` | only download the bundles |
| `java Bootstrap.java build` | only build the local bundles and the JDBC driver, after changing their source |
| `java Bootstrap.java check` | list missing or changed jars, and jars not in `plugins.lock`; exit code 1 if any |
| `java Bootstrap.java package` | build `dist/equinox-mocks.zip` with everything included, for a machine without repository access |
| `java Bootstrap.java --help` | all commands and options |

Options:

- `--repo <url>`, or the `BOOTSTRAP_REPO` environment variable: download from a company Nexus or
  Artifactory mirror instead of Maven Central. With `BOOTSTRAP_REPO_USER` and
  `BOOTSTRAP_REPO_PASSWORD` set, the requests use basic authentication.
- `--prune`: delete jars in `plugins/` that `plugins.lock` no longer lists, after an upgrade.
- `--force`: download everything again.
- `--features <a,b>`: the features to install, saved in `bootstrap.properties`.
- `--overwrite`: replace the copies of feature files that you changed in `routes/` and `mocks/`.

The operating system's proxy settings are used. To set a proxy explicitly:
`java -Dhttps.proxyHost=proxy.example.com -Dhttps.proxyPort=8080 Bootstrap.java`.

### Adding or upgrading a bundle

1. Add or change its line in `plugins.lock`: the file name in `plugins/`, the Maven coordinates, the
   SHA-256 of the published jar and, for a plain (non-OSGi) jar, `wrap`. The file name must be
   `<name>_<version>.jar`, because `configuration/config.ini` refers to bundles by `<name>`.
   The checksum: `curl -s <repo>/<group path>/<artifact>/<version>/<artifact>-<version>.jar | sha256sum`.
   A vendor jar that is in no public repository (such as the TIBCO EMS client in
   `thirdparties/tibcoems`) gets `file:<path in the project>` instead of the coordinates. It is
   skipped with a warning where the file is missing. A jar that adds classes to a package of another bundle gets `wrap:<host>`
   instead of `wrap`: it becomes a fragment of the bundle `<host>` (like the EMS admin API).
2. For a new bundle, add it to `osgi.bundles` in `configuration/config.ini`.
3. Run `java Bootstrap.java --prune` and start the container to check it resolves.

## What is in git

| Path | Content |
|---|---|
| `Bootstrap.java`, `plugins.lock` | setup |
| `start.sh`, `stop.sh`, `start.cmd`, `stop.cmd` | start and stop the container (Linux/macOS, Windows) |
| `configuration/config.ini` | Equinox configuration: bundles, SSH console, FileInstall |
| `etc/` | bundle configuration (ConfigAdmin `.cfg` files) |
| `routes/`, `mocks/` | Camel route files (deployed at start, and again whenever they change) and response files: only the starter mock `hello-mock` is in git, the rest are copies of features |
| `samples/` | one folder per sample: documentation plus its `routes/`, `mocks/` and `etc/` files; `samples/features.properties` groups them into features |
| `deployer/`, `mocks-support/`, `jdbc-mock-driver/` | source of the project's own bundles and of the JDBC driver |
| `docker/ibm-mq/` | a local IBM MQ for testing MQ activities |
| `openspec/` | specifications |

Not in git: `plugins/`, `bootstrap.properties` and the feature copies in `routes/`, `mocks/` and `etc/`, runtime state (`configuration/` except `config.ini`, and everything in `var/`:
`equinox.out`, `equinox.pid`, `recordings/`, `logs/`), settings that differ per machine (`etc/local.jms-*.cfg`, `etc/camel.routes.*.cfg`), build output and the MQ passwords in `docker/ibm-mq/secrets/`.
The SSH console needs your public key in `configuration/ssh/authorized_keys` on each machine.
It accepts **RSA keys only** (`ssh-keygen -t rsa -b 4096`), with no password login. One line it
cannot read, such as an `ssh-ed25519` key or a file saved as UTF-16 by PowerShell, makes it reject the
whole file. The file is read at every login, so no restart is needed after editing it.
If you also have an `ed25519` key, ssh may offer it first and the console then drops the connection
("EdDSA provider not supported" in `var/equinox.out`). Offer only the RSA key:
`ssh -o IdentitiesOnly=yes -i ~/.ssh/id_rsa -p 2222 localhost`, or put this in `~/.ssh/config`
(`%USERPROFILE%\.ssh\config` on Windows) and connect with `ssh equinox`:

```
Host equinox
    HostName localhost
    Port 2222
    IdentityFile ~/.ssh/id_rsa
    IdentitiesOnly yes
```
