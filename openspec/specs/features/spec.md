# features Specification

## Purpose
Let each machine choose which mocks it runs: samples are grouped into features, and `java Bootstrap.java` copies the files of the chosen features from `samples/` into `routes/`, `mocks/` and `etc/`, and removes those of features no longer chosen.

## Requirements

### Requirement: Feature catalogue
`samples/features.properties` SHALL define each feature with `<name>.samples` (folders in `samples/`, separated by commas), and optionally `<name>.description`, `<name>.requires` (a path relative to the Equinox folder, `*` allowed in the file name), `<name>.missing` and `<name>.note`. A feature's files SHALL be the files under `routes/`, `mocks/` and `etc/` of its sample folders, at the same relative path in the Equinox folder. A sample folder that does not exist SHALL be an error.

#### Scenario: List
- **WHEN** the user runs `java Bootstrap.java features`
- **THEN** every feature is listed in catalogue order with its description, the chosen ones marked with `*`

### Requirement: Chosen features
The chosen features SHALL be read from `features` in `bootstrap.properties` (names separated by commas). `--features <a,b>` SHALL replace the choice and save it there, keeping the rest of the file. When `bootstrap.properties` is missing, Bootstrap SHALL create it with an empty choice and the catalogue as comments. An unknown name SHALL stop Bootstrap with exit status 2 and the list of known names. `bootstrap.properties` SHALL not be in git.

#### Scenario: First run
- **WHEN** `java Bootstrap.java` runs and `bootstrap.properties` does not exist
- **THEN** the file is created with `features =` and no feature is installed

#### Scenario: Unknown feature
- **WHEN** the user runs `java Bootstrap.java features --features rest,nope`
- **THEN** Bootstrap prints "Unknown feature(s): nope" with the known names and exits with status 2, and `bootstrap.properties` is unchanged

### Requirement: Installing features
The `install`, `package` and `features` commands SHALL copy each file of a chosen feature to the Equinox folder when it is missing there. A copy that differs from the sample SHALL be kept and listed, except that with `--overwrite` copies in `routes/` and `mocks/` SHALL be replaced. Copies in `etc/` SHALL never be replaced and SHALL not be listed. When two chosen features have a file at the same path, the first in the choice SHALL win.

#### Scenario: Install
- **WHEN** `rest` is chosen and `routes/rest-mock.camel.yaml` does not exist
- **THEN** it is copied from `samples/rest/routes/`, and the container deploys it

#### Scenario: Local change
- **WHEN** the user changed `routes/rest-mock.camel.yaml` and runs `java Bootstrap.java features`
- **THEN** the file is kept and listed as a changed copy; with `--overwrite` it is replaced by the sample's version

### Requirement: Removing features
For each feature not chosen, a copy in the Equinox folder that is identical to the sample file SHALL be deleted, together with folders left empty below `routes/`, `mocks/` and `etc/`, unless a chosen feature has a file at the same path. Copies that differ SHALL be kept; those outside `etc/` SHALL be listed.

#### Scenario: Feature taken out
- **WHEN** `soap` is removed from `bootstrap.properties` and the user runs `java Bootstrap.java features`
- **THEN** the unchanged `soap` files are deleted from `routes/` and `mocks/`, and the container undeploys its routes

### Requirement: Prerequisites and notes
After installing, Bootstrap SHALL print, for each chosen feature whose `requires` path does not exist, a warning with that path and its `missing` text, and SHALL print each chosen feature's `note`. A missing prerequisite SHALL not stop Bootstrap.

#### Scenario: MQ client missing
- **WHEN** `mq` is chosen and no `routes/com.ibm.mq.jakarta.client-*.jar` exists
- **THEN** Bootstrap prints a warning saying where to get the IBM MQ client jar, and installs the `mq` files anyway
