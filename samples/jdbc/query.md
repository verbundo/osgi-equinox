# Mocking a JDBC Query (SELECT)

A BW **JDBC Query** activity runs a prepared `SELECT` with `?` parameters. With the mock driver,
each execution is answered by the first definition in `mocks/jdbc/*.json` that matches its SQL text
and parameter values.

Setup (driver, URL, the `jdbc-mock` route) is described in [jdbc/](README.md); the route is already
deployed, so a new query only needs a definition file.

## Workflow

1. Run the BW test once without a definition. The activity fails with
   `No JDBC mock for SQL [SELECT ORDER_ID,CUSTOMER_ID,...WHERE ORDER_ID=?] with parameters [1001] in mocks/jdbc`.
2. Copy that SQL (the shown normalized form matches too) into a definition in `mocks/jdbc/`.
3. Add the columns and rows BW should receive. The file is read on every request: no redeploy.

## Sample: `mocks/jdbc/orders-query.json`

```json
[
  {
    "description": "order 1001",
    "sql": "SELECT ORDER_ID, CUSTOMER_ID, STATUS, AMOUNT, CREATED FROM ORDERS WHERE ORDER_ID = ?",
    "params": [1001],
    "columns": [
      {"name": "ORDER_ID", "type": "INTEGER"},
      {"name": "CUSTOMER_ID", "type": "INTEGER"},
      {"name": "STATUS", "type": "VARCHAR"},
      {"name": "AMOUNT", "type": "DECIMAL"},
      {"name": "CREATED", "type": "TIMESTAMP"}
    ],
    "rows": [[1001, 42, "OPEN", 99.90, "2024-05-01 10:15:00"]]
  },
  {
    "description": "any other order: no rows",
    "sql": "SELECT ORDER_ID, CUSTOMER_ID, STATUS, AMOUNT, CREATED FROM ORDERS WHERE ORDER_ID = ?",
    "columns": ["ORDER_ID", "CUSTOMER_ID", "STATUS", "AMOUNT", "CREATED"],
    "rows": []
  },
  {
    "description": "orders of customer 42 in any status, rows as objects",
    "sql": "SELECT ORDER_ID, STATUS, AMOUNT FROM ORDERS WHERE CUSTOMER_ID = ? AND STATUS = ?",
    "params": [42, "*"],
    "columns": [
      {"name": "ORDER_ID", "type": "INTEGER"},
      {"name": "STATUS", "type": "VARCHAR"},
      {"name": "AMOUNT", "type": "DECIMAL"}
    ],
    "rows": [
      {"ORDER_ID": 1001, "STATUS": "OPEN", "AMOUNT": 99.90},
      {"ORDER_ID": 1002, "STATUS": "OPEN", "AMOUNT": null}
    ]
  },
  {
    "description": "orders created since a date: many rows from a CSV file",
    "sql": "SELECT ORDER_ID, CUSTOMER_ID, STATUS, AMOUNT FROM ORDERS WHERE CREATED >= ?",
    "params": ["*"],
    "columns": [
      {"name": "ORDER_ID", "type": "INTEGER"},
      {"name": "CUSTOMER_ID", "type": "INTEGER"},
      {"name": "STATUS", "type": "VARCHAR"},
      {"name": "AMOUNT", "type": "DECIMAL"}
    ],
    "csv": "orders.csv"
  },
  {
    "description": "customer 13: the query times out",
    "sql": "SELECT ORDER_ID, STATUS, AMOUNT FROM ORDERS WHERE CUSTOMER_ID = ? AND STATUS = ?",
    "params": [13, "*"],
    "error": {"message": "ORA-01013: user requested cancel of current operation", "sqlState": "72000", "errorCode": 1013}
  },
  {
    "description": "connection pool test query",
    "sql": "SELECT 1 FROM DUAL",
    "columns": ["1"],
    "rows": [[1]]
  }
]
```

`mocks/jdbc/orders.csv`
```csv
ORDER_ID,CUSTOMER_ID,STATUS,AMOUNT
1001,42,OPEN,99.90
1002,42,OPEN,
1003,7,"SHIPPED, PARTIAL",15.00
```

What each definition shows:

| Definition | Technique |
|---|---|
| order 1001 / any other order | A specific answer by parameter value, and a fallback for every other value. Definitions with `params` are always tried first, so their order in the file does not matter. |
| customer 42 in any status | Several parameters; `"*"` matches any value. Rows written as objects, so the order of the fields does not matter. `null` gives an SQL NULL. |
| orders since a date | Many rows from a CSV file next to the JSON file. With `columns` declared, the CSV's first line is skipped and the types come from `columns`. An empty field is NULL. |
| customer 13 | A database error: the activity throws an `SQLException` with this message, SQLState and error code. |
| pool test query | Needed if the BW JDBC connection pool runs a test query. |

## Columns and types

- Name the columns as the activity's output schema expects them; BW reads them by name.
- Declare types (`INTEGER`, `DECIMAL`, `VARCHAR`, `DATE`, `TIMESTAMP`, ...; full list in
  [jdbc/](README.md)). Without a type, it is taken from the first non-null value
  (`1` becomes `NUMERIC`, `"x"` becomes `VARCHAR`).
- Dates as `yyyy-MM-dd`, timestamps as `yyyy-MM-dd HH:mm:ss[.fff]`, binary as `"base64:..."`.
- For a result with no rows, plain column names are enough.

## Parameter values

How BW's parameter values arrive, and how to write them in `params`:

| Bound as | Arrives as | Write in `params` |
|---|---|---|
| number | number | `42` (also matches `42.0` and `"42"`: numbers compare numerically) |
| string | string | `"OPEN"` (exact, case-sensitive) |
| NULL | `null` | `null` (matches only NULL) |
| date | `"2024-01-01"` | `"2024-01-01"` |
| timestamp | `"2024-01-01 00:00:00.0"` | `"2024-01-01 00:00:00.0"`, note the `.0`; or `"*"` |
| anything | | `"*"` |

When unsure, take the value from the recording (`var/recordings/jdbc-mock/`) or from the
"No JDBC mock" message.

## Try it without BW

```sh
D="java -jar ../../jdbc-mock-driver/dist/jdbc-mock-driver.jar jdbc:mock:http://localhost:8181/jdbc"
$D "SELECT ORDER_ID, CUSTOMER_ID, STATUS, AMOUNT, CREATED FROM ORDERS WHERE ORDER_ID = ?" 1001
$D "SELECT ORDER_ID, CUSTOMER_ID, STATUS, AMOUNT, CREATED FROM ORDERS WHERE ORDER_ID = ?" 5    # no rows
$D "SELECT ORDER_ID, STATUS, AMOUNT FROM ORDERS WHERE CUSTOMER_ID = ? AND STATUS = ?" 42 OPEN
$D "SELECT ORDER_ID, STATUS, AMOUNT FROM ORDERS WHERE CUSTOMER_ID = ? AND STATUS = ?" 13 OPEN # ORA-01013
$D "SELECT ORDER_ID, CUSTOMER_ID, STATUS, AMOUNT FROM ORDERS WHERE CREATED >= ?" 2024-01-01
```

Output of the first one:
```
ORDER_ID (INTEGER) | CUSTOMER_ID (INTEGER) | STATUS (VARCHAR) | AMOUNT (DECIMAL) | CREATED (TIMESTAMP)
1001 | 42 | OPEN | 99.90 | 2024-05-01 10:15:00.0
(1 rows)
```

## When it does not match

- **"No JDBC mock for SQL"**: the SQL or a parameter differs. Compare the message with the definition;
  check the parameter types (a timestamp's `.0`, a number sent as text with spaces).
- **Wrong answer**: another definition matched first. Those with `params` win over those without;
  within each group, files are tried in name order and definitions in array order.
- **BW maps nothing**: the column names differ from the activity's output schema.
