# Mocking a SOAP service over JMS

> **Not tested yet.** Same status as the [JMS sample](README.md): read its
> [Before first use](README.md#before-first-use) section first.

BW's SOAP over JMS binding follows the W3C SOAP/JMS specification: the request is a JMS message
whose body is the SOAP envelope, with properties such as `SOAPJMS_soapAction`,
`SOAPJMS_contentType`, `SOAPJMS_bindingVersion` and `SOAPJMS_targetService`. The mock picks the
response by `SOAPJMS_soapAction` (or by the operation element if it is empty) and replies to
`JMSReplyTo` with the SOAP/JMS properties BW expects.

## Route: `routes/customer-soapjms-mock.camel.yaml` (TIBCO EMS)

```yaml
# SOAP request on CUSTOMER.SOAP.REQUEST, SOAPJMS_soapAction ".../getCustomer"
#   -> mocks/soapjms/customer/getCustomer.xml
- beans:
    - name: ems
      type: com.tibco.tibjms.TibjmsConnectionFactory
      properties:
        serverUrl: "{{ems.url}}"
        userName: "{{ems.user}}"
        userPassword: "{{ems.password}}"
- route:
    id: customer-soapjms-mock
    from:
      uri: jms:queue:CUSTOMER.SOAP.REQUEST
      parameters:
        connectionFactory: "#ems"
      steps:
        - to: bean:recorder?method=record
        - setHeader:
            name: MockKey
            simple: "${header.SOAPJMS_soapAction.replaceAll('\"', '').replaceAll('^.*[/#:]', '')}"
        - choice:
            when:
              - simple: "${header.MockKey} == null || ${header.MockKey} == ''"
                steps:
                  - setHeader:
                      name: MockKey
                      xpath:
                        expression: "local-name(/*[local-name()='Envelope']/*[local-name()='Body']/*[1])"
                        resultType: java.lang.String
        # don't copy the request's properties into the reply
        - removeHeaders:
            pattern: "*"
            excludePattern: "(JMS|Camel).*|MockKey"
        - setHeader:
            name: MockDir
            constant: soapjms/customer
        - to: bean:mock?method=respond
        - removeHeaders:
            pattern: "Mock*"
        # properties of a SOAP/JMS reply
        - setHeader:
            name: SOAPJMS_bindingVersion
            constant: "1.0"
        - setHeader:
            name: SOAPJMS_contentType
            constant: "text/xml; charset=utf-8"
```

`etc/camel.routes.customer_soapjms_mock.cfg`
```properties
ems.url = tcp://localhost:7222
ems.user = admin
ems.password =
```

For IBM MQ, replace the bean as shown in [jms/](README.md#ibm-mq-instead-of-ems).

## Response files

```
mocks/soapjms/customer/
├── getCustomer.xml          operation getCustomer
├── default.xml              any other operation (SOAP fault)
└── default.xml.meta         ... marked as fault for SOAP/JMS
```

`mocks/soapjms/customer/getCustomer.xml`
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

`mocks/soapjms/customer/default.xml` and `default.xml.meta`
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
header.SOAPJMS_isFault=true
```

## Things to check with your BW binding

- **Message type.** BW's SOAP/JMS binding can send Text or Bytes messages and may expect the same
  type back. For Bytes, add `jmsMessageType: Bytes` to the endpoint parameters.
- **SOAP 1.2.** Use `SOAPJMS_contentType` `application/soap+xml; charset=utf-8` and a SOAP 1.2
  envelope in the response files.
- **Destination.** The queue name is the one in the BW SOAP/JMS binding (or in the WSDL's
  `jms:` address); the mock must listen on the same server and queue.
- **Recordings** in `var/recordings/customer-soapjms-mock/` show the `SOAPJMS_*` properties BW really
  sends; use them to adjust the key selection if needed.
