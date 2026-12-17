# jdbc-mocking Specification

## Purpose
Let BW JDBC activities run against canned answers instead of a real database: a JDBC driver sends each statement over HTTP to Equinox, where the `jdbcMock` bean answers it from JSON definitions selected by SQL text and parameters.

## Requirements

### Requirement: Mock JDBC driver
The driver `local.jdbcmock.MockDriver` in `jdbc-mock-driver/dist/jdbc-mock-driver.jar` SHALL run on Java 8 or later without other libraries, register itself through `META-INF/services/java.sql.Driver`, and accept URLs `jdbc:mock:<http or https URL>[;option=value...]`. User and password SHALL be ignored.

#### Scenario: Bad URL
- **WHEN** the part after `jdbc:mock:` is not an http or https URL
- **THEN** connecting fails with an `SQLException` with SQLState `08001`

### Requirement: Connection options
The options `productName` and `productVersion` (what the database metadata reports, default `MockDB` and `1.0`) and `connectTimeout` (HTTP connect timeout in milliseconds, default 10000) SHALL be accepted in the URL or as connection properties.

#### Scenario: Product name
- **WHEN** BW opens `jdbc:mock:http://localhost:8181/jdbc;productName=Oracle`
- **THEN** it gets a connection whose metadata reports the product name `Oracle`

### Requirement: Statements sent to the mock server
For every execution of a `Statement`, `PreparedStatement` or `CallableStatement`, the driver SHALL POST `{"kind", "sql", "params"}` as JSON to the URL, with `kind` `query`, `update`, `execute` or `call`, and the parameters in index order (null for unset or OUT-only positions). Each entry of a batch SHALL be sent as a separate `update`. The statement's query timeout SHALL be the read timeout (60 seconds when not set). When no answer comes within the read timeout, the driver SHALL throw an `SQLTimeoutException` with SQLState `HYT00` that names the timeout and the URL.

#### Scenario: Prepared query
- **WHEN** BW runs `SELECT NAME FROM CUSTOMER WHERE ID = ?` with parameter 42
- **THEN** the server receives `{"kind":"query","sql":"SELECT NAME FROM CUSTOMER WHERE ID = ?","params":[42]}`

#### Scenario: Query timeout
- **WHEN** the statement's query timeout is 5 seconds and the server answers after 30 seconds
- **THEN** the statement fails after 5 seconds with an `SQLTimeoutException` with SQLState `HYT00`

### Requirement: Server failures
If the mock server cannot be reached, does not answer with HTTP 200, or answers with something other than a JSON object, the driver SHALL throw an `SQLException` with SQLState `08001`.

#### Scenario: Equinox not running
- **WHEN** the mock server cannot be reached
- **THEN** the statement fails with an `SQLException` with SQLState `08001` naming the URL

### Requirement: Result sets
The driver SHALL turn `columns` and `rows` in the answer into a forward-only, read-only `ResultSet` with metadata. Rows SHALL be accepted as arrays or as objects keyed by column name. Column types SHALL be declared as `{"name", "type"}` or else taken from the first non-null value. Getters SHALL convert values to the requested Java type.

#### Scenario: Typed result
- **WHEN** the answer declares column `BALANCE` as `DECIMAL` with value `1234.56`
- **THEN** `getBigDecimal("BALANCE")` returns 1234.56 and the metadata reports type `DECIMAL`

### Requirement: Updates, procedures and errors
The driver SHALL return `updateCount` as the update count, `outParams` as OUT parameter values by position, and `generatedKeys` as the result of `getGeneratedKeys()`. An `error` in the answer SHALL become an `SQLException` with its message, SQLState and error code. Transactions (`commit`, `rollback`, savepoints) SHALL be accepted and have no effect.

#### Scenario: Mocked database error
- **WHEN** the answer contains `"error": {"message": "ORA-00001", "sqlState": "23000", "errorCode": 1}`
- **THEN** the statement throws an `SQLException` with that message, SQLState `23000` and error code 1

#### Scenario: OUT parameter not mocked
- **WHEN** BW reads an OUT parameter that is not in `outParams`
- **THEN** it gets an `SQLException` with SQLState `07009` that names the parameter

### Requirement: Definitions selected per SQL
The `jdbcMock` bean's `respond` method SHALL read every `*.json` file in `MockDir` (relative to `mocks.dir`, default `jdbc`) on every request, each file holding one definition or an array of them, and skip invalid JSON files with a warning. A definition SHALL match by `sql`, equal to the statement when both are normalized, or by `sqlRegex`, matched case-insensitively against the normalized statement.

#### Scenario: Whitespace differences
- **WHEN** the definition has `SELECT ID, NAME FROM CUSTOMER WHERE ID = ?` and BW sends `select id,name from customer where id=?;`
- **THEN** the definition matches

### Requirement: SQL normalization
Normalizing a statement SHALL collapse whitespace, remove a trailing `;` and the spaces around `( ) , = < >`, and comparison with `sql` SHALL ignore case.

#### Scenario: Regex on normalized SQL
- **WHEN** a definition has `"sqlRegex": "SELECT \\* FROM CUSTOMER( ORDER BY .*)?"` and BW sends `SELECT * FROM CUSTOMER ORDER BY NAME`
- **THEN** the definition matches

### Requirement: Parameter matching and order
A definition with `params` SHALL match only when the request has the same number of parameters and each one equals the expected value; `"*"` SHALL match any value, and numbers SHALL be compared numerically. Definitions with `params` SHALL be tried before those without, and within each group files SHALL be tried in name order.

#### Scenario: Specific and fallback definitions
- **WHEN** one definition for `SELECT ... WHERE ID = ?` has `"params": [42]` and another for the same SQL has no `params`
- **THEN** parameter 42 gets the first answer and any other value gets the second

### Requirement: Answer built from a definition
The answer SHALL be the matching definition without `sql`, `sqlRegex`, `params`, `csv`, `description` and `delayMs`. A definition with `delayMs` SHALL be answered that many milliseconds late, and the delay SHALL be logged; a value that is not a number SHALL be ignored with a warning. When the definition has `csv`, the named file next to the JSON file SHALL be read as CSV (comma-separated, double-quoted fields with `""` escapes): its first line gives the columns, unless the definition has `columns`, and the other lines give the rows, with empty fields as null.

#### Scenario: Rows from CSV
- **WHEN** a definition has `"csv": "customers.csv"`
- **THEN** the answer's columns and rows come from that file

#### Scenario: Slow database
- **WHEN** the matching definition has `"delayMs": 30000` and the BW activity's timeout is 5 seconds
- **THEN** the activity fails with a query timeout

### Requirement: Unmatched statements fail clearly
When no definition matches, the answer SHALL be an error with SQLState `HY000` and the message "No JDBC mock for SQL [<normalized SQL>] with parameters <params> in <folder>", and a warning SHALL be logged.

#### Scenario: Missing definition
- **WHEN** BW runs a statement that no definition matches
- **THEN** the BW activity fails with that message, which can be copied into a new definition

### Requirement: Command-line client
`java -jar jdbc-mock-driver.jar <url> <sql> [params...]` SHALL run one statement through the driver and print its result, sending each parameter as text, `NULL` as null and `OUT` as a registered OUT parameter.

#### Scenario: Try a definition without BW
- **WHEN** the user runs the jar with the mock URL, a SELECT and its parameter
- **THEN** the rows of the matching definition are printed
