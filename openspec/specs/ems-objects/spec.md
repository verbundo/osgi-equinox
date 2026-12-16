# ems-objects Specification

## Purpose
Create the TIBCO EMS objects that the mock routes and BW tests need (queues, topics, durables, connection factories, users, groups, permissions, bridges) on the server of a shared JMS connection, from a file of `tibemsadmin` commands, without changing objects that exist.

## Requirements

### Requirement: Objects file
The key `objects` in `etc/local.jms-<name>.cfg` SHALL name a file (relative to the Equinox folder, or absolute) of `tibemsadmin` commands, one per line, with `#` comment lines. The commands `create queue`, `create topic`, `create durable`, `create factory`, `create user`, `create group`, `add member`, `grant queue|topic` and `create bridge` SHALL be supported with the properties listed in `docs/samples/tibco-ems.md#ems-objects`. The admin API SHALL be used with `adminUser`/`adminPassword`, defaulting to the connection's user.

#### Scenario: Missing queue
- **WHEN** the file has `create queue ORDER.REQUEST` and the server has no such queue
- **THEN** the queue is created and `equinox.out` logs `EMS #ems: created queue ORDER.REQUEST`

### Requirement: Existing objects left alone
An object that exists SHALL NOT be changed, even if its properties differ from the line. A `grant` whose principal already has every listed permission, and an `add member` whose users are members already, SHALL do nothing. Nothing SHALL be deleted.

#### Scenario: Second run
- **WHEN** the file is applied again without changes
- **THEN** no object is created and the summary counts every line as existing

### Requirement: When the file is applied
The file SHALL be applied when the connection is created and again whenever the file is modified. While the server cannot be reached, it SHALL be retried every 30 seconds, logging the reason once.

#### Scenario: EMS starts later
- **WHEN** the EMS server is down at Equinox start and comes up later
- **THEN** the objects are created within 30 seconds of the server being reachable

### Requirement: Errors per line
A line with an unknown command or property, or one the server rejects, SHALL be logged with its line number and the reason and skipped; the other lines SHALL still run. Properties SHALL be checked before the server is asked. Each run SHALL end with a summary of created, existing and failed lines.

#### Scenario: Unknown property
- **WHEN** a line is `create queue X maxmsg=10`
- **THEN** the log names the line and `unknown property 'maxmsg' for a queue`, and the next lines run
