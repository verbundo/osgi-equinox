# Mocking an SFTP server

BW SFTP activities (connect, list, get, put, rename, delete, mkdir) can work against an SFTP server
that runs inside Equinox. Every user sees one folder as `/`: put the files BW should download there,
and the files BW uploads appear there. Each operation also goes through the route
[`routes/sftp-mock.camel.yaml`](../../routes/sftp-mock.camel.yaml), which records it and can make
it fail.

## Setup

The server starts with Equinox. Its settings are in `etc/local.mocks.cfg` and apply as soon as the
file is saved. A changed port, root folder or host key restarts the server.

```properties
sftp.host = 0.0.0.0
# 0 turns the SFTP server off
sftp.port = 2022
# the folder BW sees as "/"; relative to the Equinox folder, or absolute
sftp.root = sftp
# allowed users: user:password (password or key) or user (key only); empty = any user, any password
sftp.users =
# OpenSSH authorized_keys file with the public keys accepted; empty = any key
sftp.authorized_keys =
# host key, created at the first start
sftp.hostkey = configuration/sftp/hostkey.pem
```

In the BW SFTP connection resource:

| Field | Value |
|---|---|
| Host | `localhost` (or the Equinox machine) |
| Port | `2022` |
| User, password | anything while `sftp.users` is empty, otherwise one of the listed pairs |
| Private key | instead of a password, see [Key logins](#key-logins): any **RSA** key, or one listed in `sftp.authorized_keys` |
| Known hosts / host key check | the server's key is RSA, created at the first start in `configuration/sftp/hostkey.pem`. Turn strict host key checking off, or accept the key once. |

The server also offers the older algorithms (`ssh-rsa`, `diffie-hellman-group14-sha1`, CBC ciphers,
`hmac-sha1`) that the SSH libraries of older BW versions need.

### Key logins

BW can log in with a private key instead of a password. Which keys and users are accepted:

| `sftp.users` | `sftp.authorized_keys` | Key login |
|---|---|---|
| empty | empty | any user name, any RSA key |
| `bw:secret, batch` | empty | `bw` and `batch`, any RSA key; `bw` can also use its password |
| `bw:secret, batch` | `configuration/sftp/authorized_keys` | `bw` and `batch`, only with a key in that file |
| empty | `configuration/sftp/authorized_keys` | any user name, only with a key in that file |

A user listed without a password (`batch` above) is **key only**: password logins for it are refused.
With `sftp.authorized_keys` set, a key not in the file is refused, which tests BW with a wrong key.

1. Create an RSA key in PEM format. The SSH libraries of older BW versions cannot read the newer
   OpenSSH format, and ed25519 keys are not supported (the login fails):
   ```sh
   ssh-keygen -t rsa -b 4096 -m PEM -f bw_sftp_key
   ```
   `bw_sftp_key` starts with `-----BEGIN RSA PRIVATE KEY-----`. It is the private key for BW;
   `bw_sftp_key.pub` is the public key.
2. To accept only that key, add the public key to the file named in `sftp.authorized_keys`, one key
   per line, as in OpenSSH's `~/.ssh/authorized_keys`:
   ```sh
   mkdir -p configuration/sftp && cat bw_sftp_key.pub >> configuration/sftp/authorized_keys
   ```
   ```properties
   sftp.users = batch
   sftp.authorized_keys = configuration/sftp/authorized_keys
   ```
   The file is read again when it changes, without a restart. The keys are not tied to users: every
   key in the file works for every user allowed by `sftp.users`. A missing file refuses all key logins.
3. In the BW SFTP connection resource, choose public key authentication with the private key file
   `bw_sftp_key` (and its passphrase, if it has one), the user `batch` and no password.

Try it: `sftp -P 2022 -i bw_sftp_key -o IdentitiesOnly=yes -o PasswordAuthentication=no batch@localhost`.
A refused key gives `Permission denied (publickey)`; `equinox.out` says why ("not in sftp.users", or
"the key is not in ...").

### Using your own folder

To have BW read and write a folder of your test project, point `sftp.root` at it:

```properties
sftp.root = C:/projects/orders-bw/test/sftp
```

BW cannot reach anything outside that folder: `/..` is still the root.

The default `sftp/` folder is in git with one sample file, `sftp/in/orders.csv`, and an empty
`sftp/readonly/`. Anything BW uploads into `sftp/` is not kept in git.

## The route: recording and failures

Before an operation is answered, the server sends it to `direct-vm:sftp-mock` with these headers:

| Header | Value |
|---|---|
| `SftpOperation` | `download`, `upload`, `remove`, `rmdir`, `mkdir` or `rename` |
| `SftpPath` | the path as BW sees it, e.g. `/in/orders.csv` |
| `SftpTarget` | the new path of a `rename` |
| `SftpUser` | the login name |
| `SftpSize` | bytes of an `upload` |

For an upload, the body is the file's content, read once BW has closed the file. Listing folders and
reading file attributes are not sent to the route, so a BW poller does not fill the recordings.
Without a deployed `sftp-mock` route, the server works the same, with nothing recorded.

The sample route records every operation in `recordings/sftp-mock/`:

```
# route: sftp-mock
# endpoint: direct-vm://sftp-mock
# time: 2026-12-16T10:05:46.085
SftpOperation: upload
SftpPath: /out/up.txt
SftpSize: 13
SftpUser: bw

hello upload
```

List what BW uploaded during a test run:

```sh
grep -l '^SftpOperation: upload' recordings/sftp-mock/*.txt | xargs grep -h '^SftpPath'
```

### Making an operation fail

The route makes an operation fail in BW by setting `SftpError`, with an optional `SftpErrorMessage`.
These codes are the SFTP status that BW receives:

| `SftpError` | SFTP status |
|---|---|
| `NO_SUCH_FILE` | no such file |
| `PERMISSION_DENIED` | permission denied |
| `FILE_ALREADY_EXISTS` | file already exists |
| anything else, e.g. `FAILURE` | failure, with the text of `SftpErrorMessage` |

Downloads, deletes, renames and mkdir fail before anything is changed. An upload fails when BW closes
the file, which is the end of the put. The uploaded file is then deleted.

The sample route refuses every upload into `/readonly/`:

```yaml
        - choice:
            when:
              - simple: "${header.SftpOperation} == 'upload' && ${header.SftpPath} startsWith '/readonly/'"
                steps:
                  - setHeader:
                      name: SftpError
                      constant: PERMISSION_DENIED
                  - setHeader:
                      name: SftpErrorMessage
                      constant: "Permission denied"
```

More conditions follow the same pattern. Here, a download of one file fails as if the file were
missing, although it exists:

```yaml
              - simple: "${header.SftpOperation} == 'download' && ${header.SftpPath} == '/in/missing.csv'"
                steps:
                  - setHeader:
                      name: SftpError
                      constant: NO_SUCH_FILE
```

A file that really does not exist fails with `NO_SUCH_FILE` without any route.

### Slow answers: timeouts in BW

The route makes the server answer late by setting `SftpDelayMs` to a number of milliseconds. The
server waits that long before it answers the operation. For an upload, that is BW's close of the
file, which is the end of the put. Set it above the timeout of BW's SFTP connection and the put
times out in BW. The uploaded file stays, as it would on a real overloaded server. Set `SftpError`
as well and the operation fails after the wait.

The sample route answers every upload into `/slow/` after 30 seconds (the folder `sftp/slow/` is in git):

```yaml
              - simple: "${header.SftpOperation} == 'upload' && ${header.SftpPath} startsWith '/slow/'"
                steps:
                  - setHeader:
                      name: SftpDelayMs
                      constant: 30000
```

The same header delays downloads, removals, renames and mkdir, before they happen. Only that BW
session waits: other sessions are answered normally, and the SSH connection keeps answering BW's
keep-alives, as a server that is slow but alive does. `equinox.out` logs each delay
(`SFTP mock: upload /slow/a.txt answered after 30000 ms`).

## Try it without BW

With OpenSSH's `sftp` (any user; type any password):

```sh
sftp -P 2022 -o StrictHostKeyChecking=no tester@localhost
sftp> ls /in
sftp> get /in/orders.csv
sftp> put orders.csv /out.csv
sftp> put orders.csv /readonly/x.csv      # close remote: Permission denied
sftp> put orders.csv /slow/x.csv          # finishes after 30 s
```
