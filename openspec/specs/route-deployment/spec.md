# route-deployment Specification

## Purpose
Deploy Camel routes and libraries by dropping files into the `routes/` folder, like Karaf's deploy folder: route files and plain jars are wrapped into bundles and installed, updated and removed automatically.

## Requirements

### Requirement: Watched drop folder
The container SHALL watch the `routes/` folder (configured in `etc/org.apache.felix.fileinstall-routes.cfg`) every second and install every supported file found there as a bundle at start level 5. Files present when the container starts SHALL be deployed without delay.

#### Scenario: Drop a file
- **WHEN** a supported file is copied into `routes/` while the container runs
- **THEN** it is installed and started as a bundle within about one second

#### Scenario: Restart
- **WHEN** the container restarts with files in `routes/`
- **THEN** those files are deployed again

### Requirement: Route files become route bundles
A file ending in `.xml`, `.yaml` or `.yml` SHALL be wrapped into a bundle with symbolic name `camel.routes.<base>`, where `<base>` is the file name without its extension and without a trailing `.camel`, and characters other than letters, digits, `_`, `.` and `-` are replaced with `_`. The bundle SHALL carry the file and declare `DynamicImport-Package: *`, so routes can use classes exported by any bundle.

#### Scenario: YAML route file
- **WHEN** `rest-mock.camel.yaml` is dropped into `routes/`
- **THEN** a bundle `camel.routes.rest-mock` is installed and its CamelContext is named `rest-mock`

### Requirement: One CamelContext per route bundle
For every active bundle with a `Camel-Routes` header, the deployer SHALL start one CamelContext named after the bundle's `Camel-Context-Name`, load the listed files with the XML DSL loader for `.xml` and the YAML DSL loader for `.yaml`/`.yml`, and stop the context when the bundle stops, is updated or is uninstalled. Beans published as OSGi services SHALL be resolvable from the routes by the service properties `name` or `service.pid`. Routes created from route templates (`templatedRoute` entries) SHALL be added as well.

#### Scenario: Routes start
- **WHEN** a route bundle becomes active
- **THEN** its routes run and the log shows "Started Camel routes from <bundle> (<n> routes, ...)"

#### Scenario: Templated routes
- **WHEN** a route file has a `routeTemplate` and two `templatedRoute` entries referring to it
- **THEN** two routes are created from the template and started

#### Scenario: Invalid route file
- **WHEN** a route file cannot be parsed or a route cannot start
- **THEN** the error is logged with the bundle name and the bundle's CamelContext is not left running

### Requirement: Update and removal
Saving a changed file in `routes/` SHALL update its bundle and restart its routes with the new content. Deleting the file SHALL uninstall the bundle and stop its routes.

#### Scenario: Edit a route
- **WHEN** a deployed route file is changed and saved
- **THEN** its routes are restarted with the new definition

#### Scenario: Delete a route
- **WHEN** a deployed route file is deleted from `routes/`
- **THEN** its bundle is uninstalled and its routes stop

### Requirement: Bundle jars are installed as they are
A `.jar` with a `Bundle-SymbolicName` and no empty OSGi headers SHALL be installed unchanged.

#### Scenario: Drop a bundle
- **WHEN** an OSGi bundle jar is dropped into `routes/`
- **THEN** it is installed and started under its own symbolic name

### Requirement: Plain jars are wrapped
A `.jar` without a `Bundle-SymbolicName` SHALL be wrapped into a bundle named `wrap_<name>`, with the version taken from the file name (`name-1.2.3.jar` gives version `1.2.3`, default `0.0.0`). The wrapped bundle SHALL export every package it contains, with that version, and import every other package its classes reference, except `java.*`, with `resolution:=optional`. Signature files SHALL be removed.

#### Scenario: Drop a plain jar
- **WHEN** `h2-2.2.224.jar` without OSGi headers is dropped into `routes/`
- **THEN** a bundle `wrap_h2` version `2.2.224` is installed and its packages can be used by route bundles

### Requirement: Bundles with empty OSGi headers are repaired
A bundle jar with an empty OSGi header (such as `Require-Capability:`), which Equinox refuses, SHALL be installed with those empty headers removed and its other content unchanged.

#### Scenario: Empty Require-Capability header
- **WHEN** a bundle whose manifest contains an empty `Require-Capability` header is dropped into `routes/`
- **THEN** it is installed without that header
