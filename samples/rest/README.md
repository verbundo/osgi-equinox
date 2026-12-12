# Mocking a REST service

The response is chosen by HTTP method and path. Add an endpoint by adding a file; no route change needed.

To choose the response by the content of a posted XML body (XPath), see [http-xml/](../http-xml/README.md).

## Route: `routes/rest-mock.camel.yaml`

```yaml
# GET http://localhost:8181/api/customers/42  ->  mocks/http/GET/api/customers/42.json
- route:
    id: rest-mock
    from:
      uri: netty-http:http://0.0.0.0:8181/api
      parameters:
        matchOnUriPrefix: true                 # everything under /api
        nettySharedHttpServer: "#mockHttpServer"
      steps:
        - to: bean:recorder?method=record
        - setHeader:
            name: MockDir
            constant: http
        - setHeader:
            name: MockKey
            simple: "${header.CamelHttpMethod}/api${header.CamelHttpPath}"
        - to: bean:mock?method=respond
```

`CamelHttpPath` is the path after the route's own path (`/api`), so the key repeats `/api`.

## Response files

```
mocks/http/
├── GET/api/customers/
│   ├── 42.json                  GET /api/customers/42
│   ├── default.json             GET /api/customers/<any other id>
│   └── default.json.meta        ... answered with 404
└── POST/api/
    ├── customers.json           POST /api/customers
    └── customers.json.meta      ... 201, Location header, template
```

`mocks/http/GET/api/customers/42.json`
```json
{"id": 42, "name": "John Smith", "status": "ACTIVE"}
```

`mocks/http/GET/api/customers/default.json` and `default.json.meta`
```json
{"error": "customer not found"}
```
```properties
status=404
```

`mocks/http/POST/api/customers.json` and `customers.json.meta` (echo a request value back)
```json
{"id": 100, "result": "created", "requestedName": "${jsonpath($.name)}"}
```
```properties
status=201
template=true
header.Location=/api/customers/100
```

## Try it

```sh
curl -i http://localhost:8181/api/customers/42        # 200, 42.json
curl -i http://localhost:8181/api/customers/7         # 404, default.json
curl -i -X POST -H 'Content-Type: application/json' \
     -d '{"name":"Alice"}' http://localhost:8181/api/customers   # 201, "requestedName": "Alice"
```

In BW, point the HTTP Client resource (host/port) at the Equinox machine, port 8181.

## Variations

**Query string in the key**: `GET /api/customers?status=ACTIVE` → `GET/api/customers/status=ACTIVE.json`

```yaml
        - setHeader:
            name: MockKey
            simple: "${header.CamelHttpMethod}/api${header.CamelHttpPath}/${header.CamelHttpQuery}"
```

**Choose by a value in the JSON body**: `POST /orders {"customerId": "42"}` → `mocks/orders/customer-42.json`,
unknown customers → `mocks/orders/default.json`

```yaml
- route:
    id: orders-mock
    from:
      uri: netty-http:http://0.0.0.0:8181/orders
      parameters:
        nettySharedHttpServer: "#mockHttpServer"
      steps:
        - to: bean:recorder?method=record
        - setHeader:
            name: MockDir
            constant: orders
        - setHeader:
            name: CustomerId
            jsonpath:
              expression: "$.customerId"
              resultType: java.lang.String
              suppressExceptions: true      # missing field -> null -> default file
        - setHeader:
            name: MockKey
            simple: "customer-${header.CustomerId}"
        - to: bean:mock?method=respond
```

**Fixed response, no file lookup** (the response file is named in the route):

```yaml
        - setHeader:
            name: MockKey
            constant: health/ok.json
```

**Slow backend**: put `delayMs=5000` into the response file's `.meta` to test BW timeouts.
