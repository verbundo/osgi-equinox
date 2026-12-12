# Mock samples

Samples for mocking the backends of TIBCO BW processes with Camel YAML routes running in Equinox.
Each folder holds one sample: its documentation (`README.md`, sometimes more pages) and the files it
needs, laid out like the Equinox folder (`routes/`, `mocks/`, sometimes `etc/`).

| Sample | Backend mocked | Status |
|---|---|---|
| [rest/](rest/README.md) | REST/JSON over HTTP; response chosen by method and path, or by a value in the body | tested |
| [http-soap/](http-soap/README.md) | SOAP over HTTP, one service | tested |
| [http-xml/](http-xml/README.md) | XML over HTTP (BW Send HTTP Request): response chosen by XPath rules, headers and query parameters, one folder per URL path | tested with curl; not yet with BW |
| [http-swift/](http-swift/README.md) | Plain text over HTTP (SWIFT messages), 204 No Content; response chosen with Groovy expressions | tested with curl; not yet with BW |
| [soap-services/](soap-services/README.md) | SOAP services called by BW: many services in one route, SOAP 1.1 and 1.2, per-value and echoed responses, one-way operations | tested |
| [soap-services/faults.md](soap-services/faults.md) | SOAP error cases: declared and undeclared faults, HTTP errors, timeouts, invalid responses | tested with curl; BW side not tested |
| [jdbc/](jdbc/README.md) | Database (through the mock JDBC driver): setup and reference | tested |
| [jdbc/query.md](jdbc/query.md) | JDBC Query activity (SELECT) | tested |
| [jdbc/update.md](jdbc/update.md) | JDBC Update activity (INSERT, UPDATE, DELETE, batch) | tested |
| [jdbc/sql-direct.md](jdbc/sql-direct.md) | SQL Direct activity (SQL built at runtime) | tested |
| [tibco-ems/](tibco-ems/README.md) | TIBCO EMS: replying to BW's JMS Request Reply on any number of queues, with replies chosen by XPath; accepting, rejecting or answering what BW sends, or making the send fail; recording what BW sends, sending test messages to BW | tested against EMS 8.3; not yet with BW |
| [jms/](jms/README.md) | JMS request/reply (TIBCO EMS, IBM MQ) | not tested yet |
| [jms/soap-over-jms.md](jms/soap-over-jms.md) | SOAP over JMS | not tested yet |
| [ibm-mq/](ibm-mq/README.md) | IBM MQ Put activity (local IBM MQ in `docker/ibm-mq`) | queue checks and failures tested; Equinox routes not tested yet |
| [ibm-mq/publish.md](ibm-mq/publish.md) | Publishing a test message to IBM MQ for a BW listener, optionally waiting for its reply | tested (script); Equinox route not tested yet |

Not mocks, but starting points for other work:

| Sample | What it shows |
|---|---|
| [camel-basics/](camel-basics/) | plain Camel routes in XML and YAML, and route settings from `etc/camel.routes.<name>.cfg` |
| [hello-camel/](hello-camel/) | a Java OSGi bundle with Camel routes, built with its `build.sh` and dropped into `routes/` |

## Features

The samples are grouped into **features**, listed in [features.properties](features.properties):
`rest`, `soap`, `xml`, `swift`, `jdbc`, `ems` and `mq`. Choose them in `bootstrap.properties`
(created by the first `java Bootstrap.java`, not in git), or on the command line, which also saves
the choice:

```sh
java Bootstrap.java features --features rest,soap,ems   # choose and install
java Bootstrap.java features                            # list them, install what changed
```

Bootstrap copies the `routes/`, `mocks/` and `etc/` files of the chosen features into the Equinox
folder. The routes start at once, no restart needed. A feature you take out of the list is removed
again: its files are deleted, unless you changed them.

- **Changed copies are kept.** Edit the copies in `routes/` and `mocks/`, try them, and copy what you
  want to keep back to the sample. Bootstrap lists the copies that differ from the sample;
  `--overwrite` replaces them with the sample's version.
- **Files in `etc/`** (server addresses, passwords) are created when missing and never replaced: set
  them once per machine.
- **Prerequisites.** Bootstrap warns when a chosen feature misses something, such as the TIBCO EMS
  client jar for `ems` or the IBM MQ client jar for `mq`, and prints what is left to set.
- **Not in git.** The copies in `routes/`, `mocks/` and `etc/` are not committed; only the starter
  mock `hello-mock` (`curl http://localhost:8181/hello/world`) is. Mocks for the team belong in a
  folder under `samples/`, added as a feature in `features.properties`.

The `jms` sample and the two non-mock samples (`camel-basics`, `hello-camel`) are no features:
`jms` is a template to edit (it listens on the same EMS queue as `ems`). Copy them by hand:
`cp -r samples/jms/routes samples/jms/mocks .`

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
| `jmsMock` | `to: bean:jmsMock?method=respond` / `?method=consume` | Answers a JMS or HTTP request with the reply file chosen by `MockDir/rules.json` (XPath, JMSType, properties or HTTP headers), or decides per rule what happens to a message sent without reply. See [tibco-ems/](tibco-ems/README.md#ems-reply-mocking-services-that-bw-calls-with-jms-request-reply) and [http-xml/](http-xml/README.md). |
| `emsQueues` | `to: bean:emsQueues?method=handle` | Makes a TIBCO EMS queue refuse sends, so BW's JMS Send Message fails. See [tibco-ems/](tibco-ems/README.md#ems-queues-making-bws-send-fail). |
| `recorder` | `to: bean:recorder?method=record` | Writes the request to `var/recordings/<route id>/`. Call it first. |
| `#<name>` JMS connection | `connectionFactory: "#ems"` in a `jms:` endpoint | One shared JMS connection per `etc/local.jms-<name>.cfg`, for all route files. See [tibco-ems/](tibco-ems/README.md#shared-jms-connections). |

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
several statements. [http-swift/](http-swift/README.md) is a complete sample.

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

Each request becomes one file in `var/recordings/<route id>/` (or the folder given in the `MockRecordDir`
header): `# route/endpoint/time` lines, the headers as `Name: value`, an empty line, then the body.
File names sort by time, e.g. `20261206-151648-019_000008.txt`. Tests can delete the folder before a
run and inspect it afterwards.

### Settings

- `etc/local.mocks.cfg`: HTTP host and port, `mocks.dir`, `recordings.dir`.
- `etc/local.jms-<name>.cfg`: a shared JMS connection `#<name>` (class, server, user).
- `etc/camel.routes.<file name>.cfg`: values for `{{key}}` placeholders in one route file. Dashes in
  the file name become underscores: `rest-mock.camel.yaml` reads `etc/camel.routes.rest_mock.cfg`.
