# Mocking a JDBC SQL Direct activity

A BW **SQL Direct** activity runs a statement built at runtime. The values are written into the SQL
text, and there are no `?` parameters. The statement can be anything: a `SELECT` returns rows, while other
statements return an update count.

With the mock driver, the statement is matched by its **text only**. A fixed statement matches with
`sql`. A statement whose values change between runs needs `sqlRegex`. Definitions go in
`mocks/jdbc/*.json`, like the others. Setup is described in [jdbc.md](jdbc.md).

## Matching is done on the normalized statement

Before matching, the statement is normalized in this way:
- runs of whitespace (newlines included) become one space;
- a trailing `;` is removed;
- spaces next to `( ) , = < >` are removed.

`sql` is normalized in the same way and compared ignoring case. `sqlRegex` is matched, ignoring case,
against the **whole** normalized statement, so write the regex for that form:

| BW sends | Normalized |
|---|---|
| `SELECT ORDER_ID, STATUS FROM ORDERS WHERE CUSTOMER_ID = 7 AND STATUS = 'OPEN'` | `SELECT ORDER_ID,STATUS FROM ORDERS WHERE CUSTOMER_ID=7 AND STATUS='OPEN'` |
| `select count(*) as cnt from orders_202405` | `select count(*)as cnt from orders_202405` |
| `UPDATE ORDERS SET STATUS = 'CLOSED' WHERE ORDER_ID IN (1001, 1002);` | `UPDATE ORDERS SET STATUS='CLOSED' WHERE ORDER_ID IN(1001,1002)` |

Text inside quotes is normalized too: `'John  Smith'` becomes `'John Smith'`.

The easiest way to get the normalized form is to run the test once. The "No JDBC mock for SQL [...]"
message shows it. Paste it into `sqlRegex`, escape the regex characters `( ) * . ? + [ ] { } | \ ^ $`,
and replace the changing values with patterns (`\d+`, `'[A-Z_]+'`, `'[^']*'`). Where you are unsure
about a space, use `\s*`. In JSON, every backslash is written twice.

## Sample: `mocks/jdbc/orders-sql-direct.json`

```json
[
  {
    "description": "exact statement, values written into the SQL",
    "sql": "SELECT ORDER_ID, STATUS FROM ORDERS WHERE CUSTOMER_ID = 42 AND STATUS = 'OPEN'",
    "columns": [{"name": "ORDER_ID", "type": "INTEGER"}, "STATUS"],
    "rows": [[1001, "OPEN"], [1002, "OPEN"]]
  },
  {
    "description": "customer 7 in any status",
    "sqlRegex": "SELECT ORDER_ID,STATUS FROM ORDERS WHERE CUSTOMER_ID=7 AND STATUS='[A-Z_]+'",
    "columns": [{"name": "ORDER_ID", "type": "INTEGER"}, "STATUS"],
    "rows": [[1003, "SHIPPED"]]
  },
  {
    "description": "any other customer and status: no rows",
    "sqlRegex": "SELECT ORDER_ID,STATUS FROM ORDERS WHERE CUSTOMER_ID=\\d+ AND STATUS='[A-Z_]+'",
    "columns": ["ORDER_ID", "STATUS"],
    "rows": []
  },
  {
    "description": "table name built at runtime: ORDERS_<yyyyMM>",
    "sqlRegex": "SELECT COUNT\\(\\*\\)\\s*AS CNT FROM ORDERS_\\d{6}",
    "columns": [{"name": "CNT", "type": "INTEGER"}],
    "rows": [[17]]
  },
  {
    "description": "update with values in the SQL",
    "sqlRegex": "UPDATE ORDERS SET STATUS='[A-Z_]+' WHERE ORDER_ID IN\\(\\d+(,\\d+)*\\)",
    "updateCount": 2
  },
  {
    "sql": "TRUNCATE TABLE ORDERS_STAGING",
    "updateCount": 0
  },
  {
    "description": "unknown table",
    "sqlRegex": "SELECT .* FROM ARCHIVE\\..*",
    "error": {"message": "ORA-00942: table or view does not exist", "sqlState": "42000", "errorCode": 942}
  }
]
```

What each definition shows:

| Definition | Technique |
|---|---|
| exact statement | A fixed statement: `sql` works as for prepared statements. Spacing and case do not matter. |
| customer 7 / any other customer | Different answers for different values in the SQL. Without `params`, definitions are tried **in file order, then array order**, so the specific regex must come before the general one. |
| table name built at runtime | Dynamic identifiers. `\\s*` covers the space that normalization removes after `)`. |
| update with values | A statement without a result set returns `updateCount`. |
| TRUNCATE | DDL and other statements: an `updateCount` of `0`. |
| unknown table | An error for a whole family of statements. |

Do not use `params` in SQL Direct definitions. The statement has no parameters, so `params` would
have to be `[]`.

## Order and catch-alls

All SQL Direct definitions are in the "no `params`" group. Within that group, `mocks/jdbc/*.json`
files are read in name order. A broad regex in an early file can therefore win over a precise one
in a later file. Keep specific definitions ahead of general ones in the same file.

A catch-all such as `"sqlRegex": "SELECT .*"` also answers the prepared queries of
[jdbc-query.md](jdbc-query.md) that would otherwise fail with "No JDBC mock". This hides missing
mocks. Keep catch-alls narrow, for example limited to one table.

## Try it without BW

```sh
D="java -jar ../../jdbc-mock-driver/dist/jdbc-mock-driver.jar jdbc:mock:http://localhost:8181/jdbc"
$D "SELECT ORDER_ID, STATUS FROM ORDERS WHERE CUSTOMER_ID = 42 AND STATUS = 'OPEN'"   # 2 rows
$D "SELECT ORDER_ID, STATUS FROM ORDERS WHERE CUSTOMER_ID = 7 AND STATUS = 'CLOSED'"  # 1003 SHIPPED
$D "SELECT ORDER_ID, STATUS FROM ORDERS WHERE CUSTOMER_ID = 8 AND STATUS = 'OPEN'"    # no rows
$D "select count(*) as cnt from orders_202405"                                        # 17
$D "UPDATE ORDERS SET STATUS = 'CLOSED' WHERE ORDER_ID IN (1001, 1002)"               # update count: 2
$D "SELECT * FROM ARCHIVE.ORDERS"                                                     # ORA-00942
```

The recordings in `recordings/jdbc-mock/` show each statement exactly as BW built it. Use them to
check the generated SQL, or to write a regex from it.
