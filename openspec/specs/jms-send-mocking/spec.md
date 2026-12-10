# jms-send-mocking Specification

## Purpose
Let BW JMS Send Message activities (one-way messages) be tested against EMS queues whose receiver is mocked: rules decide per message whether it is accepted, rejected or answered with a message to another queue, and a queue can be made to refuse sends so that the activity itself fails.

## Requirements

### Requirement: One route per queue BW sends to
The EMS route file SHALL define the receiving route as a route template `ems-sink` with the parameter `queue`, so that each queue is mocked by one `templatedRoute` entry. The route for queue `Q` SHALL consume from `Q` in a local JMS transaction, never reply, record every delivery, and call the `jmsMock` bean's `consume` method with `MockDir` `ems/Q`.

#### Scenario: Message recorded
- **WHEN** BW sends a message to a queue with an `ems-sink` entry and no `rules.json`
- **THEN** the message is taken off the queue and recorded with its JMS headers and properties

### Requirement: Rules decide the outcome
`consume` SHALL read `MockDir/rules.json` on every message, with the same format and conditions as for replies (`xpath`, `jmsType`, `properties`, `namespaces`), and take the first matching rule. `action` `accept` (the default, also when no rule matches) SHALL take the message off the queue. `action` `reject` SHALL roll the transaction back so EMS delivers the message again, until the delivery whose `JMSXDeliveryCount` reaches `attempts` (default 3), which SHALL take the message off the queue. `delayMs` SHALL delay the outcome. Each outcome SHALL be logged with the queue, the rule and, for `reject`, the delivery count.

#### Scenario: Rejected message
- **WHEN** the matching rule has `"action": "reject", "attempts": 3`
- **THEN** the message is delivered three times: rejected twice, then taken off the queue and logged as dropped

### Requirement: Messages sent by a rule
A matching rule with `send` and an outcome other than `reject` SHALL send a message to `send.to` (a queue name, or `queue:`/`topic:` and a name). Its body SHALL be the file `send.body` in `MockDir` (looked up and processed as by the `mock` bean, including `.meta` and templates evaluated against the received message), or the received message's body without `send.body`. It SHALL carry `send.jmsType`, the properties `send.properties`, and as `JMSCorrelationID` the received message's `JMSCorrelationID`, else its `JMSMessageID`; the received message's other properties SHALL not be copied. A failed send SHALL be logged as a warning and SHALL NOT roll back the received message.

#### Scenario: Error notification
- **WHEN** the matching rule has `"send": {"to": "CUSTOMER.ERRORS", "body": "error.xml", "jmsType": "OrderError"}` and the received message has `JMSCorrelationID` `corr-7`
- **THEN** a message with the body of `error.xml`, `JMSType` `OrderError` and `JMSCorrelationID` `corr-7` is sent to `CUSTOMER.ERRORS`

#### Scenario: Destination missing
- **WHEN** the `send.to` queue does not exist on the server
- **THEN** a warning "could not send to ..." is logged and the received message is accepted, not redelivered

### Requirement: Refusing sends to a queue
The `emsQueues` bean, called by the route `ems-queues` on `/admin/ems/queue/<name>`, SHALL on `POST ?sends=refuse` set the queue's `maxmsgs` to 1 and `overflowPolicy` to `rejectIncoming` through the EMS admin API and put one blocker message (property `MockRefuseSends=true`, carrying the previous `maxmsgs` and `overflowPolicy`) on it, so that the server rejects further persistent messages. On `POST ?sends=accept` it SHALL restore the previous values (unlimited and default for values that were inherited) and remove the blocker. `GET` SHALL report the state. The `ems-reply` and `ems-sink` routes SHALL not consume the blocker (selector `MockRefuseSends IS NULL`). The connection SHALL be `#ems` or `?connection=<name>`, and the admin user `adminUser`/`adminPassword` of that connection, else its user.

#### Scenario: BW's send fails
- **WHEN** `POST /admin/ems/queue/CUSTOMER.EVENTS?sends=refuse` was called and BW sends a persistent message to `CUSTOMER.EVENTS`
- **THEN** the send fails with the EMS error "Queue limit exceeded"

#### Scenario: Sends accepted again
- **WHEN** `POST /admin/ems/queue/CUSTOMER.EVENTS?sends=accept` is called after a refusal
- **THEN** the queue's previous `maxmsgs` and `overflowPolicy` are back, the blocker is gone and sends succeed

#### Scenario: Unknown queue
- **WHEN** the queue does not exist on the EMS server
- **THEN** the answer is HTTP 404 naming the queue

### Requirement: Admin API as a fragment
The EMS admin API jar SHALL be installed as a fragment of the bundle `com.tibco.tibjms` (`wrap:com.tibco.tibjms` in `plugins.lock`), because it adds a class to the package `com.tibco.tibjms`. The `local.mocks` bundle SHALL use it by reflection, so it builds and runs without it; without it, the `emsQueues` bean SHALL answer HTTP 503.

#### Scenario: Admin API missing
- **WHEN** the fragment `com.tibco.tibjms.admin` is not installed
- **THEN** `ems-queues` answers 503 saying the admin API bundle is missing
