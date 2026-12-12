# Camel basics

Plain Camel routes, not mocks: a starting point for routes that do something else.

| File | What it shows |
|---|---|
| `routes/hello-yaml.camel.yaml` | a timer route in the YAML DSL |
| `routes/hello-xml.xml` | the same in the XML DSL |
| `routes/greeting.xml` | `{{key}}` placeholders, filled from `etc/camel.routes.greeting.cfg` |

Copy the files into the Equinox folder to run them; their output goes to `var/equinox.out` (or the console):

```sh
cp samples/camel-basics/routes/* routes/
cp samples/camel-basics/etc/* etc/
```

Changes to `etc/camel.routes.greeting.cfg` apply at once.
