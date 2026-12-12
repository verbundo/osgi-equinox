# Mocking an XML service over HTTP

For services that BW calls with **Send HTTP Request** (or a REST/XML binding), posting XML that is
not SOAP. The response is chosen by **rules on the request**:
- XPath on the XML body;
- HTTP headers;
- query parameters.

Each URL path has its own folder with a `rules.json`, the response files and a default response. To
add an endpoint, add a folder; the route doesn't change.

Other ways to mock HTTP:
- **By URL path only**, with no look at the body: [rest/](../rest/README.md). This works for XML too: the
  response is `mocks/http/POST/api/orders.xml`.
- **SOAP, by operation**: [http-soap/](../http-soap/README.md) and [soap-services/](../soap-services/README.md).

## Route: `routes/http-xml-mock.camel.yaml`

```yaml
# POST http://localhost:8181/xml/orders     ->  mocks/http-xml/orders/rules.json
# POST http://localhost:8181/xml/customers  ->  mocks/http-xml/customers/rules.json
- route:
    id: http-xml-mock
    from:
      uri: netty-http:http://0.0.0.0:8181/xml
      parameters:
        matchOnUriPrefix: true                 # everything under /xml
        nettySharedHttpServer: "#mockHttpServer"
      steps:
        - to: bean:recorder?method=record
        - setHeader:
            name: MockDir
            simple: "http-xml${header.CamelHttpPath.replaceAll('[.][.]+', '')}"
        - to: bean:jmsMock?method=respond
```

`CamelHttpPath` is the path after `/xml`. A request to `/xml/orders` therefore uses
`mocks/http-xml/orders/`, and `/xml/v2/orders` uses `mocks/http-xml/v2/orders/`. The `replaceAll`
removes `..`, so a request cannot reach files outside `mocks/http-xml`.

The `jmsMock` bean is the one that answers JMS requests in [tibco-ems/](../tibco-ems/README.md). The same
rules work for HTTP; the log lines start with `Mock rules <folder>`.

## Response files

```
mocks/http-xml/
├── orders/                              POST /xml/orders (namespace-aware rules)
│   ├── rules.json
│   ├── orders-42.xml
│   ├── customer-not-found.xml(.meta)    404
│   ├── order-created.xml(.meta)         201, Location header, values from the request
│   ├── order-created-express.xml(.meta)
│   ├── server-error.xml(.meta)          500
│   └── default.xml(.meta)               400: no rule matched
└── customers/                           POST /xml/customers (namespaces ignored)
    ├── rules.json
    ├── customer-42.xml
    └── default.xml
```

Changes to the files apply from the next request. The same files are in this folder.

## Choosing the response

1. The rules in `rules.json` are checked in order. The first rule whose conditions all hold chooses
   the response file.
2. No rule matches: `default.*` in the folder.
3. No `default.*` either: 404 with a "No mock response" text.

The response's Content-Type comes from the file extension (`.xml` gives `text/xml`). A `.meta` file
next to a response file sets its HTTP status and headers, as for every mock; see
[README.md](../README.md#response-options-response-filemeta).

### rules.json

`mocks/http-xml/orders/rules.json`:

```json
{
  "namespaces": {
    "o": "http://example.com/order"
  },
  "rules": [
    {
      "description": "forced error: request header X-Test-Mode: fail",
      "properties": {"X-Test-Mode": "fail"},
      "reply": "server-error.xml"
    },
    {
      "description": "orders of customer 42",
      "xpath": "/o:getOrders/o:customerId = '42'",
      "reply": "orders-42.xml",
      "replyProperties": {"X-Mock-Rule": "orders-42"}
    },
    {
      "description": "customer 7 does not exist: 404",
      "xpath": "/o:getOrders/o:customerId = '7'",
      "reply": "customer-not-found.xml"
    },
    {
      "description": "customer ids starting with 9: answer after 30 s, longer than BW's timeout",
      "xpath": "starts-with(/o:getOrders/o:customerId, '9')",
      "reply": "orders-42.xml",
      "delayMs": 30000
    },
    {
      "description": "high-priority order: express confirmation",
      "xpath": "/o:createOrder[@priority = 'HIGH']",
      "reply": "order-created-express.xml"
    },
    {
      "description": "any other new order",
      "xpath": "/o:createOrder",
      "reply": "order-created.xml"
    }
  ]
}
```

| Field | Meaning |
|---|---|
| `xpath` | Condition on the request body: an XPath 1.0 expression. It matches when its result is true, a non-empty node set or a non-empty string. A body that is not XML matches no `xpath` rule |
| `method` | Condition on the HTTP method: one, e.g. `"POST"`, or a list, e.g. `["GET", "HEAD"]`. Case is ignored |
| `properties` | Condition on HTTP request headers and query parameters, e.g. `{"X-Test-Mode": "fail"}` or `{"mode": "slow"}` for `?mode=slow`. A value can be a list of allowed values: `{"X-Env": ["test", "uat"]}`. Header names are case-insensitive, values are not; `"*"` means "present with any value". `CamelHttpPath` can be matched too |
| `namespaces` | Prefixes for the `xpath`; see [Namespaces](#namespaces) |
| `reply` | Response file in the folder, with or without extension. Its `.meta` applies. Without `reply`: `default.*` |
| `replyProperties` | Extra response headers, on top of those in the response file's `.meta` |
| `delayMs` | Wait this long before answering, e.g. longer than BW's timeout |
| `description` | Free text, shown in the log |

`jmsType` and `noReply` are for JMS and have no effect over HTTP.

**By HTTP method**: with `method`, one folder answers several methods on the same path, e.g. with a
different response for `DELETE`:

```json
[
  {"description": "read",      "method": ["GET", "HEAD"], "reply": "order.xml"},
  {"description": "cancel",    "method": "DELETE",        "reply": "order-cancelled.xml"},
  {"description": "create 42", "method": "POST", "xpath": "/createOrder/customerId = '42'", "reply": "order-created.xml"},
  {"description": "test envs", "method": ["POST", "PUT"], "properties": {"X-Env": ["test", "uat"]}, "reply": "order-test.xml"}
]
```

A rule with `method` never matches a JMS request.

All conditions in a rule must hold. A rule without conditions matches every request, so put it last
as a catch-all, or use `default.*`. More XPath forms:
- several values in one rule: `/order/type = 'B2B' and /order/amount > 1000`;
- by root element: `local-name(/*) = 'getOrders'`;
- anywhere in the document: `//customerId = '42'`;
- `count(//item) > 10`;
- the element exists: `/getCustomer/vip`.

### Namespaces

**Without `namespaces`** in the file or the rule, namespaces are ignored and the XPath uses local
names. `/getCustomer/id` matches `<ns0:getCustomer xmlns:ns0="...">`, `<getCustomer xmlns="...">`
and `<getCustomer>` alike. This is usually what you want with BW, whose prefixes (`ns0`, `tns`, ...)
are not predictable. `mocks/http-xml/customers/rules.json` works this way:

```json
[
  {
    "description": "customer 42 (namespaces ignored: matches any prefix or none)",
    "xpath": "/getCustomer/id = '42'",
    "reply": "customer-42.xml"
  },
  {
    "description": "query parameter ?mode=slow: answer after 5 s",
    "properties": {"mode": "slow"},
    "reply": "customer-42.xml",
    "delayMs": 5000
  }
]
```

**With `namespaces`**, matching is exact, as in `orders/rules.json`. Rules for orders then:
- match the request whatever prefix it uses for `http://example.com/order`, or with no prefix
  (`xmlns="..."`);
- don't match `<getOrders>` without a namespace.

Every element in the XPath needs a prefix, including those in the request's default namespace:
XPath 1.0 has no default namespace. A rule can add its own prefixes with `"namespaces"` inside the
rule. For more detail, see
[tibco-ems/](../tibco-ems/README.md#sample-xpath-with-namespaces); the rules are the same.

## Echoing request values

Put `template=true` in the response's `.meta`, and use `${xpath(...)}` in the file. In
`mocks/http-xml/orders/order-created.xml`:

```xml
<o:createOrderResponse xmlns:o="http://example.com/order">
  <o:orderId>5001</o:orderId>
  <o:customerId>${xpath(/*[local-name()='createOrder']/*[local-name()='customerId']/text())}</o:customerId>
  <o:status>ACCEPTED</o:status>
</o:createOrderResponse>
```

`order-created.xml.meta`:
```properties
# 201 Created; ${...} takes values from the request
status=201
template=true
header.Location=/xml/orders/5001
```

The XPath in a template has no prefixes declared, so use `local-name()` for namespaced requests.
Other `${...}` Camel Simple expressions work too, e.g. `${header.X-Request-Id}`.

## Try it

Always send a `Content-Type`; without one, the server closes the connection without answering.

```sh
# 200, orders-42.xml, header X-Mock-Rule: orders-42 (any prefix works)
curl -i -X POST -H 'Content-Type: text/xml' \
     -d '<ns0:getOrders xmlns:ns0="http://example.com/order"><ns0:customerId>42</ns0:customerId></ns0:getOrders>' \
     http://localhost:8181/xml/orders

# 404, customer-not-found.xml
curl -i -X POST -H 'Content-Type: text/xml' \
     -d '<getOrders xmlns="http://example.com/order"><customerId>7</customerId></getOrders>' \
     http://localhost:8181/xml/orders

# 201, order-created-express.xml with customerId 77 from the request
curl -i -X POST -H 'Content-Type: text/xml' \
     -d '<o:createOrder xmlns:o="http://example.com/order" priority="HIGH"><o:customerId>77</o:customerId></o:createOrder>' \
     http://localhost:8181/xml/orders

# 500, server-error.xml, whatever the body
curl -i -X POST -H 'Content-Type: text/xml' -H 'X-Test-Mode: fail' -d '<x/>' http://localhost:8181/xml/orders

# 400, default.xml: no namespace, so no rule matches
curl -i -X POST -H 'Content-Type: text/xml' -d '<getOrders><customerId>42</customerId></getOrders>' \
     http://localhost:8181/xml/orders

# 200 after 5 s (query parameter rule)
curl -i -X POST -H 'Content-Type: text/xml' -d '<getCustomer><id>1</id></getCustomer>' \
     'http://localhost:8181/xml/customers?mode=slow'
```

The log shows which rule chose the response:
```
Mock rules orders: rules.json #2 (orders of customer 42) -> orders-42.xml
Mock rules orders: no rule matched -> default
```

Each request is recorded in `var/recordings/http-xml-mock/`.

In BW, point the HTTP Client resource (or the request's host, port and path) at
`http://<equinox host>:8181/xml/orders`.

## Tested

With curl against the route and files above:

| Case | Result |
|---|---|
| `getOrders` 42 with prefix `ns0` | 200, `orders-42.xml`, `X-Mock-Rule: orders-42` |
| `getOrders` 42 without a namespace | 400, `default.xml` |
| `getOrders` 7 with a default namespace | 404 from `.meta` |
| `createOrder priority="HIGH"` / without priority | 201, express / normal confirmation, `Location` header, `customerId` echoed |
| header `x-test-mode: fail` (lower case) | 500, `server-error.xml` |
| `getOrders` 9 | no answer within 3 s (curl gave up) |
| `customers`: prefixed `id` 42, `?mode=slow`, other | `customer-42.xml`; the same after 5 s; `default.xml` |
| `method` rules: GET, DELETE, POST + XPath; PUT and unmatched POST; `?CamelHttpMethod=DELETE` on a GET | each its own file; `default.xml`; the GET file |
| `method: ["GET", "head"]`: GET and HEAD | both match |
| `properties` `{"X-Env": ["test", "uat"]}` with POST: `uat` / `prod`; PUT with `test` | match / `default.xml` / `default.xml` (method not allowed) |
| `jmsType` list `["a", "b"]` (header `JMSType`): `b` / `c` | match / `default.xml` |
| `properties` `{"X-Any": ["*"]}` | any value matches |
| path with `%2e%2e`, unknown path | 404 "No mock response", stays inside `mocks/http-xml` |

Not yet tested with BW.
