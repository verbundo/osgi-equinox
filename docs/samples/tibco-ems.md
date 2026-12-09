# Mocking with TIBCO EMS

> Status: tested against a TIBCO EMS 8.3 server with the EMS 10.5 Jakarta client: all three
> routes, the error cases, and a plain JMS requester that behaves like BW's JMS Request Reply
> (temporary reply queue, reply matched by the request's message ID). Not yet run with BW itself.

Files: [examples/tibco-ems](../../examples/tibco-ems):

```
routes/tibco-ems-mock.camel.yaml          the three routes below
etc/local.jms-ems.cfg                     the EMS connection #ems, shared by all route files
etc/camel.routes.tibco_ems_mock.cfg       queue names
mocks/ems/CUSTOMER.REQUEST/               reply files for the request queue
```

| Route | For BW activity | What it does |
|---|---|---|
| `ems-reply` | JMS Request Reply | replies to each request on the request queue with a file chosen by `JMSType` |
| `ems-sink` | JMS Send Message | takes the messages from a queue and records them |
| `ems-send` | JMS Receive Message, JMS process starters | sends a test message from an HTTP call, optionally waits for BW's reply |

## Setup

1. **EMS client bundle.** It comes from `thirdparties/tibcoems/jakarta.jms-api-3/jakarta.jms-tibjms.jar`,
   the Jakarta JMS 3 version of `tibjms.jar`. Camel 4 needs Jakarta JMS; the `tibjms.jar` at the
   top of `thirdparties/tibcoems` is the old `javax.jms` one and does not work. `java Bootstrap.java`
   wraps it into `plugins/com.tibco.tibjms_10.5.0.jar` (an entry with `file:` in `plugins.lock`), and
   `configuration/config.ini` installs it. On a machine without the `thirdparties` folder it is
   skipped with a warning. After it is first installed, restart Equinox.

   No other jar from that folder is needed: the client references only `jakarta.jms` and packages
   of the JDK. The Bouncy Castle jars would be for `ssl://` connections, which are not set up here.

2. **Connection.** Copy `examples/tibco-ems/etc/local.jms-ems.cfg` to `etc/` and edit it:

   ```properties
   type = com.tibco.tibjms.TibjmsConnectionFactory
   serverUrl = tcp://localhost:7222
   userName = admin
   userPassword =
   sessionCacheSize = 10
   ```

   This creates the shared connection `#ems`, which every route file can use with
   `connectionFactory: "#ems"`, without a `beans:` section. See
   [Shared JMS connections](#shared-jms-connections). Several servers can be given as EMS allows,
   e.g. `tcp://host1:7222,tcp://host2:7222` for a fault-tolerant pair.

   The queue names are in `etc/camel.routes.tibco_ems_mock.cfg` (copy it too):

   ```properties
   ems.requestQueue = CUSTOMER.REQUEST
   ems.sinkQueue = CUSTOMER.EVENTS
   ```

3. **Reply files.** Copy `examples/tibco-ems/mocks/ems` to `mocks/ems`.

4. **Routes.** Copy `examples/tibco-ems/routes/tibco-ems-mock.camel.yaml` to `routes/`. It starts
   at once. If the EMS server is not running, Equinox logs a "Could not refresh JMS Connection"
   error every 5 seconds and connects as soon as the server is there.

5. **Queues.** The queues must exist, or EMS must be allowed to create them dynamically (a `>`
   entry in `queues.conf`). Otherwise the routes log "Not allowed to create destination" every few
   seconds. Create them with `tibemsadmin -server tcp://localhost:7222 -user admin`:

   ```
   create queue CUSTOMER.REQUEST
   create queue CUSTOMER.EVENTS
   ```

   (`delete queue <name>` removes one again.)

6. **BW.** Point the JMS Connection resource of the test profile at the same EMS server.

**EMS on Windows, Equinox in WSL:** WSL reaches the Windows host not at `localhost` but at the
address of its default gateway (`ip route | awk '/default/{print $3}'`, e.g. `172.30.32.1`). Use
`serverUrl = tcp://172.30.32.1:7222` there. Equinox running on Windows itself uses `localhost`.

## ems-reply: mocking a service that BW calls with JMS Request Reply

BW sends a request to `CUSTOMER.REQUEST` and waits for a reply on its `JMSReplyTo` queue (by
default a temporary queue), with the request's message ID as `JMSCorrelationID`. The route replies
to `JMSReplyTo` and sets the correlation ID: the request's `JMSCorrelationID` if it has one,
otherwise its `JMSMessageID`. Tested both ways: with a Camel requester and with an MQ REST client
that expects the message ID.

The reply file is chosen by the request's `JMSType`:

```
mocks/ems/CUSTOMER.REQUEST/
├── getCustomer.xml, .meta     JMSType getCustomer; .meta adds the property status=OK
├── default.xml, .meta         any other JMSType, or none (template: names the JMSType)
├── timeout.txt, .meta         JMSType timeout: no reply at all
└── slow.xml, .meta            JMSType slow: reply after 10 seconds
```

`getCustomer.xml`:

```xml
<getCustomerResponse xmlns="http://example.com/customer">
  <customer>
    <id>42</id>
    <name>John Smith</name>
    <status>ACTIVE</status>
  </customer>
</getCustomerResponse>
```

`getCustomer.xml.meta`, with the JMS properties of the reply:

```properties
header.status=OK
```

The reply is a TextMessage. It carries only the properties from the `.meta` file, not those of the
request.

### Choosing by something else than JMSType

If BW doesn't set `JMSType`, choose by a JMS property or by the content. Replace the `MockKey` step
of `ems-reply`:

```yaml
        # by a JMS property set in BW, e.g. "operation"
        - setHeader:
            name: MockKey
            simple: "${header.operation}"
```

```yaml
        # by the name of the XML root element: <getCustomer> -> getCustomer.xml
        - setHeader:
            name: MockKey
            xpath:
              expression: "local-name(/*)"
              resultType: java.lang.String
```

The removal of headers before it keeps only `JMSType`, `JMSCorrelationID` and `JMSMessageID`. For
a property such as `operation`, add it to the `excludePattern` of that `removeHeaders` step:
`"Camel.*|JMSType|JMSCorrelationID|JMSMessageID|operation"`.

### Echoing request values

`template=true` in the `.meta` file evaluates `${...}` in the reply file, as for HTTP mocks. The
sample `default.xml` uses `${header.JMSType}`. Values from the body: set a header with XPath in the
route, as in [soap-invoke.md](soap-invoke.md#a-different-response-per-request-value).

### Error cases

| Case | `.meta` | Result in BW |
|---|---|---|
| No reply | `header.MockNoReply=true` | the Request Reply activity times out |
| Late reply | `delayMs=10000` (above BW's timeout) | timeout; the late reply is never read |
| Error reply | a reply file with an error document and e.g. `header.status=ERROR` | BW gets a normal reply that the process must recognize |

`ems-reply` runs 5 consumers (`concurrentConsumers: 5`), so a slow reply does not hold up other
requests. Tested: two requests to `slow` at the same time both got their replies after 10 seconds.

### Several request queues

Copy the `ems-reply` route within the file, with a different `id`, queue and `MockDir`:

```yaml
- route:
    id: ems-reply-orders
    from:
      uri: "jms:queue:ORDER.REQUEST"
      ...
        - setHeader:
            name: MockDir
            constant: ems/ORDER.REQUEST
```

## ems-sink: checking what BW sends

For a JMS Send Message activity without reply: the route takes each message from
`{{ems.sinkQueue}}` and writes it to `recordings/ems-sink/`, with all JMS headers and properties.
It never replies, even when the message has a `JMSReplyTo`. Example recording, from a test message
with `JMSType=OrderCreated` and property `orderId=7`:

```
JMSCorrelationID: abc-1
JMSDeliveryMode: 2
JMSDestination: queue:///DEV.QUEUE.2
JMSType: OrderCreated
...
orderId: 7

{"event":"created","id":7}
```

(Recorded with IBM MQ; EMS adds its own `JMS_TIBCO_*` properties instead of `JMS_IBM_*`.)

A test can delete `recordings/ems-sink/` before a run, then count and grep the files:

```sh
ls recordings/ems-sink | wc -l
grep -h '^orderId:' recordings/ems-sink/*.txt
```

While the route runs, it empties the queue. To look at messages without taking them, stop the
route (move the file out of `routes/`) and browse the queue with EMS's own tools.

## ems-send: sending test messages to BW

For BW processes that start on a JMS message, or wait for one. A POST to the route sends its body
as a TextMessage:

```
POST http://localhost:8181/ems/queue/<queue name>[?<options and properties>]
POST http://localhost:8181/ems/topic/<topic name>[?<options and properties>]
```

| Query parameter | Meaning |
|---|---|
| `wait=<ms>` | wait that long for a reply, and answer with it (request/reply) |
| `replyTo=<queue>` | with `wait`: the reply queue to name in `JMSReplyTo`; default: a temporary queue |
| `JMSType=...`, `JMSCorrelationID=...` | JMS headers of the message |
| any other `name=value` | a JMS string property |

Always send a `Content-Type` header (`text/xml`, `application/json`, `text/plain`). Without one,
`curl -d` sends `application/x-www-form-urlencoded`, and the HTTP server drops the connection when
the body is not form data.

```sh
# send only: answers 202 with the message ID
curl -H 'Content-Type: application/json' -d '{"id":7}' \
     'http://localhost:8181/ems/queue/ORDER.IN?JMSType=OrderCreated&orderId=7'
# sent to queue:ORDER.IN, JMSMessageID ID:...

# request/reply: answers with BW's reply, or 504 after 5 s
curl -i -H 'Content-Type: text/xml' -d '<getCustomer><id>42</id></getCustomer>' \
     'http://localhost:8181/ems/queue/CUSTOMER.SERVICE?wait=5000&JMSType=getCustomer'
```

Answers:

| Status | When | Body |
|---|---|---|
| 202 | sent, no `wait` | `sent to queue:..., JMSMessageID ...` |
| 200 | reply received | the reply's body; its JMS headers and properties as HTTP headers |
| 504 | no reply within `wait` | `no reply within ... ms` |
| 502 | EMS refused or failed, e.g. unknown queue or no permission | the error message from the client |

A named `replyTo` queue works when BW replies to a fixed queue. Camel then finds its reply by
`JMSCorrelationID` (it sets its own on the request), which is slower than a temporary queue, by
about a second. This needs BW's reply to carry the request's `JMSCorrelationID`, which is the usual
behaviour of "Reply to JMS Message"; check it once with your process.

## Shared JMS connections

Each route file runs in its own CamelContext, so a bean defined in one route file is not visible in
another. Connections are therefore defined outside route files, in `etc/`, one file per
connection: `etc/local.jms-<name>.cfg` creates the connection `#<name>`, available to all route
files.

| Key | Meaning |
|---|---|
| `type` | the connection factory class of the JMS client (Jakarta JMS version) |
| `name` | the name used in routes; default: the part after `local.jms-` in the file name |
| `username`, `password` | optional: user and password for opening the connection, for clients whose factory has no user setting (IBM MQ) |
| `sessionCacheSize` | JMS sessions kept open for reuse (default 10) |
| any other key | a property of the factory class, set with its setter: `serverUrl` calls `setServerUrl(...)` |

- **One connection:** all routes using `#ems`, in all route files, share one JMS connection.
  Tested: two route files on `#ems` gave one connection on the EMS server (`tibemsadmin`:
  `show connections`). It is opened again after a failure.
- **Log:** at start, `equinox.out` shows `JMS connection #ems ready: {...}` and then either
  `JMS connection #ems connected` or `cannot connect yet`, with the reason.
- **Changes:** saving the `.cfg` file replaces the connection. Route files using it must then be
  re-deployed (save them again, or `touch` them), as after a change of the HTTP port. Deleting the
  file removes the connection.
- **Start order:** the connection is created before the route files start. If a route file ever
  starts first, it fails with `No bean could be found in the registry for: ems`; saving the route
  file again starts it.

A second connection, for example IBM MQ, is a second file. `etc/local.jms-mq.cfg` gives `#mq`
(not tested in this form; the MQ client bundle must be installed):

```properties
type = com.ibm.mq.jakarta.jms.MQConnectionFactory
hostName = localhost
port = 1414
queueManager = QM1
channel = DEV.APP.SVRCONN
transportType = 1
username = app
password = passw0rd
```

A bean in the route file (`beans:` with `type: com.tibco.tibjms.TibjmsConnectionFactory`) still works
too, for a connection only that file uses.

## Tested

Against TIBCO EMS 8.3 (client 10.5, Jakarta), with the routes and reply files of `examples/tibco-ems`:

| Test | Result |
|---|---|
| request with `JMSType=getCustomer`, temporary reply queue | reply from `getCustomer.xml`, property `status: OK`, 0.3 s |
| plain JMS client like BW: no correlation ID sent, reply selected by `JMSCorrelationID = <request JMSMessageID>` | reply received, `TibjmsTextMessage`, `status=OK` |
| unknown `JMSType`; no `JMSType` | reply from `default.xml` (template) |
| `JMSType=timeout` (`MockNoReply`) | 504 after the wait |
| `JMSType=slow`, 2 requests at once, wait 15 s | both replies after 10 s |
| send with `JMSType`, `JMSCorrelationID` and property `orderId` to the sink queue | recorded with all three |
| send to a queue that does not exist (no dynamic queues) | 502 "Not allowed to create destination" |
| a second route file sending with `#ems` | message arrived; EMS showed one connection for both files |

Before that, the same routes were tested against IBM MQ 9.4 (only the connection factory bean
changed), including a named reply queue: reply received after 1.1 s.
