# Mocking a SOAP service over HTTP

This page shows a route for a single SOAP service. For several services in one route, SOAP 1.2
actions and one-way operations, see [soap-services/](../soap-services/README.md); for faults, HTTP errors and
timeouts, see [soap-services/faults.md](../soap-services/faults.md).

The response is chosen by the SOAPAction header (the part after the last `/`, `#` or `:`). If there
is no SOAPAction, as is usual with SOAP 1.2, the name of the first element in the SOAP Body (the
operation) is used. Unknown operations get a SOAP fault.

## Route: `routes/soap-customer-mock.camel.yaml`

```yaml
# POST http://localhost:8181/soap/customer
#   SOAPAction: "http://example.com/customer/getCustomer"  ->  mocks/soap/customer/getCustomer.xml
- route:
    id: soap-customer-mock
    from:
      uri: netty-http:http://0.0.0.0:8181/soap/customer
      parameters:
        nettySharedHttpServer: "#mockHttpServer"
      steps:
        - to: bean:recorder?method=record
        - setHeader:
            name: MockDir
            constant: soap/customer
        - setHeader:
            name: MockKey
            simple: "${header.SOAPAction.replaceAll('\"', '').replaceAll('^.*[/#:]', '')}"
        - choice:
            when:
              - simple: "${header.MockKey} == null || ${header.MockKey} == ''"
                steps:
                  - setHeader:
                      name: MockKey
                      xpath:
                        expression: "local-name(/*[local-name()='Envelope']/*[local-name()='Body']/*[1])"
                        resultType: java.lang.String
        - to: bean:mock?method=respond
```

Use one route (and one `MockDir`) per service endpoint. The path in the URI is the path in the
service's endpoint URL that BW calls.

## Response files

```
mocks/soap/customer/
├── getCustomer.xml          operation getCustomer
├── default.xml              any other operation
└── default.xml.meta         ... answered with HTTP 500 (SOAP fault)
```

`mocks/soap/customer/getCustomer.xml`
```xml
<soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/" xmlns:cus="http://example.com/customer">
  <soapenv:Body>
    <cus:getCustomerResponse>
      <cus:id>42</cus:id>
      <cus:name>John Smith</cus:name>
    </cus:getCustomerResponse>
  </soapenv:Body>
</soapenv:Envelope>
```

`mocks/soap/customer/default.xml` and `default.xml.meta`
```xml
<soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/">
  <soapenv:Body>
    <soapenv:Fault>
      <faultcode>soapenv:Client</faultcode>
      <faultstring>No mock for this operation</faultstring>
    </soapenv:Fault>
  </soapenv:Body>
</soapenv:Envelope>
```
```properties
status=500
```

For SOAP 1.2 responses use the 1.2 envelope (`http://www.w3.org/2003/05/soap-envelope`) and add
`contentType=application/soap+xml; charset=UTF-8` to the `.meta` file.

## Try it

```sh
curl -i -X POST -H 'Content-Type: text/xml' \
     -H 'SOAPAction: "http://example.com/customer/getCustomer"' \
     -d '<e:Envelope xmlns:e="http://schemas.xmlsoap.org/soap/envelope/"><e:Body><x/></e:Body></e:Envelope>' \
     http://localhost:8181/soap/customer
```

In BW, override the SOAP service endpoint URL (or the HTTP Client resource) to
`http://<equinox host>:8181/soap/customer`.

## Variations

**Different answers per request value** (e.g. customer id): combine the operation with a value from
the body. `getCustomer` for id 42 → `mocks/soap/customer/getCustomer/42.xml`; other ids →
`mocks/soap/customer/getCustomer/default.xml`. Add these steps after the `choice`:

```yaml
        - setHeader:
            name: CustomerId
            xpath:
              expression: "//*[local-name()='id']/text()"
              resultType: java.lang.String
        - setHeader:
            name: MockKey
            simple: "${header.MockKey}/${header.CustomerId}"
```

**Echo request values**: set them as headers in the route (as `CustomerId` above), mark the
response `template=true` in its `.meta`, and use `${header.CustomerId}` in the file.
