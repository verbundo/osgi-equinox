# Mocking a plain-text service over HTTP (SWIFT messages)

For services that BW calls with **Send HTTP Request**, posting plain text and expecting no response
body. The sample mocks a service that takes SWIFT messages: `POST /tega/swift` answers
**204 No Content**. The route uses **Groovy** expressions to read the message type and reference
from the message and to choose the response file.

## Route: `routes/tega-swift-mock.camel.yaml`

```yaml
- route:
    id: tega-swift-mock
    from:
      uri: netty-http:http://0.0.0.0:8181/tega/swift
      parameters:
        nettySharedHttpServer: "#mockHttpServer"
      steps:
        - to: bean:recorder?method=record
        # the HTTP body is a stream: Groovy needs it as a String
        - convertBodyTo: java.lang.String
        # message type from the application header block, e.g. {2:I103BANKDEFFXXXXN} -> 103
        - setHeader:
            name: SwiftType
            groovy: "def m = (body =~ /\\{2:[IO](\\d{3})/); m.find() ? m.group(1) : ''"
        # transaction reference, field :20:
        - setHeader:
            name: SwiftRef
            groovy: "def m = (body =~ /(?m)^:20:(.*)$/); m.find() ? m.group(1).trim() : ''"
        - log: "SWIFT MT${header.SwiftType} ref ${header.SwiftRef}"
        - setHeader:
            name: MockDir
            constant: tega/swift
        - setHeader:
            name: MockKey
            groovy: "body.contains('###ERROR###') ? 'error' : (headers.SwiftType ? 'MT' + headers.SwiftType : 'default')"
        - to: bean:mock?method=respond
```

How the response is chosen:
1. A message containing `###ERROR###` (case-sensitive) gets `error.txt`.
2. Otherwise, the file for its message type, e.g. `MT103.txt` for `{2:I103...}` or `{2:O103...}`.
3. No file for that type, or no `{2:` block: `default.txt`, the 204.

In YAML strings in double quotes, a backslash in a Groovy regex is written twice (`\\d`). In a `script`
block (`groovy: |`) it is written once.

## Response files

```
mocks/tega/swift/
├── default.txt          empty
├── default.txt.meta     status=204
├── error.txt            Simulated TEGA error
└── error.txt.meta       status=500
```

To answer one message type differently, add a file named after it. For example, `MT202.txt` with
`MT202.txt.meta` containing `status=422` rejects every MT202. A `.meta` file can also set response
headers (`header.X-Name=value`) and a delay (`delayMs=30000`, to make BW time out); see
[README.md](../README.md#response-options-response-filemeta). Changes apply from the next request.

## Try it

```sh
# 204, no body
curl -i -X POST -H 'Content-Type: text/plain' --data-binary $'{1:F01BANKBEBBAXXX0000000000}{2:I103BANKDEFFXXXXN}{4:\n:20:REF300\n:32A:261211EUR1000,00\n-}' \
     http://localhost:8181/tega/swift

# 500, "Simulated TEGA error"
curl -i -X POST -H 'Content-Type: text/plain' --data-binary $'{2:I103BANKDEFFXXXXN}{4:\n:20:REF301\n:70:###ERROR###\n-}' \
     http://localhost:8181/tega/swift
```

Use `--data-binary`, not `-d`: `-d` drops the line breaks. Without `-H 'Content-Type: ...'`, curl
sends `application/x-www-form-urlencoded`, and the server closes the connection without an answer.

The log shows each message:
```
INFO tega-swift-mock - SWIFT MT103 ref REF300
```

Each message is recorded unchanged in `var/recordings/tega-swift-mock/`. In BW, point the HTTP Client
resource at `<equinox host>:8181` with path `/tega/swift`.

## Tested

With curl:

| Message | Result |
|---|---|
| MT103 | 204, no body; recording identical to the message |
| MT103 containing `###ERROR###` | 500, `Simulated TEGA error` |
| MT202 output message (`{2:O202...}`) | 204 (no `MT202.txt`) |
| text without SWIFT blocks | 204 |
| MT103 with a temporary `MT103.txt` | 200 with its content |
| Content-Type `text/plain`, `application/octet-stream`, `application/xml`, none | 204 |

Not yet tested with BW.
