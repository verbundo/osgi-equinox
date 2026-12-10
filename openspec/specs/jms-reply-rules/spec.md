# jms-reply-rules Specification

## Purpose
Let BW JMS Request Reply activities get canned replies from any number of request queues, with the reply chosen per request by rules on the message content (XPath), its `JMSType` or its JMS properties, and a default reply per queue.

## Requirements

### Requirement: One route per request queue
The EMS route file SHALL define the reply route as a route template with the parameter `queue`, so that each request queue is mocked by one `templatedRoute` entry. The route for queue `Q` SHALL consume from `Q`, record the request, and answer it with the `jmsMock` bean using `MockDir` `ems/Q`.

#### Scenario: Two queues
- **WHEN** the route file has `templatedRoute` entries for `CUSTOMER.REQUEST` and `ORDER.REQUEST`
- **THEN** requests on each queue are answered from `mocks/ems/CUSTOMER.REQUEST/` and `mocks/ems/ORDER.REQUEST/` respectively

### Requirement: Reply selection
The `jmsMock` bean's `respond` method SHALL choose the reply file in `MockDir` as: the `reply` of the first rule in `MockDir/rules.json` whose conditions all hold (`default` when the rule has no `reply`); else the file named after the request's `JMSType`; else `default.*`. It SHALL read `rules.json` on every request. The file SHALL be looked up and answered as by the `mock` bean, including its `.meta` options.

#### Scenario: Rule matches
- **WHEN** `rules.json` has `{"xpath": "/getCustomer/id = '42'", "reply": "customer-42.xml"}` and the request body is `<getCustomer><id>42</id></getCustomer>`
- **THEN** the reply body is `customer-42.xml`

#### Scenario: No rule matches
- **WHEN** no rule matches and the request has no `JMSType`
- **THEN** the reply is the queue's `default.*` file

### Requirement: Rule conditions
A rule SHALL match when all of its given conditions hold: `xpath`, an XPath 1.0 expression evaluated as boolean on the request body (a body that is not XML does not match); `jmsType`, equal to the request's `JMSType`; `method`, equal to the HTTP method, case ignored (never matching a JMS request); `properties`, each named request property equal to the given value, or present for `"*"`. The values of `jmsType`, `method` and `properties` MAY be lists, and SHALL then match when the request's value is one of them. A rule without conditions SHALL match every request.

#### Scenario: Property condition
- **WHEN** a rule has `"properties": {"operation": "*"}` and the request has no property `operation`
- **THEN** the rule does not match

#### Scenario: Several methods and values
- **WHEN** a rule has `"method": ["GET", "HEAD"]` and `"properties": {"X-Env": ["test", "uat"]}`
- **THEN** a GET or HEAD request with header `X-Env: uat` matches, and a POST request or a request with `X-Env: prod` does not

### Requirement: Namespaces
Without `namespaces` in the rule or at the top of `rules.json` (`{"namespaces": {...}, "rules": [...]}`), the XPath SHALL be evaluated with namespaces ignored, on local names only. With `namespaces`, it SHALL be evaluated namespace-aware with the declared prefixes, the rule's own declarations taking precedence.

#### Scenario: Unpredictable prefix
- **WHEN** a rule without `namespaces` has `/getCustomer/id = '42'` and the request is `<ns0:getCustomer xmlns:ns0="http://example.com/customer"><ns0:id>42</ns0:id></ns0:getCustomer>`
- **THEN** the rule matches

### Requirement: Reply options of a rule
`replyProperties` SHALL set JMS properties of the reply on top of those from the `.meta` file, `delayMs` SHALL delay the reply, and `noReply: true` SHALL set `MockNoReply=true`, on which the route sends no reply. The request's properties other than `JMSType`, `JMSCorrelationID` and `JMSMessageID` SHALL not be copied to the reply.

#### Scenario: No reply
- **WHEN** the matching rule has `"noReply": true`
- **THEN** no reply is sent and BW's Request Reply times out

### Requirement: Mistakes do not stop the mock
An invalid `rules.json` SHALL be ignored, a rule with an invalid XPath skipped, and a `reply` file that does not exist SHALL lead to the `default.*` reply, each with a warning in the log. Every reply SHALL be logged with the queue folder, the rule that matched (or "no rule matched") and the key used.

#### Scenario: Missing reply file
- **WHEN** the matching rule names `reply` `missing-file` and no such file exists
- **THEN** a warning names the rule and file, and the reply is `default.*`

### Requirement: Rules for XML over HTTP
The `respond` method of the `jmsMock` bean SHALL also answer HTTP requests with the same `rules.json`. For HTTP, `properties` conditions SHALL match request headers and query parameters, `replyProperties` SHALL become response headers, and the reply file's `.meta` SHALL give the HTTP status. The sample route `http-xml-mock` SHALL take the rules folder from the URL path below `/xml` (`mocks/http-xml/<path>/`) and SHALL NOT let `..` in the path leave `mocks/http-xml`.

#### Scenario: XML POST chosen by XPath
- **WHEN** BW posts `<getOrders xmlns="http://example.com/order"><customerId>42</customerId></getOrders>` to `/xml/orders`
- **THEN** the mock answers with `mocks/http-xml/orders/orders-42.xml` and the header `X-Mock-Rule: orders-42`

#### Scenario: Status from the reply file
- **WHEN** a rule chooses `customer-not-found.xml` and its `.meta` has `status=404`
- **THEN** the HTTP response status is 404
