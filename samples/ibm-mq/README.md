# Mocking the backend of an IBM MQ Put activity

A BW **MQ Put** activity sends a message to a queue. It does not wait for an answer, so the mock
has no answer to give. What a test needs is:

1. a queue manager that accepts the Put (the local IBM MQ in [docker/ibm-mq](../../docker/ibm-mq/docker-compose.yml));
2. a way to **check what BW put**: the message body and the MQMD fields;
3. optionally, a way to make the Put **fail**;
4. optionally, a **reply**, when the process waits for one with an MQ Get activity after the Put.

> **Status.** The parts done with the queue manager alone are tested against the local IBM MQ:
> connection, checking messages with `amqsbcg`, and every error case. The Equinox routes (recording
> a message, sending a reply) are **not tested yet**. They need the Jakarta IBM MQ client in
> Equinox; see [jms.md, Before first use](../jms/README.md#before-first-use).

## BW configuration

Point the activity's IBM MQ Connection resource at the local queue manager:

| Setting | Value |
|---|---|
| Connection type | Client (TCP) |
| Host / port | `localhost` / `1414` |
| Queue manager | `QM1` |
| Channel | `DEV.APP.SVRCONN` |
| User / password | `app` / the password in `docker/ibm-mq/secrets/app-password` |

The queue the activity puts to must exist, and user `app` must be allowed to use it. Add it to
[mqsc/20-mocks.mqsc](../../docker/ibm-mq/mqsc/20-mocks.mqsc). Names starting with `CUSTOMER.` are already
allowed for `app`; for other names, add an `AUTHREC` line too:

```
DEFINE QLOCAL('CUSTOMER.EVENTS') REPLACE DEFPSIST(NO)

* only needed for names outside CUSTOMER.**
SET AUTHREC PROFILE('ORDER.**') OBJTYPE(QUEUE) PRINCIPAL('app') AUTHADD(BROWSE,GET,INQ,PUT,DSP)
```

Then apply the change: `cd docker/ibm-mq && docker compose up -d --force-recreate`. Queues and
messages are kept.

The samples below use the queue `CUSTOMER.EVENTS`.

## Option 1: check the queue directly (no route)

The simplest setup: nothing consumes the queue. BW's messages stay on it, and the test reads them
afterwards. This works today, without Equinox.

Browse the messages without removing them. The output shows the MQMD and the body:

```sh
docker exec ibm-mq /opt/mqm/samp/bin/amqsbcg CUSTOMER.EVENTS QM1
```
```
****Message descriptor****
  Format : 'MQSTR   '
  Priority : 0  Persistence : 0
  MsgId : X'414D5120514D31202020202020202020917F166B012A0040'
  CorrelId : X'000000000000000000000000000000000000000000000000'
  ReplyToQ       : '                                                '
  PutApplName    : 'amqsputc                    '
  ...
****   Message      ****
 ... the body, in hex and as text ...
```

Other useful commands:

```sh
# number of messages
docker exec ibm-mq bash -c "echo 'DISPLAY QLOCAL(CUSTOMER.EVENTS) CURDEPTH' | runmqsc QM1" | grep CURDEPTH
# empty the queue before a test run
docker exec ibm-mq bash -c "echo 'CLEAR QLOCAL(CUSTOMER.EVENTS)' | runmqsc QM1"
```

The web console (https://localhost:9443/ibmmq/console, user `admin`) can also browse queues.

Messages pile up until the queue is cleared. Clear it at the start of each run, so the test sees only
that run's messages.

## Option 2: record each message in Equinox

A route takes every message off the queue and writes it to `var/recordings/<route id>/`, like the other
mocks. Use this when tests should check files instead of the queue, or when the queue must stay
empty.

These two files are in this folder; the `mq` feature installs them (see
[Features](../README.md#features)); `mq` also needs the IBM MQ Jakarta client jar in `routes/`.

`routes/customer-events-mq.camel.yaml`
```yaml
# Every message BW puts to CUSTOMER.EVENTS  ->  var/recordings/customer-events-mq/
- beans:
    - name: mqRaw
      type: com.ibm.mq.jakarta.jms.MQConnectionFactory
      properties:
        hostName: "{{mq.host}}"
        port: "{{mq.port}}"
        queueManager: "{{mq.queueManager}}"
        channel: "{{mq.channel}}"
        transportType: 1          # client mode
    - name: mq
      type: org.springframework.jms.connection.UserCredentialsConnectionFactoryAdapter
      properties:
        targetConnectionFactory: "#bean:mqRaw"
        username: "{{mq.user}}"
        password: "{{mq.password}}"
- route:
    id: customer-events-mq
    from:
      uri: jms:queue:CUSTOMER.EVENTS
      parameters:
        connectionFactory: "#mq"
        disableReplyTo: true      # never answer, even if BW sets a ReplyToQ
      steps:
        - to: bean:recorder?method=record
```

`etc/camel.routes.customer_events_mq.cfg` (dashes in the file name become underscores)
```properties
mq.host = localhost
mq.port = 1414
mq.queueManager = QM1
mq.channel = DEV.APP.SVRCONN
mq.user = app
mq.password = passw0rd
```

The IBM MQ client exposes MQMD fields as JMS headers, so the recording shows them along with the body.
Expected headers include `JMSMessageID`, `JMSCorrelationID`, `JMSPriority`, `JMSDeliveryMode`,
`JMS_IBM_Format` (`MQSTR` for text), `JMS_IBM_PutApplName` and `JMS_IBM_Character_Set`. A message
with format `MQSTR` arrives as text; any other format arrives as bytes.

Two routes, or a route and Option 1, cannot both see the same messages. The route takes them off the
queue.

## Error cases: making the Put fail

For negative tests, put the queue manager into a state in which it refuses the Put. The BW activity
then fails with the real MQ reason code, exactly as it would in production. All cases below were
tested against the local MQ.

[docker/ibm-mq/mq-fault.sh](../../docker/ibm-mq/mq-fault.sh) switches each case on and `reset` turns it off:

```sh
cd docker/ibm-mq
./mq-fault.sh put-inhibited CUSTOMER.EVENTS    # switch the error on
#   ... run the BW test, expect the reason code ...
./mq-fault.sh reset CUSTOMER.EVENTS            # back to normal
./mq-fault.sh status CUSTOMER.EVENTS           # show the queue's limits, permissions and the channel
```

### Errors of one queue

These affect only the given queue. Other queues and other clients keep working.

| Case | `mq-fault.sh` | MQSC it runs | BW gets | Fails at |
|---|---|---|---|---|
| Queue put-inhibited (e.g. disabled by operations) | `put-inhibited <queue>` | `ALTER QLOCAL(q) PUT(DISABLED)` | `2051` MQRC_PUT_INHIBITED | Put |
| Queue full | `queue-full <queue>` | `ALTER QLOCAL(q) MAXDEPTH(0)` | `2053` MQRC_Q_FULL | Put |
| Message too large for the queue | `msg-too-big <queue> [bytes]` | `ALTER QLOCAL(q) MAXMSGL(10)` | `2030` MQRC_MSG_TOO_BIG_FOR_Q | Put of a message over the limit |
| Not authorized | `not-authorized <queue>` | `SET AUTHREC PROFILE(q) PRINCIPAL('app') AUTHADD(INQ,DSP)` | `2035` MQRC_NOT_AUTHORIZED | opening the queue |
| Queue does not exist | (none: put to a name that is not defined) | | `2085` MQRC_UNKNOWN_OBJECT_NAME | opening the queue |

- **`queue-full`:** with `MAXDEPTH(0)` every Put fails, even on an empty queue. To let the first few
  messages through and fail the next one, set the depth yourself: `ALTER QLOCAL(q) MAXDEPTH(3)`.
- **`msg-too-big`:** the limit is in bytes. Choose it between the sizes of the messages that should
  pass and the one that should fail.
- **`not-authorized`:** adds a permission record for exactly this queue, which takes precedence over
  the `CUSTOMER.**` or `DEV.**` record. `reset` deletes it.

### Errors of the connection

These affect **every client** of the channel, including Equinox routes that use MQ. Reset right
after the test.

| Case | `mq-fault.sh` | What happens | BW gets |
|---|---|---|---|
| Connection lost while BW is connected | `drop-connections` | Running channel instances are ended; new connections are accepted | `2009` MQRC_CONNECTION_BROKEN on the next MQ call of a connection that was open (e.g. a pooled one) |
| Channel stopped | `channel-stopped` | The channel refuses connections | `2537` MQRC_CHANNEL_NOT_AVAILABLE when connecting |
| Queue manager down | `qmgr-down` | The container stops | `2538` MQRC_HOST_NOT_AVAILABLE when connecting; `2009` for open connections |
| Wrong password | (none: set another password in BW) | | `2035` MQRC_NOT_AUTHORIZED when connecting |

- **`drop-connections`:** this is the one case where timing matters. BW must already hold a
  connection when you run it. Run it between two Puts of the same process, or after a first test
  that opened the connection. Whether BW then reconnects by itself depends on the MQ Connection
  resource's settings, which is often what such a test checks.
- **`qmgr-down`:** `reset` starts the container again and waits until QM1 is healthy, which takes
  about 15 seconds.

### Undoing it

`./mq-fault.sh reset <queue>` restores the default limits of the queue (`PUT(ENABLED)`,
`MAXDEPTH(5000)`, `MAXMSGL(4194304)`). It also removes the extra permission record, starts the
channel, and starts the container if it is stopped. Without a queue name, it restores only the
channel and the container. Recreating the container
(`docker compose up -d --force-recreate`) restores the queues in `20-mocks.mqsc` as well, because they
are defined with `REPLACE`.

### In an automated test

Switch the error on before the BW test case and reset it afterwards, also when the test fails.
Otherwise the next test case starts with a broken queue:

```sh
./mq-fault.sh queue-full CUSTOMER.EVENTS
run-bw-test OrderEventsQueueFull; rc=$?        # your test command
./mq-fault.sh reset CUSTOMER.EVENTS
exit $rc
```

## Option 3: Put followed by a Get (request/reply)

Some processes put a request with a `ReplyToQ` and then wait with an **MQ Get** activity for a reply
whose CorrelId equals the request's MsgId. The usual IBM MQ convention is to copy the MsgId to the
CorrelId. This route answers with a response file and sets the correlation itself. It does not
depend on JMS reply handling, so the reply is a plain MQ message.

`routes/customer-mq-reply.camel.yaml` (uses the same beans as Option 2, and the same `.cfg` keys in
`etc/camel.routes.customer_mq_reply.cfg`)
```yaml
- beans:
    # ... mqRaw and mq as in Option 2 ...
- route:
    id: customer-mq-reply
    from:
      uri: jms:queue:CUSTOMER.REQUEST
      parameters:
        connectionFactory: "#mq"
        disableReplyTo: true      # the reply is sent by the last step below
      steps:
        - to: bean:recorder?method=record
        - setHeader:
            name: ReplyCorrelId
            simple: "${header.JMSMessageID}"
        - removeHeaders:
            pattern: "*"
            excludePattern: "Camel.*|ReplyCorrelId"
        - setHeader:
            name: MockDir
            constant: mq/customer
        - setHeader:
            name: MockKey
            constant: getCustomer.xml
        - to: bean:mock?method=respond
        - removeHeaders:
            pattern: "Mock*"
        - setHeader:
            name: JMSCorrelationID
            simple: "${header.ReplyCorrelId}"
        - removeHeaders:
            pattern: "ReplyCorrelId"
        - to: jms:queue:CUSTOMER.REPLY?connectionFactory=#mq
```

- **CorrelId:** `JMSMessageID` looks like `ID:414d5120...`. Set as `JMSCorrelationID`, the IBM MQ
  client turns the `ID:` hex back into the 24 bytes of the MsgId, so the reply's CorrelId equals the
  request's MsgId.
- **Reply queue:** this sample replies to the fixed queue `CUSTOMER.REPLY`. To use the request's
  `ReplyToQ` instead, take it from the `JMSReplyTo` header before removing the headers.
- **Response file:** `mocks/mq/customer/getCustomer.xml`. Choose the key from the body (XPath) or from
  a property as in [jms/](../jms/README.md#choosing-the-response-another-way).

A JMS client such as Camel adds a JMS header block (MQRFH2) to the messages it sends. BW's native MQ
Get may not expect it. To have the queue manager remove it for readers like BW, set this on the reply
queue (in `20-mocks.mqsc`):

```
ALTER QLOCAL('CUSTOMER.REPLY') PROPCTL(NONE)
```

Check the first reply with `amqsbcgc`, the client version of the browse sample, which reads the message without a message handle, as a native MQ application does.
It should show `Format : 'MQSTR   '`, the expected CorrelId, and a body that starts with your XML,
not with `RFH `:

```sh
printf 'passw0rd\n' | docker exec -i -e MQSERVER='DEV.APP.SVRCONN/TCP/localhost(1414)' \
  -e MQSAMP_USER_ID=app ibm-mq /opt/mqm/samp/bin/amqsbcgc CUSTOMER.REPLY QM1
```

## Choosing between the options

| You need | Use |
|---|---|
| To check the message, quickly, with no setup | Option 1 |
| Recordings like the HTTP and JDBC mocks, and an empty queue | Option 2 |
| The Put to fail | `mq-fault.sh`, see [Error cases](#error-cases-making-the-put-fail) (works with every option) |
| A reply to a Put + Get pair | Option 3 |
