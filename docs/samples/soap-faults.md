# SOAP error cases: faults, HTTP errors, timeouts, invalid responses

> Status: every case below was tested with curl against the route in [soap-invoke.md](soap-invoke.md)
> (status codes, content types, bodies and delays). How BW reports each case is described from
> its documented behavior, not tested here. Check it once with your process.

This page shows how to make the SOAP mock fail in the ways a real service can, to test a BW
process's error handling. It builds on the route and folder layout of [soap-invoke.md](soap-invoke.md).

## Which request gets the error

The sample uses one request value per error case: `getCustomer` with a given `id` answers from
`getCustomer/<id>.*` (the per-value step in [soap-invoke.md](soap-invoke.md#a-different-response-per-request-value)).
A test then triggers an error by sending that id, and the normal cases keep working.

```
mocks/soap/services/CustomerService/
├── default.xml, .meta          unknown operation: SOAP fault (500)
└── getCustomer/
    ├── 42.xml                  normal answer
    ├── default.xml, .meta      normal answer for any other id
    ├── 404.xml, .meta          declared fault CustomerNotFoundFault (500)
    ├── 400.xml, .meta          SOAP 1.2 fault (500, application/soap+xml)
    ├── 503.txt, .meta          HTTP 503 with an HTML page, no SOAP
    ├── 408.xml, .meta          normal answer after 5 seconds (timeout)
    └── 502.xml                 HTTP 200 with HTML instead of SOAP (invalid response)
```

The ids are only names; pick any values your test data can carry. To make every call fail instead,
see [Switching an error on for a whole test](#switching-an-error-on-for-a-whole-test).

## Overview

| Case | Response file | `.meta` | What BW should see |
|---|---|---|---|
| [Declared fault](#declared-fault) | SOAP Fault with `<detail>` | `status=500` | the fault declared in the WSDL, which a Catch can handle by name |
| [Undeclared fault](#undeclared-fault) | SOAP Fault without `<detail>` | `status=500` | a generic SOAP fault |
| [SOAP 1.2 fault](#soap-12-fault) | 1.2 Fault | `status=500`, `contentType=application/soap+xml; charset=UTF-8` | as above, for SOAP 1.2 bindings |
| [HTTP error](#http-error-without-soap) | HTML or text | `status=503` | an HTTP or transport error, not a SOAP fault |
| [Timeout](#timeout) | normal response | `delayMs=` above BW's timeout | a timeout error |
| [Invalid response](#invalid-response) | not SOAP, status 200 | none | a parse error |
| [Connection refused](#connection-refused) | none | none | a connection error |

## Declared fault

A fault declared in the WSDL operation has a `<detail>` element matching the fault message's
element. BW raises that fault by name.

`getCustomer/404.xml`:

```xml
<soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/" xmlns:cus="http://example.com/customer">
  <soapenv:Body>
    <soapenv:Fault>
      <faultcode>soapenv:Client</faultcode>
      <faultstring>Customer 404 not found</faultstring>
      <detail>
        <cus:CustomerNotFoundFault>
          <cus:id>404</cus:id>
          <cus:reason>NOT_FOUND</cus:reason>
        </cus:CustomerNotFoundFault>
      </detail>
    </soapenv:Fault>
  </soapenv:Body>
</soapenv:Envelope>
```

`getCustomer/404.xml.meta`:

```properties
status=500
```

The element inside `<detail>` must have the exact name and namespace of the WSDL's fault element,
and its content must match that schema. Otherwise BW may treat it as an undeclared fault.
SOAP 1.1 requires HTTP 500 for faults.

To echo the requested id in the fault, use `${header.CustomerId}` instead of `404` and add
`template=true` to the `.meta` file, as in [soap-invoke.md](soap-invoke.md#echoing-request-values).

## Undeclared fault

A server error without detail, such as an unexpected exception in the real service. The sample's
`CustomerService/default.xml` is one, used for unknown operations:

```xml
<soapenv:Envelope xmlns:soapenv="http://schemas.xmlsoap.org/soap/envelope/">
  <soapenv:Body>
    <soapenv:Fault>
      <faultcode>soapenv:Server</faultcode>
      <faultstring>No mock for ${header.SoapOperation} in ${header.MockKey}</faultstring>
    </soapenv:Fault>
  </soapenv:Body>
</soapenv:Envelope>
```

`default.xml.meta`:

```properties
status=500
template=true
```

## SOAP 1.2 fault

SOAP 1.2 uses a different envelope namespace and fault structure (`Code`, `Reason`, `Detail`), and
the content type `application/soap+xml`.

`getCustomer/400.xml`:

```xml
<env:Envelope xmlns:env="http://www.w3.org/2003/05/soap-envelope" xmlns:cus="http://example.com/customer">
  <env:Body>
    <env:Fault>
      <env:Code><env:Value>env:Sender</env:Value></env:Code>
      <env:Reason><env:Text xml:lang="en">Invalid customer id</env:Text></env:Reason>
      <env:Detail>
        <cus:InvalidRequestFault><cus:field>id</cus:field></cus:InvalidRequestFault>
      </env:Detail>
    </env:Fault>
  </env:Body>
</env:Envelope>
```

`getCustomer/400.xml.meta`:

```properties
status=500
contentType=application/soap+xml; charset=UTF-8
```

Use `env:Sender` for errors in the request and `env:Receiver` for errors on the service's side
(the SOAP 1.2 versions of `Client` and `Server`).

## HTTP error without SOAP

A proxy, load balancer or application server in front of the real service may answer with an
HTML error page instead of a SOAP fault. BW then reports an HTTP or transport error, not a fault.

`getCustomer/503.txt`:

```
HTTP Status 503 - Service Unavailable
```

`getCustomer/503.txt.meta`:

```properties
status=503
contentType=text/html; charset=UTF-8
```

Other useful statuses: `401` or `403` for authentication problems, `404` for a wrong endpoint
path, `500` with a non-SOAP body for a crashed service.

## Timeout

`delayMs` makes the mock wait before answering. Set it above the timeout configured for the
Invoke in BW (on the SOAP reference binding or its HTTP Client resource), so that BW gives up
first.

`getCustomer/408.xml` is a copy of the normal answer `42.xml`, with this `getCustomer/408.xml.meta`:

```properties
delayMs=5000
```

To test that BW does **not** time out on a slow but acceptable answer, set `delayMs` just below
the timeout instead.

The mock keeps one thread busy per waiting request. Keep the delays as short as your test allows.

## Invalid response

HTTP 200 with something that is not a SOAP envelope, such as an HTML page from a captive proxy or
a truncated body. BW fails to parse the response.

`getCustomer/502.xml`, with no `.meta` file:

```html
<html><body>Proxy error</body></html>
```

Other variations: an empty file (200 with no body); valid SOAP whose response element doesn't
match the WSDL (wrong namespace or a missing required element), to test schema errors.

## Connection refused

Nothing listens at the address. Either point the BW endpoint property at an unused port, such as
`http://localhost:8199/services/CustomerService`, or take the route out of service by moving
`routes/soap-services.camel.yaml` out of `routes/`. In the second case the port stays open (other
routes use it), so BW gets an HTTP 404, not a refused connection.

## Switching an error on for a whole test

Response files are read at every request, so a test script can swap them while the container
runs. Example: every `getCustomer` call fails with a 503, whatever the id:

```sh
D=mocks/soap/services/CustomerService
mkdir -p $D/off && mv $D/getCustomer $D/off/               # set the normal answers aside
mkdir -p $D/getCustomer
cp $D/off/getCustomer/503.txt      $D/getCustomer/default.txt
cp $D/off/getCustomer/503.txt.meta $D/getCustomer/default.txt.meta

# ... run the BW test ...

rm -rf $D/getCustomer && mv $D/off/getCustomer $D/ && rmdir $D/off   # restore
```

Choose the error by copying a different file to `default.*`: `404.xml` for the declared fault,
`408.xml` for the timeout. Keep the extension of the file you copy.

## Checking the requests

The failed calls are recorded too, in `recordings/soap-services/`. A test of retry logic can count
the calls BW made:

```sh
grep -l '<cus:id>503</cus:id>' recordings/soap-services/*.txt | wc -l
```

(The `cus:` prefix is the one BW uses in its request; check one recording first.)
