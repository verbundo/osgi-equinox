# bundle-configuration Specification

## Purpose
Configure bundles and route files with property files in the `etc/` folder, like Karaf, through OSGi Configuration Admin, with changes applied while the container runs.

## Requirements

### Requirement: Configuration files in etc
The container SHALL watch `etc/` every second and load every `*.cfg` and `*.config` file into Configuration Admin. A file `<pid>.cfg` SHALL configure PID `<pid>`; a file `<factoryPid>-<name>.cfg` SHALL create a factory configuration. Changing or deleting a file SHALL update or remove the configuration.

#### Scenario: Add a configuration
- **WHEN** `etc/local.mocks.cfg` is created or changed
- **THEN** the service registered for PID `local.mocks` receives the new values

### Requirement: Route configuration and placeholders
Each route bundle SHALL be configured by PID `camel.routes.<name>`, where `<name>` is its CamelContext name with every character other than letters, digits, `_` and `.` replaced with `_`. The values SHALL be available in its routes as `{{key}}` property placeholders. When the configuration changes, is created or is deleted, the route bundle's CamelContext SHALL restart with the new values.

#### Scenario: Placeholder from etc
- **WHEN** `etc/camel.routes.greeting.cfg` contains `greeting.text = Hello` and `routes/greeting.xml` uses `{{greeting.text}}`
- **THEN** the route uses "Hello"

#### Scenario: Name with dashes
- **WHEN** the route file is `customer-jms-mock.camel.yaml`
- **THEN** its configuration file is `etc/camel.routes.customer_jms_mock.cfg`

#### Scenario: Live change
- **WHEN** a value in a route's `.cfg` file is changed while the route runs
- **THEN** the route's CamelContext restarts and uses the new value

### Requirement: Drop folder configured from etc
The `routes/` drop folder SHALL be defined by `etc/org.apache.felix.fileinstall-routes.cfg`, so its location, poll interval and start level can be changed there.

#### Scenario: Drop folder settings
- **WHEN** the container starts
- **THEN** FileInstall watches the folder named by `felix.fileinstall.dir` in that file
