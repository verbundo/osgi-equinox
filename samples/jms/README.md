# Mocking a JMS service (request/reply)

> For TIBCO EMS, see [tibco-ems/](../tibco-ems/README.md): tested routes for request/reply, recording
> and sending, with the EMS client installed from `thirdparties/tibcoems`.

> **Not tested yet.** The building blocks are the same as for the tested HTTP mocks, but this
> sample has not run against a real EMS or IBM MQ server. Check the points under
> [Before first use](#before-first-use).

The mock listens on a request queue of your JMS server (TIBCO EMS or IBM MQ, running on your
machine) and answers to the request's `JMSReplyTo` with a response file. Camel sets the reply's
`JMSCorrelationID` from the request, so BW's JMS Request Reply activity gets its answer.

## Route: `routes/customer-jms-mock.camel.yaml` (TIBCO EMS)

```yaml
# Message on CUSTOMER.REQUEST with JMSType "getCustomer"  ->  mocks/jms/customer/getCustomer.xml
- beans:
    - name: ems
      type: com.tibco.tibjms.TibjmsConnectionFactory
      properties:
        serverUrl: "{{ems.url}}"
        userName: "{{ems.user}}"
        userPassword: "{{ems.password}}"
- route:
    id: customer-jms-mock
    from:
      uri: jms:queue:CUSTOMER.REQUEST
      parameters:
        connectionFactory: "#ems"
      steps:
        - to: bean:recorder?method=record
        # don't copy the request's own properties into the reply
        - removeHeaders:
            pattern: "*"
            excludePattern: "(JMS|Camel).*"
        - setHeader:
            name: MockDir
            constant: jms/customer
        - setHeader:
            name: MockKey
            simple: "${header.JMSType}"
        - to: bean:mock?method=respond
        - removeHeaders:
            pattern: "Mock*"
```

`etc/camel.routes.customer_jms_mock.cfg` (dashes in the file name become underscores)
```properties
ems.url = tcp://localhost:7222
ems.user = admin
ems.password =
```

## IBM MQ instead of EMS

Replace the bean, and use `#mq` as the connection factory:

```yaml
- beans:
    - name: mq
      type: com.ibm.mq.jakarta.jms.MQConnectionFactory
      properties:
        hostName: "{{mq.host}}"
        port: "{{mq.port}}"
        queueManager: "{{mq.queueManager}}"
        channel: "{{mq.channel}}"
        transportType: 1          # client mode (WMQConstants.WMQ_CM_CLIENT)
```

```properties
mq.host = localhost
mq.port = 1414
mq.queueManager = QM1
mq.channel = DEV.APP.SVRCONN
```

If MQ needs a user, wrap the factory in Spring's `UserCredentialsConnectionFactoryAdapter`
(`org.springframework.jms.connection.UserCredentialsConnectionFactoryAdapter`, properties
`targetConnectionFactory: "#mqRaw"`, `username`, `password`).

A local IBM MQ with these settings is in [docker/ibm-mq](../../docker/ibm-mq/docker-compose.yml)
(`docker compose up -d` there). It creates the queues `CUSTOMER.REQUEST` and `CUSTOMER.SOAP.REQUEST`
used on these pages. Clients connect as user `app`, with the password in
`docker/ibm-mq/secrets/app-password`, so use the credentials adapter.

## Response files

```
mocks/jms/customer/
├── getCustomer.xml          JMSType getCustomer
└── default.xml              anything else
```

`mocks/jms/customer/getCustomer.xml`
```xml
<getCustomerResponse><id>42</id><name>John Smith</name></getCustomerResponse>
```

`header.<Name>=value` in a `.meta` file sets a JMS property on the reply; `delayMs` delays it.
The reply is a TextMessage. For a BytesMessage, add `jmsMessageType: Bytes` to the endpoint parameters.

## Choosing the response another way

**By a value in the message body** (XML):

```yaml
        - setHeader:
            name: MockKey
            xpath:
              expression: "concat('customer-', //*[local-name()='id']/text())"
              resultType: java.lang.String
```

**By a JMS property** set by BW, e.g. `operation`:

```yaml
        - setHeader:
            name: MockKey
            simple: "${header.operation}"
```

**One fixed answer**:

```yaml
        - setHeader:
            name: MockKey
            constant: getCustomer.xml
```

## One-way messages (no reply)

When BW only sends (no `JMSReplyTo`), the route just records the message; the `mock` step can be
left out. The recording in `var/recordings/<route id>/` is what tests check.

## Before first use

1. **Client jars.** Put the JMS client jar(s) into `routes/`; plain jars are wrapped into OSGi
   bundles automatically. Camel 4 needs **Jakarta Messaging** (`jakarta.jms`) clients:
   - IBM MQ: `com.ibm.mq.jakarta.client-<version>.jar` (not `com.ibm.mq.allclient`, which is `javax.jms`).
   - TIBCO EMS: a client that implements `jakarta.jms`. An EMS client that only implements
     `javax.jms` will not work as is.
2. **Known open issue.** In a test with ActiveMQ's client, the route reported
   `ClassNotFoundException` for the connection-factory class although the client jar was in
   `routes/`. If you see this, check with `ssh -p 2222 localhost` and `lb <name>` that the client
   bundle is installed and Active, and look in `configuration/*.log` for FileInstall errors.
3. **Queues.** The request queue must exist on the server (or be auto-created by it).
