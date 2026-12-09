# Mocking a SOAP service that BW calls (SOAP over HTTP)

> Status: the route and all response files below are tested with curl (SOAP 1.1 and 1.2).
> They are in [examples/mocks-demo](../../examples/mocks-demo): `routes/soap-services.camel.yaml`
> and `mocks/soap/services/CustomerService/`.

This page covers a BW process that calls an external SOAP service: an Invoke activity on a SOAP
reference binding. The mock stands in for that service. One route serves any number of services,
with one folder per service and one response file per operation.

For error cases (SOAP faults, HTTP errors, timeouts, invalid responses), see
[soap-faults.md](soap-faults.md). For the single-service route, see [http-soap.md](http-soap.md).

## Point BW at the mock

The service's endpoint address is the only thing to change in BW. Usually it is a module property
used by the SOAP reference binding (or its HTTP Client resource). Set it for the test profile to:

```
http://localhost:8181/services/CustomerService
```

Choose the path after `/services/` freely: it becomes the folder name under
`mocks/soap/services/`. A second service, such as `http://localhost:8181/services/OrderService`,
gets its own folder, `mocks/soap/services/OrderService/`.

## How the response is chosen

```
POST /services/CustomerService            operation getCustomer
  -> mocks/soap/services/CustomerService/getCustomer.xml
```

The route takes the operation from the first of these that is present:

| Source | Typical sender | Example | Operation |
|---|---|---|---|
| `SOAPAction` header | SOAP 1.1 | `SOAPAction: "http://example.com/customer/getCustomer"` | `getCustomer` |
| `action` in the Content-Type | SOAP 1.2 | `Content-Type: application/soap+xml; charset=UTF-8; action="urn:getCustomer"` | `getCustomer` |
| first element in the SOAP Body | any, when there is no action | `<cus:getCustomer>` | `getCustomer` |

The action is cut after its last `/`, `#` or `:`. An empty `SOAPAction: ""` counts as no action.

The action is not always the name of the request element. When they differ, as with
`SOAPAction: "urn:CustomerService/lookup"` and Body `<cus:CustomerLookupRequest>`, the file is
named after the action: `lookup.xml`. If you're unsure, send one request and read the route's log
line in `equinox.out`:

```
soap-services - SOAP /CustomerService operation getCustomer -> services/CustomerService/getCustomer
```

The part after `->` is the response file path under `mocks/soap/`, without its extension.

### Missing files

The lookup falls back to the nearest `default.*` file, first in the operation's folder, then in the
service folder. The sample's `CustomerService/default.xml` answers any unknown operation with a
SOAP fault naming the file it looked for. Without any `default.*`, the answer is an HTTP 404 with
a plain-text "No mock response" message. BW reports that as an HTTP error, not as a SOAP fault.

## The route

`routes/soap-services.camel.yaml`:

```yaml
- route:
    id: soap-services
    from:
      uri: netty-http:http://0.0.0.0:8181/services
      parameters:
        matchOnUriPrefix: true
        nettySharedHttpServer: "#mockHttpServer"
      steps:
        - to: bean:recorder?method=record
        - setHeader:
            name: MockDir
            constant: soap
        - setHeader:
            name: SoapOperation
            simple: "${header.SOAPAction}"
        - choice:
            when:
              - simple: "${header.SoapOperation} == null || ${header.SoapOperation} == '' || ${header.SoapOperation} == '\"\"'"
                steps:
                  - setHeader:
                      name: SoapOperation
                      simple: "${header.Content-Type.replaceAll('^(?:.*;\\s*action=\"?([^\";]*)\"?.*|.*)$', '$1')}"
        - choice:
            when:
              - simple: "${header.SoapOperation} == null || ${header.SoapOperation} == ''"
                steps:
                  - setHeader:
                      name: SoapOperation
                      xpath:
                        expression: "local-name(/*[local-name()='Envelope']/*[local-name()='Body']/*[1])"
                        resultType: java.lang.String
        - setHeader:
            name: SoapOperation
            simple: "${header.SoapOperation.replaceAll('\"', '').replaceAll('^.*[/#:]', '')}"
        - setHeader:
            name: MockKey
            simple: "services${header.CamelHttpPath}/${header.SoapOperation}"
        - log: "SOAP ${header.CamelHttpPath} operation ${header.SoapOperation} -> ${header.MockKey}"
        - to: bean:mock?method=respond
```

Drop it into `routes/`; it starts at once. Each request is recorded in `recordings/soap-services/`.

## A response for an operation

`mocks/soap/services/CustomerService/getCustomer.xml`:

```xml
<soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/" xmlns:cus="http://example.com/customer">
  <soapenv:Body>
    <cus:getCustomerResponse>
      <cus:customer>
        <cus:id>42</cus:id>
        <cus:name>John Smith</cus:name>
        <cus:status>ACTIVE</cus:status>
      </cus:customer>
    </cus:getCustomerResponse>
  </soapenv:Body>
</soapenv:Envelope>
```

The response must match the WSDL: the response element's name and namespace, and its child
elements. BW parses the response with the WSDL's schema, so a mismatch shows up as an error of the
Invoke activity, which can look like a problem of the process rather than of the mock. To get a correct skeleton, take a response from the
real service, or generate one from the WSDL (SoapUI, for example, creates sample responses).

**SOAP 1.2:** use the 1.2 envelope namespace `http://www.w3.org/2003/05/soap-envelope`, and set
the content type in a `.meta` file next to the response (`getCustomer.xml.meta`):

```properties
contentType=application/soap+xml; charset=UTF-8
```

Without it, the answer goes out as `text/xml`, the SOAP 1.1 type.

## A different response per request value

Example: `getCustomer` answers from `getCustomer/42.xml` for `<id>42</id>`, and from
`getCustomer/default.xml` for any other id:

```
mocks/soap/services/CustomerService/
├── default.xml                 unknown operation: SOAP fault
├── default.xml.meta            status=500, template=true
└── getCustomer/
    ├── 42.xml                  id 42
    ├── default.xml             any other id (template: echoes the id)
    └── default.xml.meta        template=true
```

Add a step before the `log` step of the route. It reads the id with XPath and appends it to the key,
only for this operation:

```yaml
        - choice:
            when:
              - simple: "${header.MockKey} == 'services/CustomerService/getCustomer'"
                steps:
                  - setHeader:
                      name: CustomerId
                      xpath:
                        expression: "//*[local-name()='getCustomer']/*[local-name()='id']/text()"
                        resultType: java.lang.String
                  - setHeader:
                      name: MockKey
                      simple: "${header.MockKey}/${header.CustomerId}"
```

For more operations, add one `when` per operation to the same `choice`. Write XPath with
`local-name()`, as above, so it doesn't depend on the namespace prefixes BW uses.

## Echoing request values

`template=true` in the `.meta` file evaluates `${...}` expressions in the response file. Headers
set by the route, such as `CustomerId` above, can be used there.
`getCustomer/default.xml`:

```xml
<soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/" xmlns:cus="http://example.com/customer">
  <soapenv:Body>
    <cus:getCustomerResponse>
      <cus:customer>
        <cus:id>${header.CustomerId}</cus:id>
        <cus:name>Test Customer ${header.CustomerId}</cus:name>
        <cus:status>ACTIVE</cus:status>
      </cus:customer>
    </cus:getCustomerResponse>
  </soapenv:Body>
</soapenv:Envelope>
```

`getCustomer/default.xml.meta`:

```properties
template=true
```

A request for id 7 gets `<cus:id>7</cus:id>` and `<cus:name>Test Customer 7</cus:name>`.

## One-way operations

A one-way operation (input only, no output in the WSDL) expects an empty HTTP 202. Create an empty
response file with a `.meta` file:

```
mocks/soap/services/CustomerService/notifyCustomer.xml          (empty)
mocks/soap/services/CustomerService/notifyCustomer.xml.meta     status=202
```

## Try it

```sh
curl -i -H 'Content-Type: text/xml; charset=UTF-8' \
     -H 'SOAPAction: "http://example.com/customer/getCustomer"' \
     -d '<soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/" xmlns:cus="http://example.com/customer">
           <soapenv:Body><cus:getCustomer><cus:id>42</cus:id></cus:getCustomer></soapenv:Body>
         </soapenv:Envelope>' \
     http://localhost:8181/services/CustomerService
```

Results with the sample files:

| Request | Answer |
|---|---|
| `getCustomer`, id 42 | 200, John Smith (`getCustomer/42.xml`) |
| `getCustomer`, id 7 | 200, Test Customer 7 (`getCustomer/default.xml`, template) |
| `notifyCustomer` | 202, empty body |
| `deleteCustomer` (no file) | 500, SOAP fault "No mock for deleteCustomer in services/CustomerService/deleteCustomer" |
| SOAP 1.2, `action="urn:getCustomer"` in the Content-Type | same as SOAP 1.1 |

## Checking what BW sent

Each request is one file in `recordings/soap-services/`: the HTTP headers, an empty line, then the
SOAP envelope. A test can delete the folder before the run and check the files afterwards:

```sh
rm -rf recordings/soap-services
# ... run the BW test ...
ls recordings/soap-services | wc -l                                        # number of calls
grep -l 'getCustomer' recordings/soap-services/*.txt                       # which files were getCustomer calls
grep -h '^SOAPAction:' recordings/soap-services/*.txt                      # SOAP 1.1 actions sent
grep -ho '<cus:id>[^<]*</cus:id>' recordings/soap-services/*.txt          # the ids sent
```

The namespace prefix in the last `grep` is the one BW uses, which may differ from your response
files. Check one recording first.

## Tips

- **One service, several endpoints:** if BW calls the same service at two addresses (for example
  `/services/CustomerService` and `/services/CustomerServiceV2`), give each its own folder, or
  keep one folder and map the path in the route, the way the per-value `choice` maps the key.
- **Reloading:** response files are read at every request; edits apply to the next call. Route
  edits apply when the route file is saved.
- **Ports:** see `etc/local.mocks.cfg` for the HTTP port (8181 by default).
