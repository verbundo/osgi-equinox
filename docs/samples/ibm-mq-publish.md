# Publishing a test message to IBM MQ, optionally waiting for the reply

This is the reverse of [ibm-mq-put.md](ibm-mq-put.md). Here the BW process under test **reads** from
MQ, for example a process started by an MQ Listener (or a JMS Receive on IBM MQ). The test does two
things:

1. it publishes a test message to the queue the process listens on;
2. optionally, it waits for the reply the process sends and checks it.

[docker/ibm-mq/mq-send.sh](../../docker/ibm-mq/mq-send.sh) does both through the MQ messaging REST
API, so a test needs only `curl`, not an MQ client. Everything on this page except the
[Equinox route](#from-equinox-not-tested-yet) is tested against the local IBM MQ in
[docker/ibm-mq](../../docker/ibm-mq/docker-compose.yml).

## Queues

The queues must exist in [mqsc/20-mocks.mqsc](../../docker/ibm-mq/mqsc/20-mocks.mqsc). The samples
use `CUSTOMER.REQUEST`, which BW listens on, and `CUSTOMER.REPLY`, which BW replies to. Both are
already defined. Point the BW process's MQ Connection at the local queue manager as described in
[ibm-mq-put.md](ibm-mq-put.md#bw-configuration).

Use a reply queue that only this test reads. The reply is matched by CorrelId, so replies to earlier
requests do not disturb the test, but they stay on the queue until it is cleared.

## Publish only (one-way)

```sh
cd docker/ibm-mq
./mq-send.sh CUSTOMER.REQUEST ../../tests/messages/order-1001.xml     # a file
echo '<ping/>' | ./mq-send.sh CUSTOMER.REQUEST -                     # standard input
```

The whole file becomes **one** message, including its line breaks, with format `MQSTR`. Add `-v` to
print the MsgId that MQ assigned:

```
sent to CUSTOMER.REQUEST, MsgId ID:414d5120514d31202020202020202020ac81166b04320040
```

Other request options:

| Option | Effect |
|---|---|
| `-c <id>` | CorrelId of the request: `ID:` followed by 48 hex digits, or text (up to 24 characters, padded with zero bytes) |
| `-P` | persistent message (default: not persistent) |

## Publish and wait for the reply

```sh
./mq-send.sh -r CUSTOMER.REPLY -t 30 CUSTOMER.REQUEST request.xml
```

This sets the request's **ReplyToQ** to `CUSTOMER.REPLY` (ReplyToQMgr `QM1`), then waits up to 30
seconds for a message on `CUSTOMER.REPLY` whose **CorrelId** matches. The reply body goes to standard
output, or to a file with `-o reply.xml`. With `-v`, the reply's MQ headers are printed on standard
error:

```
sent to CUSTOMER.REQUEST, MsgId ID:414d5120514d31202020202020202020ac81166b072b0040
ibm-mq-md-correlationid: ID:414d5120514d31202020202020202020ac81166b072b0040
ibm-mq-md-messageid: ID:414d5120514d31202020202020202020ac81166b082b0040
ibm-mq-md-persistence: nonPersistent
...
<getCustomerResponse>...</getCustomerResponse>
```

The exit status tells the test what happened:

| Exit status | Meaning |
|---|---|
| `0` | sent; with `-r`, the reply was received |
| `1` | no reply within the timeout: `No reply on CUSTOMER.REPLY with CorrelId ID:... within 30s` |
| `2` | error, e.g. unknown queue: `Send to NO.SUCH.QUEUE failed: HTTP 404 ... reason code is 2085` |

### Which CorrelId the reply carries

How BW sets the reply's CorrelId depends on the process. Choose the matching mode accordingly:

| BW's reply has CorrelId = | Use | Example |
|---|---|---|
| the request's **MsgId** (the usual MQ convention) | default | `./mq-send.sh -r CUSTOMER.REPLY CUSTOMER.REQUEST req.xml` |
| the request's **CorrelId** (passed through) | `-k` with `-c` | `./mq-send.sh -k -c ORDER-1001 -r CUSTOMER.REPLY CUSTOMER.REQUEST req.xml` |

If the reply arrives but `mq-send.sh` times out, the CorrelId does not match. Run the test once, then
browse the reply queue to see what BW set:

```sh
docker exec ibm-mq /opt/mqm/samp/bin/amqsbcg CUSTOMER.REPLY QM1 | grep -E 'MsgId|CorrelId'
```

## In a test script

```sh
#!/bin/sh
cd /home/vadym/tools/equinox/docker/ibm-mq
MSG=../../tests/messages

./mq-send.sh -r CUSTOMER.REPLY -t 30 -o /tmp/reply.xml CUSTOMER.REQUEST $MSG/get-customer-42.xml || exit 1
diff -u $MSG/get-customer-42.expected.xml /tmp/reply.xml || { echo "unexpected reply"; exit 1; }

# a process that must NOT reply, e.g. for an invalid request: expect exit status 1
./mq-send.sh -r CUSTOMER.REPLY -t 10 CUSTOMER.REQUEST $MSG/invalid.xml
[ $? -eq 1 ] || { echo "expected no reply"; exit 1; }
```

When the BW process also calls mocked backends, check their recordings too (`recordings/<route id>/`),
or the queues described in [ibm-mq-put.md](ibm-mq-put.md).

## Without the script

The script makes two REST calls. Any HTTP tool (curl, Postman, SoapUI, a test framework) can make the
same calls. Use basic authentication as `app`, and send the header `ibm-mq-rest-csrf-token` with any
value.

Send:
```sh
curl -k -u app:passw0rd -H 'ibm-mq-rest-csrf-token: x' \
  -H 'Content-Type: text/plain;charset=utf-8' \
  -H 'ibm-mq-md-replyTo: CUSTOMER.REPLY' \
  --data-binary @request.xml -D - \
  https://localhost:9443/ibmmq/rest/v3/messaging/qmgr/QM1/queue/CUSTOMER.REQUEST/message
```
The answer is `201` with the header `ibm-mq-md-messageId: ID:414d51...`.

Wait for the reply. This is a destructive get, waiting up to 30 seconds:
```sh
curl -k -u app:passw0rd -H 'ibm-mq-rest-csrf-token: x' -X DELETE -D - \
  'https://localhost:9443/ibmmq/rest/v3/messaging/qmgr/QM1/queue/CUSTOMER.REPLY/message?correlationId=ID:414d51...&wait=30000'
```
The answer is `200` with the reply as body and MQMD fields as `ibm-mq-md-*` headers, or `204` if
nothing arrived in time.

Request headers available: `ibm-mq-md-replyTo`, `ibm-mq-md-correlationId` (`ID:` + 48 hex digits),
`ibm-mq-md-persistence` (`persistent` / `nonPersistent`).

## Limits of the REST API

On this MQ version (9.4.1), the messaging REST API sends **text only**:
- A body of type `application/octet-stream` is refused with HTTP 415.
- **Message properties** could not be set: every `ibm-mq-usr` header form tried was refused (HTTP 400)
  or ignored.

For a binary message, or one with properties, for example a JMS message whose `JMSType` BW selects
on, use the route below.

## From Equinox (not tested yet)

A Camel route can publish too. It is triggered by an HTTP call and returns the reply as the HTTP
answer. It needs the Jakarta IBM MQ client in Equinox (see [jms.md](jms.md#before-first-use)) and the
`mqRaw` / `mq` beans and `etc/` settings from [ibm-mq-put.md](ibm-mq-put.md#option-2-record-each-message-in-equinox).

`routes/mq-publisher.camel.yaml`
```yaml
# POST http://localhost:8181/mq/send/<queue>[?replyTo=<queue>&timeout=<ms>]  with the message as body
- beans:
    # ... mqRaw and mq as in ibm-mq-put.md ...
- route:
    id: mq-publisher
    from:
      uri: netty-http:http://0.0.0.0:8181/mq/send
      parameters:
        nettySharedHttpServer: "#mockHttpServer"
        httpMethodRestrict: POST
        matchOnUriPrefix: true
      steps:
        - setHeader:
            name: Queue
            simple: "${header.CamelHttpPath.replaceFirst('^/', '')}"
        # HTTP headers would otherwise become JMS properties; keep only what is needed
        - removeHeaders:
            pattern: "*"
            excludePattern: "Camel.*|Queue|replyTo|timeout|JMSType"
        - filter:
            simple: "${header.timeout} == null"
            steps:
              - setHeader:
                  name: timeout
                  constant: "30000"
        - choice:
            when:
              - simple: "${header.replyTo} != null"
                steps:
                  # wait for the reply whose CorrelId is the request's MsgId
                  - toD: "jms:queue:${header.Queue}?connectionFactory=#mq&exchangePattern=InOut&replyTo=${header.replyTo}&replyToType=Exclusive&useMessageIDAsCorrelationID=true&requestTimeout=${header.timeout}"
            otherwise:
              steps:
                - toD: "jms:queue:${header.Queue}?connectionFactory=#mq&exchangePattern=InOnly"
                - setBody:
                    constant: "sent"
        - removeHeaders:
            pattern: "*"
            excludePattern: "Camel.*"
```

```sh
curl --data-binary @request.xml -H 'JMSType: getCustomer' \
  'http://localhost:8181/mq/send/CUSTOMER.REQUEST?replyTo=CUSTOMER.REPLY&timeout=30000'
```

- **Message type:** the route sends a JMS text message. A `JMSType` request header is passed on.
- **JMS header block:** messages sent through JMS carry a JMS header block (MQRFH2). If BW reads the
  queue with native MQ activities and does not expect the block, set `PROPCTL(NONE)` on that queue in
  `20-mocks.mqsc`; the queue manager then delivers the plain body to it. A JMS Receive in BW needs
  the block, to see `JMSType` and other properties.
- **Timeout:** when no reply arrives in time, Camel fails the exchange with `ExchangeTimedOutException`.
  The HTTP caller then gets a 500.
- **Reply queue:** `replyToType=Exclusive` means the route takes every message from the reply queue.
  Do not let another consumer read the same reply queue.
