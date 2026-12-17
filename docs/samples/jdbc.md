# Mocking a database (JDBC)

BW uses the mock JDBC driver instead of the real one. The driver sends every statement with its
parameters over HTTP to Equinox; the `jdbcMock` bean answers from definitions in `mocks/jdbc/*.json`.

Samples per BW activity: [JDBC Query](jdbc-query.md), [JDBC Update](jdbc-update.md),
[SQL Direct](jdbc-sql-direct.md). This page covers the setup and the field reference.

## BW configuration

Add `jdbc-mock-driver/dist/jdbc-mock-driver.jar` to BW's JDBC drivers (Java 8+, no dependencies)
and set the JDBC Connection resource to:

| Setting | Value |
|---|---|
| Driver class | `local.jdbcmock.MockDriver` |
| URL | `jdbc:mock:http://<equinox host>:8181/jdbc` |
| User / password | anything (ignored) |

URL options, separated by `;`:
- `productName=Oracle`, `productVersion=19c`: what the driver reports as the database (default `MockDB`).
- `connectTimeout=10000`: HTTP connect timeout in ms.
- `checkOnConnect=false`: open connections without contacting the server. By default, opening a
  connection (including BW's **Test Connection**) checks that Equinox runs and the `jdbc-mock` route
  answers at the URL, and fails with an error saying which of the two is missing.

Example: `jdbc:mock:http://localhost:8181/jdbc;productName=Oracle`

Transactions (`commit`, `rollback`) are accepted and ignored. `isValid()` asks the server, like the
check when a connection is opened. These checks are not recorded in `recordings/`.
A pool's test query (e.g. `SELECT 1 FROM DUAL`) needs a mock like any other statement.

## Route: `routes/jdbc-mock.camel.yaml`

```yaml
- route:
    id: jdbc-mock
    from:
      uri: netty-http:http://0.0.0.0:8181/jdbc
      parameters:
        nettySharedHttpServer: "#mockHttpServer"
        httpMethodRestrict: POST
      steps:
        - to: bean:recorder?method=record
        - setHeader:
            name: MockDir
            constant: jdbc
        - to: bean:jdbcMock?method=respond
```

For several databases, use one route per database with its own path and `MockDir`
(e.g. `/jdbc/crm` with `jdbc/crm`) and point each BW JDBC resource at its path.

## Mock definitions: `mocks/jdbc/*.json`

Each file holds one definition or an array of them. Definitions are tried in this order: those with
`params` first, then those without; within each group, files in name order.

| Field | Meaning |
|---|---|
| `sql` | The statement, matched exactly but ignoring case, extra whitespace and a trailing `;` |
| `sqlRegex` | Instead of `sql`: a Java regex (case-insensitive) |
| `params` | Optional. Parameter values to match (`"*"` matches anything); numbers match numerically |
| `columns` | Column names, or `{"name": "ID", "type": "INTEGER"}`. Types: `INTEGER`, `BIGINT`, `DECIMAL`/`NUMERIC`/`NUMBER`, `DOUBLE`, `VARCHAR`, `CHAR`, `CLOB`, `DATE`, `TIME`, `TIMESTAMP`, `BOOLEAN`, `BLOB`. Without a type, it is taken from the values |
| `rows` | Rows as arrays (`[42, "John"]`) or objects (`{"ID": 42, "NAME": "John"}`) |
| `csv` | Instead of `rows`: a CSV file next to the JSON file; first line = column names |
| `updateCount` | Result of INSERT/UPDATE/DELETE |
| `outParams` | OUT parameters of a procedure call, by position: `{"2": "ACTIVE"}` |
| `generatedKeys` | `{"columns": [...], "rows": [...]}` returned by `getGeneratedKeys()` |
| `error` | `{"message": "...", "sqlState": "23000", "errorCode": 1}`: the driver throws this `SQLException` |
| `delayMs` | Wait this many milliseconds before answering: a slow database, see [Slow answers](#slow-answers-timeouts-in-bw) |
| `description` | Free text, ignored |

Values: dates as `yyyy-MM-dd`, timestamps as `yyyy-MM-dd HH:mm:ss[.fff]`, binary as `"base64:..."`.

`mocks/jdbc/customer.json`
```json
[
  {
    "description": "customer 42",
    "sql": "SELECT ID, NAME, BALANCE, CREATED FROM CUSTOMER WHERE ID = ?",
    "params": [42],
    "columns": [
      {"name": "ID", "type": "INTEGER"},
      {"name": "NAME", "type": "VARCHAR"},
      {"name": "BALANCE", "type": "DECIMAL"},
      {"name": "CREATED", "type": "TIMESTAMP"}
    ],
    "rows": [[42, "John Smith", 1234.56, "2024-05-01 10:15:00"]]
  },
  {
    "description": "any other customer: no rows",
    "sql": "SELECT ID, NAME, BALANCE, CREATED FROM CUSTOMER WHERE ID = ?",
    "columns": ["ID", "NAME", "BALANCE", "CREATED"],
    "rows": []
  },
  {
    "description": "all customers, from a CSV file",
    "sqlRegex": "SELECT \\* FROM CUSTOMER( ORDER BY .*)?",
    "csv": "customers.csv"
  },
  {
    "sql": "UPDATE CUSTOMER SET STATUS = ? WHERE ID = ?",
    "updateCount": 1
  },
  {
    "description": "duplicate key for ID 1",
    "sql": "INSERT INTO CUSTOMER (ID, NAME) VALUES (?, ?)",
    "params": [1, "*"],
    "error": {"message": "ORA-00001: unique constraint (CUSTOMER_PK) violated", "sqlState": "23000", "errorCode": 1}
  },
  {
    "sql": "INSERT INTO CUSTOMER (ID, NAME) VALUES (?, ?)",
    "updateCount": 1
  },
  {
    "sql": "{call GET_CUSTOMER_STATUS(?, ?)}",
    "outParams": {"2": "ACTIVE"}
  }
]
```

`mocks/jdbc/customers.csv`
```csv
ID,NAME,STATUS
1,"Smith, John",ACTIVE
2,Jane Doe,INACTIVE
```

The regex is matched against the normalized statement: single spaces, no spaces around
`( ) , = < >`. Write `WHERE ID=?` patterns accordingly, or use `\\s*`.

## Slow answers: timeouts in BW

`delayMs` in a definition makes Equinox wait that long before it answers the statement. The driver
waits for the answer at most the statement's query timeout, which is the **Timeout (sec)** of the
BW JDBC activity (60 seconds when it is 0). When the timeout is shorter than the delay, the activity fails with

```
SQLTimeoutException [HYT00]: Query timed out after 5 s: JDBC mock server http://localhost:8181/jdbc did not answer
```

as with a real database. With a longer timeout, the activity simply takes longer. The sample
`mocks/jdbc/customer.json` answers customer 99 after 30 seconds:

```json
  {
    "description": "customer 99: the database answers after 30 s, so a BW activity timeout below that fails",
    "sql": "SELECT ID, NAME, BALANCE, CREATED FROM CUSTOMER WHERE ID = ?",
    "params": [99],
    "delayMs": 30000,
    "columns": ["ID", "NAME", "BALANCE", "CREATED"],
    "rows": [[99, "Slow Customer", 0, "2024-05-01 10:15:00"]]
  }
```

`delayMs` works with any definition: with `updateCount` for a slow update, or with `error` for an
error that comes late. `equinox.out` logs each delay (`JDBC mock customer.json: answering [...] after 30000 ms`).

## Try it without BW

```sh
D="java -jar jdbc-mock-driver/dist/jdbc-mock-driver.jar jdbc:mock:http://localhost:8181/jdbc"
$D "SELECT ID, NAME, BALANCE, CREATED FROM CUSTOMER WHERE ID = ?" 42
$D "SELECT * FROM CUSTOMER ORDER BY NAME"
$D "UPDATE CUSTOMER SET STATUS = ? WHERE ID = ?" INACTIVE 42
$D "INSERT INTO CUSTOMER (ID, NAME) VALUES (?, ?)" 1 Bob      # SQLException 23000
$D "{call GET_CUSTOMER_STATUS(?, ?)}" 42 OUT                  # OUT 2: ACTIVE
```

Parameters are sent as text; `NULL` sends null, `OUT` registers an OUT parameter.
`-DqueryTimeout=<seconds>` sets the query timeout, as the BW activity's timeout does:

```sh
java -DqueryTimeout=5 -jar jdbc-mock-driver/dist/jdbc-mock-driver.jar jdbc:mock:http://localhost:8181/jdbc \
  "SELECT ID, NAME, BALANCE, CREATED FROM CUSTOMER WHERE ID = ?" 99      # SQLTimeoutException HYT00 after 5 s
```

A statement without a mock fails with `SQLException [HY000]: No JDBC mock for SQL [...] with
parameters [...]`. Copy the SQL from that message into a new definition. Every statement is also
recorded in `recordings/jdbc-mock/` as `{"kind", "sql", "params"}`.
