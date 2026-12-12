# container-runtime Specification

## Purpose
Run a local Equinox OSGi container with Apache Camel that hosts mock backends for TIBCO BW unit tests, in the foreground with a console or detached with SSH access.

## Requirements

### Requirement: Foreground start with console
`start.sh` without arguments SHALL start Equinox in the foreground with the configuration in `configuration/` and an interactive Gogo console on the terminal. Extra arguments SHALL be passed to the Equinox launcher.

#### Scenario: Start in the foreground
- **WHEN** the user runs `./start.sh`
- **THEN** Equinox starts with `-configuration configuration -console` and the `osgi>` prompt accepts Gogo commands

### Requirement: Detached start
`start.sh -d` SHALL start Equinox in the background without reading stdin, write its process id to `var/equinox.pid` and its output to `var/equinox.out`. It SHALL refuse to start a second instance while the process in `var/equinox.pid` is running.

#### Scenario: Start detached
- **WHEN** the user runs `./start.sh -d` and no instance is running
- **THEN** Equinox runs in the background with `gosh.args=--nointeractive`, `var/equinox.pid` holds its process id, and the script prints how to connect

#### Scenario: Already running
- **WHEN** the user runs `./start.sh -d` while the process in `var/equinox.pid` is alive
- **THEN** the script prints that Equinox is already running and exits with status 1

### Requirement: Stop
`stop.sh` SHALL stop the instance in `var/equinox.pid` with SIGTERM, wait up to 30 seconds, then kill it with SIGKILL, and remove `var/equinox.pid`.

#### Scenario: Normal stop
- **WHEN** the user runs `./stop.sh` and Equinox exits within 30 seconds
- **THEN** the script prints "Equinox stopped" and removes `var/equinox.pid`

#### Scenario: Not running
- **WHEN** the user runs `./stop.sh` and no instance is running
- **THEN** the script prints "Equinox is not running", removes a stale `var/equinox.pid` and exits with status 1

### Requirement: SSH console
The container SHALL offer the Gogo console over SSH on `localhost:2222`, authenticating only with public keys listed in `configuration/ssh/authorized_keys`, with its host key kept in `configuration/ssh/hostkey.ser`.

#### Scenario: Connect over SSH
- **WHEN** a user whose public key is in `configuration/ssh/authorized_keys` runs `ssh -p 2222 localhost`
- **THEN** they get the Gogo console of the running container

#### Scenario: Remote connection refused
- **WHEN** a client on another machine connects to port 2222
- **THEN** the connection is refused, because the server listens on localhost only

### Requirement: Framework keeps running without an application
The container SHALL run without an Eclipse application and SHALL NOT shut down when no application or console is active.

#### Scenario: Detached run stays up
- **WHEN** Equinox is started detached
- **THEN** it keeps running until it is stopped with `stop.sh` or a console command

### Requirement: Bundles and start levels
The bundles listed in `osgi.bundles` in `configuration/config.ini` SHALL be installed at start, including Camel core, the XML and YAML DSLs, camel-jdbc, camel-jms, camel-netty-http, camel-jsonpath, SLF4J 2 with slf4j-simple, Felix ConfigAdmin and Felix FileInstall. Bundles installed later SHALL get start level 5 by default, so they start after the logging, Camel and deployer bundles.

#### Scenario: Camel available after start
- **WHEN** Equinox has started
- **THEN** `lb camel` lists the Camel bundles as Active

#### Scenario: Logging works for late bundles
- **WHEN** a bundle installed from the console or a drop folder logs through SLF4J after a restart
- **THEN** its messages go to the slf4j-simple output, not to a no-operation logger
