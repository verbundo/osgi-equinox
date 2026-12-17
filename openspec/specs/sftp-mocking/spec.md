# sftp-mocking Specification

## Purpose
Let BW SFTP activities run against an SFTP server inside Equinox. The server serves one folder to every user, and a route can record each operation and make it fail.

## Requirements

### Requirement: SFTP server
The bundle `local.mocks` SHALL run an SFTP server (Apache MINA SSHD) configured by `sftp.host` (default `0.0.0.0`), `sftp.port` (default `2022`; `0` turns it off), `sftp.root` (default `sftp`), `sftp.users` and `sftp.hostkey` (default `configuration/sftp/hostkey.pem`) in `etc/local.mocks.cfg`. Relative paths SHALL be relative to the Equinox folder. A change of host, port, root or host key SHALL restart the server; a change of `sftp.users` SHALL apply to the next login. Only the SFTP subsystem SHALL be offered (no shell, no exec).

#### Scenario: Server off
- **WHEN** `sftp.port` is `0`
- **THEN** no SFTP port is opened

### Requirement: One root folder
Every user SHALL see the folder `sftp.root` as `/` and SHALL NOT reach anything outside it. The folder SHALL be created when missing. Files in it SHALL be downloadable and uploaded files SHALL be written to it.

#### Scenario: Download a prepared file
- **WHEN** `sftp/in/orders.csv` exists and BW gets `/in/orders.csv`
- **THEN** BW receives that file's content

### Requirement: Logins
With `sftp.users` empty, any user name SHALL be accepted with any password. Otherwise only the listed users SHALL be accepted: an entry `user:password` with that password or a key, an entry `user` with a key only. With `sftp.authorized_keys` empty, any public key SHALL be accepted for an allowed user; otherwise only the keys in that OpenSSH authorized_keys file, re-read when it changes, and no key when the file is missing. The host key SHALL be an RSA key, generated at the first start. The server SHALL also offer the older algorithms MINA SSHD leaves out by default (ssh-rsa signatures, SHA-1 key exchanges and MACs, CBC ciphers).

#### Scenario: Key-only user
- **WHEN** `sftp.users = batch` and `batch` logs in with a password
- **THEN** the login is refused, and a login as `batch` with an accepted key succeeds

#### Scenario: Key not authorized
- **WHEN** `sftp.authorized_keys` names a file without the client's public key
- **THEN** the key login is refused

#### Scenario: Wrong password
- **WHEN** `sftp.users = bw:secret` and a client logs in as `bw` with password `wrong`
- **THEN** the login is refused

### Requirement: Operations sent to the route
Each download (before the file is opened), upload (after the client closed the file), remove, rmdir, mkdir and rename (before it happens) SHALL be sent to `direct-vm:sftp-mock` with the headers `SftpOperation`, `SftpPath` (the path as the client sees it), `SftpUser`, `SftpTarget` for a rename and `SftpSize` for an upload, and the file content as body for an upload. Listing and attribute requests SHALL NOT be sent. Without a route at that endpoint, operations SHALL proceed unrecorded.

#### Scenario: Upload recorded
- **WHEN** BW puts `/out/a.txt` and the sample route is deployed
- **THEN** `recordings/sftp-mock/` gets a file with `SftpOperation: upload`, `SftpPath: /out/a.txt` and the content

### Requirement: Failures chosen by the route
When the route sets the header `SftpError`, the operation SHALL fail with SFTP status no such file (`NO_SUCH_FILE`), permission denied (`PERMISSION_DENIED`), file already exists (`FILE_ALREADY_EXISTS`), or failure (any other value), with `SftpErrorMessage` as text. A failed upload SHALL be deleted. A failure of the route itself SHALL fail the operation.

#### Scenario: Upload refused
- **WHEN** the route sets `SftpError` to `PERMISSION_DENIED` for uploads into `/readonly/`
- **THEN** BW's put of `/readonly/x.txt` fails with permission denied and the file does not remain

### Requirement: Delays chosen by the route
When the route sets the header `SftpDelayMs` to a positive number, the server SHALL wait that many milliseconds before it answers the operation: for an upload, before it answers the client's close of the file; for the other operations, before they happen. Only the SFTP requests of that session SHALL wait. With `SftpError` also set, the operation SHALL fail after the wait. A value that is not a number SHALL be ignored with a warning. Each delay SHALL be logged with the operation and path.

#### Scenario: Upload times out in BW
- **WHEN** the route sets `SftpDelayMs` to `30000` for uploads into `/slow/` and BW's SFTP timeout is shorter
- **THEN** BW's put of `/slow/x.txt` times out, and the server logs that the upload was answered after 30000 ms
