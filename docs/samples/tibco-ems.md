# Mocking with TIBCO EMS

> Status: tested against a TIBCO EMS 8.3 server with the EMS 10.5 Jakarta client: all
> routes, the error cases, and a plain JMS requester that behaves like BW's JMS Request Reply
> (temporary reply queue, reply matched by the request's message ID). Not yet run with BW itself.

Files: [examples/tibco-ems](../../examples/tibco-ems):

```
routes/tibco-ems-mock.camel.yaml          the routes below; one ems-reply / ems-sink entry per queue
etc/local.jms-ems.cfg                     the EMS connection #ems, shared by all route files
mocks/ems/CUSTOMER.REQUEST/               rules and reply files for the request queue CUSTOMER.REQUEST
mocks/ems/ORDER.REQUEST/                  rules with namespaces (SOAP over JMS) for the request queue ORDER.REQUEST
mocks/ems/CUSTOMER.EVENTS/                rules for the queue CUSTOMER.EVENTS, that BW sends to without reply
```

| Route | For BW activity | What it does |
|---|---|---|
| `ems-reply` | JMS Request Reply | replies to each request on each request queue with a file chosen by rules on the content (XPath), `JMSType` or JMS properties |
| `ems-sink` | JMS Send Message | takes the messages from each queue BW sends to and records them; rules decide whether a message is accepted, rejected or answered with a message to another queue |
| `ems-queues` | JMS Send Message | makes a queue refuse BW's sends, so that the activity fails, and accept them again |
| `ems-send` | JMS Receive Message, JMS process starters | sends a test message from an HTTP call, optionally waits for BW's reply |

## Setup

1. **EMS client bundle.** It comes from `thirdparties/tibcoems/jakarta.jms-api-3/jakarta.jms-tibjms.jar`,
   the Jakarta JMS 3 version of `tibjms.jar`. Camel 4 needs Jakarta JMS; the `tibjms.jar` at the
   top of `thirdparties/tibcoems` is the old `javax.jms` one and does not work. `java Bootstrap.java`
   wraps it into `plugins/com.tibco.tibjms_10.5.0.jar` (an entry with `file:` in `plugins.lock`), and
   `configuration/config.ini` installs it. On a machine without the `thirdparties` folder it is
   skipped with a warning. After it is first installed, restart Equinox.

   The EMS admin API, `jakarta.jms-tibjmsadmin.jar` from the same folder, becomes
   `plugins/com.tibco.tibjms.admin_10.5.0.jar`. Only [ems-queues](#ems-queues-making-bws-send-fail)
   uses it. It is a fragment of the client bundle (`wrap:com.tibco.tibjms` in `plugins.lock`),
   because it adds a class to the client's package `com.tibco.tibjms`.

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

   The queues are entries in the route file, see [Request queues](#request-queues) and
   [Queues BW sends to](#queues-bw-sends-to).

3. **Reply files.** Copy `examples/tibco-ems/mocks/ems` to `mocks/ems`.

4. **Routes.** Copy `examples/tibco-ems/routes/tibco-ems-mock.camel.yaml` to `routes/`. It starts
   at once. If the EMS server is not running, Equinox logs a "Could not refresh JMS Connection"
   error every 5 seconds and connects as soon as the server is there.

5. **Queues.** The queues must exist, or EMS must be allowed to create them dynamically (a `>`
   entry in `queues.conf`). Otherwise the routes log "Not allowed to create destination" every few
   seconds. Copy `examples/tibco-ems/etc/ems-objects.conf` to `etc/`: with `objects =
   etc/ems-objects.conf` in `local.jms-ems.cfg`, Equinox creates the queues of the sample routes at
   start if they do not exist yet. See [EMS objects](#ems-objects).

   (`CUSTOMER.ERRORS` and `CUSTOMER.AUDIT` receive the messages that the sample rules of
   `CUSTOMER.EVENTS` send.)

6. **BW.** Point the JMS Connection resource of the test profile at the same EMS server.

**EMS on Windows, Equinox in WSL:** WSL reaches the Windows host not at `localhost` but at the
address of its default gateway (`ip route | awk '/default/{print $3}'`, e.g. `172.30.32.1`). Use
`serverUrl = tcp://172.30.32.1:7222` there. Equinox running on Windows itself uses `localhost`.

## ems-reply: mocking services that BW calls with JMS Request Reply

BW sends a request to a queue such as `CUSTOMER.REQUEST` and waits for a reply on its `JMSReplyTo`
queue (by default a temporary queue), with the request's message ID as `JMSCorrelationID`. The route
replies to `JMSReplyTo` and sets the correlation ID: the request's `JMSCorrelationID` if it has one,
otherwise its `JMSMessageID`. Tested both ways: with a Camel requester and with an MQ REST client
that expects the message ID.

### Request queues

`ems-reply` is a route template; each request queue is one entry in the route file:

```yaml
- templatedRoute:
    routeTemplateRef: ems-reply
    routeId: ems-reply-CUSTOMER.REQUEST     # also the folder in recordings/
    parameters:
      - name: queue
        value: CUSTOMER.REQUEST             # replies come from mocks/ems/CUSTOMER.REQUEST/
```

To mock another queue, add such an entry and create the folder `mocks/ems/<queue>/` with at least a
`default.xml`. Saving the route file redeploys it. The queue must exist on the EMS server: add a
`create queue <name>` line to `etc/ems-objects.conf` (see [EMS objects](#ems-objects)). Otherwise
its route logs "Not allowed to create destination" every few seconds.

### Choosing the reply

For a request on queue `Q`, the reply file in `mocks/ems/Q/` is, in this order:

1. the `reply` of the first rule in `rules.json` that matches the request;
2. the file named after the request's `JMSType` (e.g. `getCustomer.xml` for `JMSType=getCustomer`);
3. `default.*`: the queue's default reply. Edit it, and its `.meta`, to change what unmatched
   requests get.

```
mocks/ems/CUSTOMER.REQUEST/
├── rules.json                 which request gets which reply
├── customer-42.xml            reply for id 42 (named by a rule)
├── customer-not-found.xml     reply for id 7 (named by a rule)
├── getCustomer.xml, .meta     JMSType getCustomer; .meta adds the property status=OK
├── default.xml, .meta         everything else (template: names the JMSType)
├── timeout.txt, .meta         JMSType timeout: no reply at all
└── slow.xml, .meta            JMSType slow: reply after 10 seconds
```

`rules.json` and the reply files are read on every request: changes apply to the next request,
without a redeploy. Which rule answered is logged in `equinox.out`:

```
Mock rules CUSTOMER.REQUEST: rules.json #1 (customer 42) -> customer-42.xml
Mock rules CUSTOMER.REQUEST: no rule matched -> default
```

### rules.json

An array of rules. The first rule whose conditions all hold chooses the reply:

```json
[
  {
    "description": "customer 42",
    "xpath": "/getCustomer/id = '42'",
    "reply": "customer-42.xml",
    "replyProperties": {"status": "OK"}
  },
  {
    "description": "customer 7 does not exist",
    "xpath": "/getCustomer/id = '7'",
    "reply": "customer-not-found.xml",
    "replyProperties": {"status": "ERROR"}
  },
  {
    "description": "any customer id starting with 9: no reply, BW times out",
    "xpath": "starts-with(/getCustomer/id, '9')",
    "noReply": true
  }
]
```

| Field | Meaning |
|---|---|
| `xpath` | Condition on the request body: an XPath 1.0 expression; it matches when its result is true, a non-empty node set or a non-empty string. A body that is not XML matches no `xpath` rule |
| `jmsType` | Condition: the request's `JMSType` equals this, or one of a list: `["getCustomer", "findCustomer"]` |
| `properties` | Condition: request JMS properties, e.g. `{"operation": "getCustomer"}`; a value can be a list of allowed values, e.g. `{"operation": ["get", "find"]}`; `"*"` means "present with any value" |
| `namespaces` | Prefixes for the `xpath`, e.g. `{"c": "http://example.com/customer"}`; see below |
| `reply` | Reply file in the queue's folder, with or without extension. Its `.meta` applies. Without `reply`: `default.*` |
| `replyProperties` | JMS properties of the reply, on top of those in the reply file's `.meta` |
| `delayMs` | Wait this long before replying, e.g. longer than BW's timeout |
| `noReply` | `true`: send no reply; BW's Request Reply times out |
| `description` | Free text, shown in the log |

A rule without conditions matches every request: put it last as a catch-all, or use `default.*`.

Several values in one rule: `"xpath": "/order/type = 'B2B' and /order/amount > 1000"`.
Several values leading to the same reply: `"xpath": "/getCustomer/id = '42' or /getCustomer/id = '43'"`.
Other useful forms: `"local-name(/*) = 'getOrders'"` (by root element), `"//customerId = '42'"` (anywhere
in the document), `"count(//item) > 10"`, `"contains(/note/text, 'urgent')"`, and `"/getCustomer/vip"`
(the element exists).

**Namespaces.** Without `namespaces`, namespaces are ignored: `/getCustomer/id` matches
`<ns0:getCustomer xmlns:ns0="http://example.com/customer"><ns0:id>`, `<getCustomer xmlns="...">` and
`<getCustomer>` alike. This is usually what you want with BW, whose prefixes (`ns0`, `tns`, ...)
are not predictable. To match namespaces exactly, declare prefixes; see the next section.

### Sample: XPath with namespaces

Declare prefixes when the namespace matters: when the same element name exists in several
namespaces (versions of a schema), or to be sure a request is the right one, e.g. a SOAP envelope.
The prefixes in `rules.json` are your own choice; they only have to map to the same namespace URIs
as the request. The request may use other prefixes, or a default namespace (`xmlns="..."`).

`mocks/ems/ORDER.REQUEST/rules.json`: prefixes for all rules at the top; a rule's own `namespaces`
add to them (or replace one with the same prefix):

```json
{
  "namespaces": {
    "o": "http://example.com/order",
    "soap": "http://schemas.xmlsoap.org/soap/envelope/"
  },
  "rules": [
    {
      "description": "orders of customer 42",
      "xpath": "/o:getOrders/o:customerId = '42'",
      "reply": "orders-42.xml"
    },
    {
      "description": "order status of a cancelled order, after 2 seconds",
      "xpath": "/o:getOrderStatus[o:orderId = '1001']",
      "reply": "order-cancelled.xml",
      "delayMs": 2000
    },
    {
      "description": "SOAP over JMS: createOrder with priority HIGH (attribute)",
      "xpath": "/soap:Envelope/soap:Body/o:createOrder[@priority = 'HIGH']",
      "reply": "order-created-express.xml"
    },
    {
      "description": "SOAP over JMS: createOrder with an item from catalog v2 (prefix c for this rule only)",
      "namespaces": {"c": "http://example.com/catalog/v2"},
      "xpath": "/soap:Envelope/soap:Body/o:createOrder/o:item/c:sku = 'SKU-OUT'",
      "reply": "order-rejected.xml",
      "replyProperties": {"status": "ERROR"}
    },
    {
      "description": "SOAP over JMS: any other createOrder",
      "xpath": "/soap:Envelope/soap:Body/o:createOrder",
      "reply": "order-created.xml"
    }
  ]
}
```

Requests and the replies they get:

```xml
<!-- rule 3 -> order-created-express.xml. Other prefixes than in rules.json: same namespaces, so it
     matches. Attributes without a prefix have no namespace: @priority, not @o:priority. -->
<SOAP-ENV:Envelope xmlns:SOAP-ENV="http://schemas.xmlsoap.org/soap/envelope/">
  <SOAP-ENV:Body>
    <ns0:createOrder xmlns:ns0="http://example.com/order" priority="HIGH">
      <ns0:item><sku xmlns="http://example.com/catalog/v2">SKU-1</sku></ns0:item>
    </ns0:createOrder>
  </SOAP-ENV:Body>
</SOAP-ENV:Envelope>

<!-- rule 4 -> order-rejected.xml (a SOAP fault) with property status=ERROR -->
<SOAP-ENV:Envelope xmlns:SOAP-ENV="http://schemas.xmlsoap.org/soap/envelope/">
  <SOAP-ENV:Body>
    <createOrder xmlns="http://example.com/order" xmlns:cat="http://example.com/catalog/v2">
      <item><cat:sku>SKU-OUT</cat:sku></item>
    </createOrder>
  </SOAP-ENV:Body>
</SOAP-ENV:Envelope>

<!-- rule 5 -> order-created.xml: same sku, but from catalog v1, so rule 4 does not match -->
<SOAP-ENV:Envelope xmlns:SOAP-ENV="http://schemas.xmlsoap.org/soap/envelope/">
  <SOAP-ENV:Body>
    <createOrder xmlns="http://example.com/order">
      <item><sku xmlns="http://example.com/catalog/v1">SKU-OUT</sku></item>
    </createOrder>
  </SOAP-ENV:Body>
</SOAP-ENV:Envelope>

<!-- no rule -> default.xml: createOrder is in no namespace, o:createOrder does not match it -->
<SOAP-ENV:Envelope xmlns:SOAP-ENV="http://schemas.xmlsoap.org/soap/envelope/">
  <SOAP-ENV:Body><createOrder priority="HIGH"/></SOAP-ENV:Body>
</SOAP-ENV:Envelope>
```

To try one without BW (body in a file `request.xml`):

```sh
curl -i -H 'Content-Type: text/xml' --data-binary @request.xml \
     'http://localhost:8181/ems/queue/ORDER.REQUEST?wait=5000'
```

Things to know when namespaces are declared:

- Every element in the XPath needs a prefix, also those in the default namespace of the request:
  `/o:getOrders/o:customerId`, not `/o:getOrders/customerId`. An element without a prefix in the
  XPath means "in no namespace".
- XPath 1.0 has no default namespace: there is no way to declare one prefix-less namespace for
  the rules.
- To ignore the namespace of single elements in a namespace-aware rule, use `local-name()`:
  `/soap:Envelope/soap:Body/*[local-name() = 'createOrder']`.
- An undeclared prefix makes the XPath invalid: the rule is skipped with a warning
  "bad xpath ... Prefix must resolve to a namespace".

**Mistakes** are logged as warnings and do not stop the mock: an invalid `rules.json` is ignored
(the replies come from steps 2 and 3); a rule with an invalid `xpath` is skipped; a rule whose
`reply` file does not exist answers with `default.*`.

### Reply files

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

The reply is a TextMessage. It carries only the properties from the rule's `replyProperties` and the
`.meta` file, not those of the request.

### Echoing request values

`template=true` in the `.meta` file evaluates `${...}` in the reply file, as for HTTP mocks. The
sample `default.xml` uses `${header.JMSType}`, and `${body}` is the request. Request properties other
than `JMSType` are removed before the reply is built, so templates cannot use them.

### Error cases

| Case | Rule (or `.meta`) | Result in BW |
|---|---|---|
| No reply | `"noReply": true` (`header.MockNoReply=true`) | the Request Reply activity times out |
| Late reply | `"delayMs": 10000` (`delayMs=10000`), above BW's timeout | timeout; the late reply is never read |
| Error reply | a reply file with an error document and e.g. `"replyProperties": {"status": "ERROR"}` | BW gets a normal reply that the process must recognize |

`ems-reply` runs 5 consumers per queue (`concurrentConsumers: 5`), so a slow reply does not hold up
other requests. Tested: two requests to `slow` at the same time both got their replies after 10 seconds.

## ems-sink: mocking the receivers of what BW sends

For BW's **JMS Send Message**: BW sends a message and does not wait for a reply. The activity
succeeds as soon as the EMS server has stored the message. `ems-sink` stands in for the
application that receives it:

- it takes each message off the queue and records it in `recordings/<route id>/`, with all JMS
  headers and properties;
- the first rule in `mocks/ems/<queue>/rules.json` that matches decides what happens next: the
  message is accepted (the default), rejected, or answered with a message to another queue;
- it never replies to `JMSReplyTo`.

**What a mock receiver cannot do** is make BW's send fail: the receiver gets the message only
after BW's send has succeeded. To make the send itself fail, use
[ems-queues](#ems-queues-making-bws-send-fail), which makes the EMS server refuse the messages.

### Queues BW sends to

One entry per queue in the route file, like `ems-reply`:

```yaml
- templatedRoute:
    routeTemplateRef: ems-sink
    routeId: ems-sink-CUSTOMER.EVENTS       # also the folder in recordings/
    parameters:
      - name: queue
        value: CUSTOMER.EVENTS              # rules from mocks/ems/CUSTOMER.EVENTS/rules.json
```

Without a `rules.json`, every message is accepted and recorded. As for request queues, the queue
must exist: add it to `etc/ems-objects.conf`.

### Rules for sent messages

The same `rules.json` as for [ems-reply](#rulesjson), with the same conditions (`xpath`, `jmsType`,
`properties`, `namespaces`), but other actions. `mocks/ems/CUSTOMER.EVENTS/rules.json`:

```json
[
  {
    "description": "order event without id: processing fails, EMS delivers it again (3 deliveries, then dropped)",
    "xpath": "not(/orderEvent/id) or /orderEvent/id = ''",
    "action": "reject",
    "attempts": 3
  },
  {
    "description": "cancelled order: accepted, and an error notification goes to CUSTOMER.ERRORS",
    "xpath": "/orderEvent/status = 'CANCELLED'",
    "send": {
      "to": "CUSTOMER.ERRORS",
      "body": "order-cancelled-error.xml",
      "jmsType": "OrderError",
      "properties": {"severity": "WARN"}
    }
  },
  {
    "description": "orders over 10000: forwarded unchanged to the audit queue",
    "xpath": "/orderEvent/amount > 10000",
    "send": {"to": "CUSTOMER.AUDIT"}
  }
]
```

| Field | Meaning |
|---|---|
| `action` | `accept` (default, also when no rule matches): the message is taken off the queue. `reject`: the receiver fails, the message goes back to the queue and EMS delivers it again |
| `attempts` | With `reject`: how many deliveries in all (default 3). The last one takes the message off the queue and drops it, so a rejected message does not come back forever |
| `send` | After accepting, send a message: `to` (a queue name, or `queue:...`/`topic:...`), `body` (a file in the queue's folder; its `.meta` applies; without `body`, the received message is forwarded), `jmsType`, `properties` |
| `delayMs` | Processing time before the action |
| `description` | Free text, shown in the log |

The sent message's `JMSCorrelationID` is the received message's `JMSCorrelationID`, or else its
`JMSMessageID`, so BW can match a notification to what it sent. The received message's properties
are not copied. With `template=true` in the body file's `.meta`, `${body}` is the received message
and `${xpath(...)}` reads from it. `order-cancelled-error.xml`:

```xml
<orderError xmlns="http://example.com/order">
  <code>ORDER_CANCELLED</code>
  <message>Order ${xpath(/orderEvent/id/text())} was cancelled</message>
</orderError>
```

The decision for each message is in `equinox.out`:

```
Mock rules CUSTOMER.EVENTS: rules.json #1 (order event without id: ...) -> reject (delivery 1 of 3)
Mock rules CUSTOMER.EVENTS: rules.json #1 (order event without id: ...) -> reject (delivery 2 of 3)
Mock rules CUSTOMER.EVENTS: rules.json #1 (order event without id: ...) -> drop (delivery 3 of 3: dropped)
Mock rules CUSTOMER.EVENTS: rules.json #2 (cancelled order: ...) -> accept, send to queue:CUSTOMER.ERRORS
Mock rules CUSTOMER.EVENTS: no rule matched -> accept
```

A rejection also logs a warning from Camel, "Execution of JMS message listener failed ...
RollbackExchangeException: Intended rollback". That is expected. Each delivery of a rejected message
is recorded, with its `JMSXDeliveryCount`. If the queue has `maxRedelivery` set in EMS and that
is lower than `attempts`, EMS removes the message itself after that many deliveries (to
`$sys.undelivered` if the sender asked for it). A `send` that fails, e.g. to a queue that does not
exist, is logged as a warning ("could not send to ...") and the received message is still accepted.

### Checking what BW sent

A test can delete `recordings/ems-sink-CUSTOMER.EVENTS/` before a run, then count and grep the files:

```sh
ls recordings/ems-sink-CUSTOMER.EVENTS | wc -l
grep -h '^orderId:' recordings/ems-sink-CUSTOMER.EVENTS/*.txt
```

Example recording, from a test message with `JMSType=OrderCreated` and property `orderId=7`:

```
JMSCorrelationID: abc-1
JMSDeliveryMode: 2
JMSType: OrderCreated
JMSXDeliveryCount: 1
...
orderId: 7

{"event":"created","id":7}
```

While the route runs, it empties the queue. To look at messages without taking them, stop the
route (move the file out of `routes/`) and browse the queue with EMS's own tools.

## ems-queues: making BW's send fail

To test how a BW process handles a failing **JMS Send Message**, make the queue refuse new
messages:

```sh
curl -X POST 'http://localhost:8181/admin/ems/queue/CUSTOMER.EVENTS?sends=refuse'
# queue CUSTOMER.EVENTS: sends REFUSED; pending messages 0 (+1 blocker), maxmsgs 1, overflowPolicy rejectIncoming

#   ... run the test: BW's JMS Send Message to CUSTOMER.EVENTS fails with "Queue limit exceeded"

curl -X POST 'http://localhost:8181/admin/ems/queue/CUSTOMER.EVENTS?sends=accept'
# queue CUSTOMER.EVENTS: sends accepted; pending messages 0, maxmsgs none, overflowPolicy default

curl 'http://localhost:8181/admin/ems/queue/CUSTOMER.EVENTS'     # the state, without changing it
```

The answer is 200 with the state, 404 when the queue does not exist, 400 for a wrong request, 502
when EMS fails, and 503 when the admin API bundle is not installed. `?connection=<name>` selects
another shared connection than `#ems`.

How it works: the queue gets `maxmsgs=1` and `overflowPolicy=rejectIncoming`, and one "blocker"
message (property `MockRefuseSends=true`) is put on it. With one message pending, the queue is
full, and the EMS server answers every further message with the error "Queue limit exceeded".
BW gets this error from the server, as it would when a real queue is full. The mock routes leave
the blocker alone (selector `MockRefuseSends IS NULL`). `sends=accept` restores the queue's previous
`maxmsgs` and `overflowPolicy` and removes the blocker. The previous values are stored in the
blocker itself, so this works even after a restart of Equinox.

Things to know:

- **Only persistent messages fail.** EMS does not confirm NON_PERSISTENT messages to the sender by
  default. Such a send succeeds in BW, and the message is lost. Tested: NON_PERSISTENT "send OK",
  PERSISTENT "Queue limit exceeded". BW's JMS Send Message sends persistent messages unless its
  Delivery Mode is changed.
- It works for any queue, also a request queue of `ems-reply` (BW's Request Reply then fails at the
  send).
- It changes the queue on the EMS server, for every sender. Set `sends=accept` again after the test.
  `tibemsadmin`, `show queue CUSTOMER.EVENTS`, shows the change.
- It needs a user with admin rights. By default it uses the connection's user (`userName`/
  `userPassword`); `adminUser`/`adminPassword` in `etc/local.jms-ems.cfg` set another one.
- Another consumer on the queue without such a selector, e.g. a BW process, would take the
  blocker and so end the refusal.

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

## EMS objects

The queues, topics, connection factories, users and other objects that the routes and BW need can
be listed in a file. Equinox creates each one at start if it does not exist yet on the server of the
connection. Objects that exist are left as they are, even if their properties differ.

`etc/local.jms-ems.cfg` names the file (relative to the Equinox folder, or absolute):

```properties
objects = etc/ems-objects.conf
```

The file holds `tibemsadmin` commands, one per line, so lines can be copied from an existing admin
script. `#` starts a comment line.

```
create queue   CUSTOMER.REQUEST
create queue   ORDER.IN            maxmsgs=1000,overflowPolicy=rejectIncoming,secure
create topic   ORDER.EVENTS        global
create durable ORDER.EVENTS BW.ORDERS clientid=bw-orders,selector="status='NEW'"
create factory QueueConnectionFactory queue url=tcp://localhost:7222
create user    bw "BW test user" password=bw
create group   bw-tests
add member     bw-tests bw
grant queue    ORDER.IN user=bw send,receive,browse
create bridge  source=topic:ORDER.EVENTS target=queue:ORDER.AUDIT selector="priority > 4"
```

| Command | Properties (comma separated; quote values with spaces) | Exists already when |
|---|---|---|
| `create queue <name> [props]` | `secure`, `global`, `failsafe`, `exclusive`, `sender_name`, `sender_name_enforced`, `maxmsgs=<n>`, `maxbytes=<n>[KB\|MB\|GB]`, `flowControl=<n>[KB\|MB\|GB]`, `prefetch=<n>\|none`, `overflowPolicy=default\|discardOld\|rejectIncoming`, `store=<name>`, `maxRedelivery=<n>` | a queue of that name exists |
| `create topic <name> [props]` | as for queues, without `exclusive` and `maxRedelivery`; plus `channel=<name>` | a topic of that name exists |
| `create durable <topic> <name> [props]` | `clientid=<id>`, `selector="<selector>"`, `nolocal`, `route` | a durable of that name and client ID exists |
| `create factory <jndi name> <type> [props]` | type `generic`, `queue`, `topic`, `xageneric`, `xaqueue` or `xatopic`; `url=<url>` (default: the connection's `serverUrl`), `clientid=<id>`, `connect_attempt_count`, `connect_attempt_delay`, `connect_attempt_timeout`, `reconnect_attempt_count`, `reconnect_attempt_delay`, `reconnect_attempt_timeout` | a factory has that JNDI name |
| `create user <name> ["description"] [password=<pw>]` | | a user of that name exists |
| `create group <name> ["description"]` | | a group of that name exists |
| `add member <group> <user>[,<user>...]` | | the users are members already |
| `grant queue\|topic <name> user=<name>\|group=<name> <permissions>` | queue: `send`, `receive`, `browse`; topic: `publish`, `subscribe`, `durable`, `use_durable`; both: `view`, `create`, `delete`, `modify`, `purge`, or `all` | the user or group has these permissions |
| `create bridge source=queue\|topic:<name> target=queue\|topic:<name> [selector="<selector>"]` | | a bridge between the two exists |

- **When:** the file is applied when the connection is created (at start, and after saving
  `local.jms-ems.cfg`) and again whenever the file is saved. While the server cannot be reached, it
  is tried again every 30 seconds; `equinox.out` says so once.
- **Order:** lines run in file order, so create a topic before its durable, and a group and its
  users before `add member`.
- **Log:** each created object is logged (`EMS #ems: created queue ORDER.IN`), then a summary:
  `EMS objects for #ems from etc/ems-objects.conf: 3 created or changed, 5 existed already, 1 failed`.
  A wrong line is logged with its number and the reason (`unknown property 'maxmsg' for a queue`) and
  skipped; the other lines still run.
- **Factory URL:** a factory's `url` is what BW gets from JNDI. With EMS on Windows and Equinox in
  WSL, give `url=tcp://localhost:7222` explicitly: the connection's `serverUrl` (the WSL gateway
  address) is not reachable from Windows.
- **Nothing is deleted or changed:** removing a line, or changing a property of an object that
  exists, does not change the server. Use `tibemsadmin` for that (`delete queue <name>`, `setprop
  queue <name> ...`).
- **Rights:** the admin user (`adminUser`, or the connection's user) needs the rights to create
  these objects; `admin` has them.
- **Not supported:** other `tibemsadmin` commands (`setprop`, `delete`, `create route`, admin
  permissions `grant admin`, ...). Such a line is logged as not supported and skipped.

Tested against EMS 8.3 with the EMS 10.5 client, reading the result back with the admin API: a queue
with `maxmsgs`, `maxbytes=10MB`, `prefetch`, `overflowPolicy` and `secure`; a `global` topic; a
durable with client ID and selector; a `queue` factory with `url`, `clientid` and
`connect_attempt_count`; a user with description and password; a group and `add member`; `grant` on
a queue (user and group) and on a topic (`all`); a bridge with selector. A second run created nothing,
and a wrong property and an unsupported command were reported with their reason. The other
properties and factory types are passed to the admin API the same way but were not tried.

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
| `adminUser`, `adminPassword` | optional, TIBCO EMS: user for the admin API used by [ems-queues](#ems-queues-making-bws-send-fail) and [EMS objects](#ems-objects); default: `userName`/`userPassword` or `username`/`password` |
| `objects` | optional, TIBCO EMS: a file of `tibemsadmin` commands; the objects in it are created when missing, see [EMS objects](#ems-objects) |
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

Against TIBCO EMS 8.3 (client 10.5, Jakarta), with the routes and reply files of `examples/tibco-ems`
(the rule tests on `CUSTOMER.REQUEST`; a second queue's route started but could not be tested, the
queue did not exist on the test server):

| Test | Result |
|---|---|
| request with `JMSType=getCustomer`, temporary reply queue | reply from `getCustomer.xml`, property `status: OK`, 0.3 s |
| plain JMS client like BW: no correlation ID sent, reply selected by `JMSCorrelationID = <request JMSMessageID>` | reply received, `TibjmsTextMessage`, `status=OK` |
| unknown `JMSType`; no `JMSType` | reply from `default.xml` (template) |
| `rules.json`: request `<ns0:getCustomer xmlns:ns0=...><ns0:id>42</ns0:id>` with a request property, rule `/getCustomer/id = '42'` | reply from `customer-42.xml` with `replyProperties` `status: OK`; the request property is not in the reply |
| `rules.json`: id 7; id 99 (`noReply`); body not XML with `JMSType=other` | `customer-not-found.xml`; no reply (timeout); `default.xml` |
| `rules.json` with `namespaces`: `tns:` prefix and default namespace; same element without namespace | both matched; the one without namespace got `default.xml` |
| the four requests of [Sample: XPath with namespaces](#sample-xpath-with-namespaces) | replies as described there |
| rule with `delayMs: 2000` | reply after 2.0 s |
| invalid `rules.json`; invalid `xpath`; missing `reply` file | warning in the log; `default.xml` |
| `JMSType=timeout` (`MockNoReply`) | 504 after the wait |
| `JMSType=slow`, 2 requests at once, wait 15 s | both replies after 10 s |
| send with `JMSType`, `JMSCorrelationID` and property `orderId` to the sink queue | recorded with all three |
| send to a queue that does not exist (no dynamic queues) | 502 "Not allowed to create destination" |
| `ems-sink` rule `reject`, `attempts: 3` | delivered 3 times (`JMSXDeliveryCount` 1, 2, 3): rejected twice, dropped the third time |
| `ems-sink` rule with `send` (body template, `jmsType`, `properties`), received message with `JMSCorrelationID` and a property | sent message: body with the value from `${xpath(...)}`, `JMSType`, property, the same `JMSCorrelationID`; the received property not copied |
| `ems-sink` rule with `send` without `body` | received message forwarded; `JMSCorrelationID` = its `JMSMessageID` |
| `ems-sink` rule with `send` to a queue that does not exist | warning "could not send to ..."; message accepted, not redelivered |
| `ems-queues`: `sends=refuse` on `CUSTOMER.EVENTS`, then a persistent send; `sends=accept`, then a send | 502 "Queue limit exceeded"; sent and accepted. `maxmsgs` and `overflowPolicy` back as before |
| `ems-queues`: NON_PERSISTENT and PERSISTENT send from a plain JMS client while refused | "send OK" (message lost); "Queue limit exceeded" |
| `ems-queues`: `sends=refuse` on the request queue `CUSTOMER.REQUEST`, then a Request Reply | 502 "Queue limit exceeded"; after `sends=accept`, the reply as usual |
| `ems-queues`: `refuse` twice; unknown queue; `sends=maybe` | "(already)"; 404; 400 |
| a second route file sending with `#ems` | message arrived; EMS showed one connection for both files |

Before that, the same routes were tested against IBM MQ 9.4 (only the connection factory bean
changed), including a named reply queue: reply received after 1.1 s.
