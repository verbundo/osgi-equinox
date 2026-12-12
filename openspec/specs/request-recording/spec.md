# request-recording Specification

## Purpose
Keep a file for every request a mock receives, so tests and testers can check what the system under test actually sent.

## Requirements

### Requirement: One file per request
The `recorder` bean's `record` method SHALL write the current message to `<recordings.dir>/<folder>/<yyyyMMdd-HHmmss-SSS>_<sequence>.txt`, where `<folder>` is the `MockRecordDir` header if set (relative to `recordings.dir`, or absolute) or else the route id, and `<sequence>` is a six-digit counter. The folder SHALL be created when missing. The path SHALL be put in the `MockRecording` header.

#### Scenario: Record an HTTP request
- **WHEN** the `rest-mock` route calls `bean:recorder?method=record` for a request
- **THEN** a new file appears in `var/recordings/rest-mock/`

#### Scenario: Custom folder
- **WHEN** the route sets `MockRecordDir` to `crm/customers` before recording
- **THEN** the file is written to `var/recordings/crm/customers/`

### Requirement: Recording content
The file SHALL contain `# route:`, `# endpoint:` and `# time:` lines, then the message headers sorted by name as `Name: value` with line breaks escaped, then an empty line, then the body unchanged. Headers with null values and headers starting with `CamelNetty`, `CamelJms` or `Mock` SHALL be left out.

#### Scenario: SOAP request recorded
- **WHEN** a SOAP request with a `SOAPAction` header is recorded
- **THEN** the file lists `SOAPAction: ...` among the headers and ends with the SOAP envelope as received

### Requirement: Body still usable after recording
Recording SHALL leave the message body readable for the following steps of the route.

#### Scenario: Record then match on body
- **WHEN** a route records the request and then selects the response with an XPath or JSONPath expression on the body
- **THEN** the expression sees the original body
