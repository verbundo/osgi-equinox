# Kafka

Equinox can create the Kafka topics that BW processes and tests need, on a broker you run yourself,
for example a local Kafka from the Apache distribution. Routes that consume from or produce to Kafka
are not part of this yet.

## Local broker

A single-node broker (KRaft, no ZooKeeper) from the Apache Kafka distribution, here
`~/tools/kafka_2.13-4.4.0`; it needs Java 17 or newer (`JAVA_HOME`):

```sh
cd ~/tools/kafka_2.13-4.4.0
bin/kafka-storage.sh format --standalone -t "$(bin/kafka-storage.sh random-uuid)" -c config/server.properties   # once
bin/kafka-server-start.sh -daemon config/server.properties      # listens on localhost:9092
bin/kafka-topics.sh --bootstrap-server localhost:9092 --list
bin/kafka-server-stop.sh
```

To connect over SSL with JKS keystores, see [kafka-ssl.md](kafka-ssl.md).

## Kafka topics

`etc/local.kafka.cfg` names the broker and a file of topics (relative to the Equinox folder, or
absolute). Without `etc/local.kafka.cfg`, Equinox does nothing with Kafka.

```properties
bootstrap.servers = localhost:9092
topics = etc/kafka-topics.conf
# any other key is a Kafka AdminClient property, e.g. security.protocol, sasl.mechanism, sasl.jaas.config
```

The topics file has one `create topic` line per topic; `#` starts a comment line:

```
create topic ORDER.EVENTS
create topic CUSTOMER.EVENTS    partitions=3 replication-factor=1
create topic ORDER.AUDIT        partitions=1 retention.ms=86400000
create topic PAYMENT.EVENTS     partitions=6 cleanup.policy="compact,delete" retention.bytes=104857600
```

| Property | Meaning |
|---|---|
| `partitions=<n>` | number of partitions; default: the broker's `num.partitions` |
| `replication-factor=<n>` | replicas per partition (also `replication.factor`); default: the broker's `default.replication.factor` |
| any other `<key>=<value>` | a topic config, as for `kafka-topics.sh --config` (`retention.ms`, `cleanup.policy`, `min.insync.replicas`, ...); checked by the broker. Quote values with commas or spaces. |

- **When:** the file is applied at start, again whenever it or `local.kafka.cfg` is saved, and every
  30 seconds while the broker cannot be reached; `equinox.out` says so once.
- **Log:** each created topic is logged (`Kafka: created topic CUSTOMER.EVENTS (partitions=3,replication-factor=1)`),
  then a summary: `Kafka topics on localhost:9092 from etc/kafka-topics.conf: 1 created, 2 existed already, 1 failed`.
  A wrong line is logged with its number and the reason (`'partitions' must be a whole number above 0`,
  or the broker's answer such as `Invalid value abc for configuration retention.ms`) and skipped; the
  other lines still run.
- **Nothing is deleted or changed:** a topic that exists is left as it is, even if its partitions or
  configs differ from the line. Use `kafka-topics.sh --alter` or `kafka-configs.sh` for that, or
  `kafka-topics.sh --delete` and save the file again.
- **Client:** the Kafka client (bundle `kafka-clients`, from `plugins.lock`) logs only errors of its
  own, see `org.slf4j.simpleLogger.log.org.apache.kafka` in `configuration/config.ini`.

Tested against Kafka 4.4.0 (single KRaft node): topics with default and given partitions and
replication factor, a quoted `cleanup.policy=compact,delete`; a second run created nothing; the
broker down at start (created once it was up); a line added while running; a wrong partition count
and a wrong config value reported with their reason; deleting `local.kafka.cfg` stopped it.
