# mock-responses Specification

## Purpose
Answer requests from the system under test (BW processes calling REST, SOAP over HTTP, JMS or SOAP over JMS backends) with response files from the `mocks/` folder, chosen by the route through the `MockDir` and `MockKey` headers.

## Requirements

### Requirement: Mock settings
The `local.mocks` bundle SHALL read PID `local.mocks` (`etc/local.mocks.cfg`) with `http.host` (default `0.0.0.0`), `http.port` (default `8181`), `mocks.dir` (default `mocks`) and `recordings.dir` (default `var/recordings`). Relative paths SHALL be relative to the Equinox folder.

#### Scenario: Folder change
- **WHEN** `mocks.dir` is changed in `etc/local.mocks.cfg`
- **THEN** later requests read response files from the new folder without a restart

### Requirement: Shared HTTP server
The `local.mocks` bundle SHALL run one HTTP server on `http.host:http.port` and publish it as `mockHttpServer`, so any number of route files can listen on their own paths of the same port with `netty-http:http://0.0.0.0:<port>/<path>?nettySharedHttpServer=#mockHttpServer`. When the host or port changes, the server SHALL restart on the new address.

#### Scenario: Two routes on one port
- **WHEN** one route listens on `/api` and another on `/soap/customer` through `#mockHttpServer`
- **THEN** both answer on port 8181

#### Scenario: Port changed
- **WHEN** `http.port` is changed in `etc/local.mocks.cfg`
- **THEN** the server restarts on the new port and a warning says route files using it must be redeployed

### Requirement: Published beans
The `local.mocks` bundle SHALL publish the beans `mock`, `jdbcMock`, `jmsMock`, `emsQueues` and `recorder` as OSGi services with the service properties `name` and `service.pid` set to the bean name, so routes can call them as `bean:<name>?method=<method>`.

#### Scenario: Bean called from a route
- **WHEN** a route contains `to: bean:mock?method=respond`
- **THEN** the `mock` bean answers the exchange

### Requirement: Response file lookup
The `mock` bean's `respond` method SHALL look for the response file in `MockDir` (relative to `mocks.dir`, or absolute; `mocks.dir` itself when absent) using `MockKey` in this order: the file named exactly by the key; a file with the key's name and any single extension other than `.meta` (first in name order); then the first `default.*` file in the key's folder or any parent folder up to `MockDir`.

#### Scenario: Key without extension
- **WHEN** `MockDir` is `http` and `MockKey` is `GET/api/customers/42`, and `mocks/http/GET/api/customers/42.json` exists
- **THEN** the body of the answer is that file

#### Scenario: Default answer
- **WHEN** no file matches `GET/api/customers/7` but `mocks/http/GET/api/customers/default.json` exists
- **THEN** that default file is used

### Requirement: Key cleaning
Before the lookup, `MockKey` SHALL be cleaned: a query string is dropped, `\` becomes `/`, the characters `: * " < > |` become `_`, leading and trailing `/` are removed and `..` becomes `_`. A key SHALL never select a file outside `MockDir`.

#### Scenario: Escape attempt
- **WHEN** `MockKey` contains `../../etc/passwd`
- **THEN** the lookup stays inside `MockDir`

#### Scenario: Query string in the path
- **WHEN** `MockKey` is `GET/api/customers?active=true`
- **THEN** the lookup uses `GET/api/customers`

### Requirement: Response options in a .meta file
When a properties file `<response file>.meta` exists, the `mock` bean SHALL apply it: `status` sets the HTTP status (default 200), `contentType` replaces the derived content type, each `header.<Name>` sets a response header, `delayMs` waits that many milliseconds before answering, and `template=true` evaluates the file as a Camel Simple template against the request.

#### Scenario: SOAP fault
- **WHEN** the chosen file is `Fault.xml` and `Fault.xml.meta` contains `status=500`
- **THEN** the HTTP answer has status 500

#### Scenario: Template
- **WHEN** the `.meta` file contains `template=true` and the file contains `${header.CustomerId}`
- **THEN** the answer contains the value of the request's `CustomerId` header

### Requirement: Content type from the file name
Without a `contentType` option, `.json`, `.xml`/`.wsdl`/`.xsd`, `.html`, `.csv`, `.txt` and `.pdf` files SHALL get their usual content types (text types with `charset=UTF-8`), and other files `application/octet-stream`. Text, JSON and XML content SHALL be answered as UTF-8 text, other content as bytes.

#### Scenario: XML response
- **WHEN** the chosen file is `getCustomer.xml`
- **THEN** the HTTP answer has content type `text/xml; charset=UTF-8`

### Requirement: HTTP answers
When the exchange came over HTTP, the `mock` bean SHALL remove all request headers except those starting with `Camel` before answering, so that request headers are not echoed in the HTTP response, and set the HTTP status and content type. When no response file is found, the answer SHALL be HTTP 404 with the text "No mock response for key '<key>' in <folder>", and a warning SHALL be logged.

#### Scenario: Unknown key over HTTP
- **WHEN** an HTTP request has a key with no response file and no default
- **THEN** the client gets status 404 with a plain-text message naming the key and folder

#### Scenario: Request headers not echoed
- **WHEN** an HTTP request carries headers such as `SOAPAction` or a form-encoded body
- **THEN** the response carries only the headers set by the mock

### Requirement: Non-HTTP answers
When the exchange did not come over HTTP (for example JMS), the `mock` bean SHALL keep the message headers and set `MockFound` to `true` or `false`, and `MockFile` to the path of the file used relative to `mocks.dir`. When no file is found, the body SHALL be the "No mock response" text.

#### Scenario: JMS request with a match
- **WHEN** a JMS route calls the `mock` bean and the key matches `jms/customer/getCustomer.xml`
- **THEN** the body is that file, `MockFound` is `true` and `MockFile` is `jms/customer/getCustomer.xml`
