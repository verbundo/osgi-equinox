# kafka-topics Specification

## Purpose
Create the Kafka topics that BW processes and tests need on a broker run outside Equinox, from a file of `create topic` lines, without changing topics that exist.

## Requirements

### Requirement: Topics file
`etc/local.kafka.cfg` (PID `local.kafka`) SHALL name the broker with `bootstrap.servers` and a file with `topics` (relative to the Equinox folder, or absolute); every other key SHALL be passed to the Kafka AdminClient. The file SHALL hold one `create topic <name> [partitions=<n>] [replication-factor=<n>] [<config>=<value> ...]` line per topic, with `#` comment lines; other properties SHALL be topic configs. Without `partitions` or `replication-factor` the broker's defaults SHALL apply. Without `etc/local.kafka.cfg` nothing SHALL be done.

#### Scenario: Missing topic
- **WHEN** the file has `create topic CUSTOMER.EVENTS partitions=3` and the broker has no such topic
- **THEN** the topic is created with 3 partitions and `equinox.out` logs `Kafka: created topic CUSTOMER.EVENTS (partitions=3)`

### Requirement: Existing topics left alone
A topic that exists SHALL NOT be changed, even if its partitions or configs differ from the line. Nothing SHALL be deleted.

#### Scenario: Second run
- **WHEN** the file is applied again without changes
- **THEN** no topic is created and the summary counts every valid line as existing

### Requirement: When the file is applied
The file SHALL be applied at start, again whenever it or `etc/local.kafka.cfg` is modified, and every 30 seconds while the broker cannot be reached, logging the reason once.

#### Scenario: Broker starts later
- **WHEN** the broker is down at Equinox start and comes up later
- **THEN** the topics are created within 30 seconds of the broker being reachable

### Requirement: Errors per line
A line that is not `create topic`, with an invalid name or partition count, or that the broker rejects SHALL be logged with its line number and the reason and skipped; the other lines SHALL still run. Lines SHALL be checked before the broker is asked, and logged once the broker answers. Each run SHALL end with a summary of created, existing and failed lines.

#### Scenario: Wrong config value
- **WHEN** a line is `create topic X retention.ms=abc`
- **THEN** the log names the line and the broker's reason, and the next lines run
