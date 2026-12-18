# Mock samples

Samples for mocking the backends of TIBCO BW processes with Camel YAML routes running in Equinox.

| Sample | Backend mocked | Status |
|---|---|---|
| [rest.md](rest.md) | REST/JSON over HTTP | tested |
| [http-soap.md](http-soap.md) | SOAP over HTTP | tested |
| [http-xml.md](http-xml.md) | XML over HTTP (BW Send HTTP Request): response chosen by XPath rules, headers and query parameters, one folder per URL path | tested with curl; not yet with BW |
| [http-swift.md](http-swift.md) | Plain text over HTTP (SWIFT messages), 204 No Content; response chosen with Groovy expressions | tested with curl; not yet with BW |
| [soap-invoke.md](soap-invoke.md) | SOAP services called by BW: many services in one route, SOAP 1.1 and 1.2, per-value and echoed responses, one-way operations | tested |
| [soap-faults.md](soap-faults.md) | SOAP error cases: declared and undeclared faults, HTTP errors, timeouts, invalid responses | tested with curl; BW side not tested |
| [jdbc.md](jdbc.md) | Database (through the mock JDBC driver): setup and reference | tested |
| [jdbc-query.md](jdbc-query.md) | JDBC Query activity (SELECT) | tested |
| [jdbc-update.md](jdbc-update.md) | JDBC Update activity (INSERT, UPDATE, DELETE, batch) | tested |
| [jdbc-sql-direct.md](jdbc-sql-direct.md) | SQL Direct activity (SQL built at runtime) | tested |
| [tibco-ems.md](tibco-ems.md) | TIBCO EMS: replying to BW's JMS Request Reply on any number of queues, with replies chosen by XPath; accepting, rejecting or answering what BW sends, or making the send fail; recording what BW sends, sending test messages to BW; creating missing queues, topics, factories, users and other EMS objects at start | tested against EMS 8.3; not yet with BW |
| [kafka.md](kafka.md) | Kafka: creating missing topics (partitions, replication factor, topic configs) at start on a local broker | tested against Kafka 4.4.0; no Kafka routes yet |
| [kafka-ssl.md](kafka-ssl.md) | Kafka over SSL: creating JKS keystore and truststore with keytool, adding an SSL listener to a default Kafka installation | tested against Kafka 4.4.0; mutual TLS not tested |
| [jms.md](jms.md) | JMS request/reply (TIBCO EMS, IBM MQ) | not tested yet |
| [jms-soap.md](jms-soap.md) | SOAP over JMS | not tested yet |
| [ibm-mq-publish.md](ibm-mq-publish.md) | Publishing a test message to IBM MQ for a BW listener, optionally waiting for its reply | tested (script); Equinox route not tested yet |
| [ibm-mq-put.md](ibm-mq-put.md) | IBM MQ Put activity (local IBM MQ in `docker/ibm-mq`) | queue checks and failures tested; Equinox routes not tested yet |
| [sftp.md](sftp.md) | SFTP server for BW SFTP activities: one folder for downloads and uploads, recording, failures and delays chosen by the route | tested with OpenSSH sftp; not yet with BW |

## How a mock works

1. A route file (`*.camel.yaml`) is dropped into `routes/`. It is started at once, reloaded when
   it changes and stopped when it is deleted. Each file runs in its own CamelContext.
2. The route receives the request, records it, decides which **response file** to answer with,
   and returns that file's content.
3. Response files live under `mocks/`. Changes to them apply to the next request.

## Building blocks available in every route

| Name | Use in YAML | What it does |
|---|---|---|
| `#mockHttpServer` | `nettySharedHttpServer: "#mockHttpServer"` in a `netty-http` endpoint | One HTTP port (8181) shared by all route files. |
| `mock` | `to: bean:mock?method=respond` | Answers with the response file chosen by the `MockDir` and `MockKey` headers. |
| `jdbcMock` | `to: bean:jdbcMock?method=respond` | Answers the mock JDBC driver from `mocks/jdbc/*.json`. |
| `jmsMock` | `to: bean:jmsMock?method=respond` / `?method=consume` | Answers a JMS or HTTP request with the reply file chosen by `MockDir/rules.json` (XPath, JMSType, properties or HTTP headers), or decides per rule what happens to a message sent without reply. See [tibco-ems.md](tibco-ems.md#ems-reply-mocking-services-that-bw-calls-with-jms-request-reply) and [http-xml.md](http-xml.md). |
| `emsQueues` | `to: bean:emsQueues?method=handle` | Makes a TIBCO EMS queue refuse sends, so BW's JMS Send Message fails. See [tibco-ems.md](tibco-ems.md#ems-queues-making-bws-send-fail). |
| `recorder` | `to: bean:recorder?method=record` | Writes the request to `recordings/<route id>/`. Call it first. |
| `direct-vm:sftp-mock` | `from: uri: direct-vm:sftp-mock` | Receives every operation of the SFTP mock server (port 2022); the route can record it and make it fail. See [sftp.md](sftp.md). |
| `#<name>` JMS connection | `connectionFactory: "#ems"` in a `jms:` endpoint | One shared JMS connection per `etc/local.jms-<name>.cfg`, for all route files. See [tibco-ems.md](tibco-ems.md#shared-jms-connections). |

Always give the method (`?method=respond`, `?method=record`). Without it, Camel may pick the wrong one.

### Choosing the response file (`mock` bean)

- `MockDir`: folder of response files, relative to `mocks/`.
- `MockKey`: file to answer with, relative to `MockDir`, with or without extension.
  `GET/api/customers/42` finds `GET/api/customers/42.json`.
- No such file: the nearest `default.*` in the key's folder or a parent folder (up to `MockDir`).
  No default either: HTTP 404 with a "No mock response" text.
- Content-Type comes from the extension (`.json`, `.xml`, `.txt`, `.csv`, ...).

### Response options (`<response file>.meta`)

An optional properties file next to a response file, e.g. `42.json.meta`:

```properties
# HTTP status (HTTP only)
status=404
# instead of the type derived from the extension
contentType=text/plain
# extra response header (HTTP) or message property (JMS)
header.X-Request-Id=mock-1
# wait before answering, e.g. to test timeouts
delayMs=2000
# evaluate ${...} Camel Simple expressions in the file, e.g. ${header.id} or ${jsonpath($.name)}
template=true
```

### Sending test requests with curl

Always give a `Content-Type` (`-H 'Content-Type: text/xml'`, `application/json`, `text/plain`).
`curl -d` without one sends `application/x-www-form-urlencoded`, and when the body is not form data
(XML, JSON, plain text) the HTTP server closes the connection without an answer (`curl: (52) Empty
reply from server`). BW and other real clients always send a content type.

### Expression languages

Routes can use the Camel languages `simple`, `xpath`, `jsonpath` and `groovy`. Use Simple for short
checks (`${bodyAs(String)} contains '###ERROR###'`). Use Groovy when you need regexes, numbers or
several statements. [http-swift.md](http-swift.md) is a complete sample.

Over HTTP the body arrives as a stream. Convert it to a String first, or Groovy fails with
"No signature of method: ...StreamCache.contains()". With the String, a Groovy expression can use
`body`, `headers`, `request` and `exchange`:

```yaml
      steps:
        - convertBodyTo: java.lang.String
        # a value from the message: field :20: of a SWIFT message
        - setHeader:
            name: SwiftRef
            groovy: "def m = (body =~ /(?m)^:20:(.*)$/); m.find() ? m.group(1).trim() : 'none'"
        # several statements
        - script:
            groovy: |
              def amount = (request.body =~ /:32A:\d{6}([A-Z]{3})([\d,]+)/)
              if (amount.find()) {
                exchange.message.setHeader('Currency', amount.group(1))
                exchange.message.setHeader('Amount', new BigDecimal(amount.group(2).replace(',', '.')))
              }
        # a condition
        - choice:
            when:
              - groovy: "body.contains('###ERROR###') || (headers.Amount ?: 0) > 10000"
                steps:
                  - setHeader: {name: MockKey, constant: error}
```

### Recordings

Each request becomes one file in `recordings/<route id>/` (or the folder given in the `MockRecordDir`
header): `# route/endpoint/time` lines, the headers as `Name: value`, an empty line, then the body.
File names sort by time, e.g. `20261206-151648-019_000008.txt`. Tests can delete the folder before a
run and inspect it afterwards.

### Settings

- `etc/local.mocks.cfg`: HTTP host and port, `mocks.dir`, `recordings.dir`.
- `etc/local.jms-<name>.cfg`: a shared JMS connection `#<name>` (class, server, user).
- `etc/camel.routes.<file name>.cfg`: values for `{{key}}` placeholders in one route file. Dashes in
  the file name become underscores: `rest-mock.camel.yaml` reads `etc/camel.routes.rest_mock.cfg`.
