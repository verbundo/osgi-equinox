# Kafka with SSL (JKS)

How to create a JKS keystore and truststore with `keytool`, and how to set up a default Apache Kafka
installation (single KRaft node, as in [kafka.md](kafka.md#local-broker)) so that it also accepts
SSL connections. The broker then listens on two ports:

| Port | Protocol | For |
|---|---|---|
| `localhost:9092` | PLAINTEXT | local tools, Equinox topic creation (unchanged) |
| `localhost:9094` | SSL | clients that must use TLS, e.g. BW Kafka connections |
| `localhost:9093` | PLAINTEXT | KRaft controller (internal, unchanged) |

Clients only check the broker's certificate. They don't need a certificate of their own unless you
turn on [mutual TLS](#optional-mutual-tls).

Everything below uses the Kafka folder `C:\tools\kafka_2.13-4.4.0`, the password `changeit` and the
host name `localhost`. Change them to suit your setup. `keytool` comes with every JDK; Kafka 4.x
needs Java 17 or newer.

## 1. Create the JKS files

Run these commands in the Kafka `config` folder (Git Bash shown; the same commands work in `cmd` or
PowerShell if you put each one on a single line).

**Broker keystore**: a private key and a self-signed certificate for `localhost`:

```sh
cd /c/tools/kafka_2.13-4.4.0/config

keytool -genkeypair -alias localhost -keyalg RSA -keysize 2048 -validity 3650 \
  -dname "CN=localhost, OU=Test, O=Local, L=Frankfurt, ST=HE, C=DE" \
  -ext "SAN=dns:localhost,ip:127.0.0.1" \
  -keystore kafka.server.keystore.jks -storetype JKS \
  -storepass changeit -keypass changeit
```

- **`-ext SAN=...`** is required. Clients compare the host name they connect to with the
  certificate's Subject Alternative Names (`ssl.endpoint.identification.algorithm=https`, the
  default). Add every name clients use, e.g. `SAN=dns:localhost,dns:myhost.example.com,ip:127.0.0.1`.
- **`-storetype JKS`** is needed because keytool creates PKCS12 by default, even if the file name
  ends in `.jks`.
- keytool warns that "JKS uses a proprietary format" and suggests migrating to PKCS12. You can
  ignore this warning.

**Client truststore**: the broker's certificate, which clients trust:

```sh
keytool -exportcert -alias localhost -keystore kafka.server.keystore.jks \
  -storepass changeit -rfc -file kafka.server.crt

keytool -importcert -noprompt -alias localhost -file kafka.server.crt \
  -keystore kafka.client.truststore.jks -storetype JKS -storepass changeit
```

`kafka.server.crt` is the same certificate in PEM form, for clients that want PEM instead of JKS
(e.g. `openssl`, Python, `kcat`).

### Check a keystore

```sh
keytool -list -v -keystore kafka.server.keystore.jks -storepass changeit
```

Look at `Keystore type: JKS`, the `PrivateKeyEntry` and the `DNSName` / `IPAddress` lines. A JKS
file starts with the bytes `FE ED FE ED`; a PKCS12 file starts with `30 82`:

```sh
head -c4 kafka.server.keystore.jks | od -An -tx1
```

### Convert an existing PKCS12 keystore to JKS

If you already have a key in PKCS12 format (`.p12`, `.pfx`, or a `.jks` that keytool made as
PKCS12):

```sh
mv kafka.server.keystore.jks kafka.server.keystore.p12
keytool -importkeystore -noprompt \
  -srckeystore kafka.server.keystore.p12 -srcstoretype PKCS12 -srcstorepass changeit \
  -destkeystore kafka.server.keystore.jks -deststoretype JKS \
  -deststorepass changeit -destkeypass changeit
```

## 2. Configure the broker

Back up `config/server.properties` first, then make these changes.

**Add an SSL listener**: change these two existing lines:

```properties
listeners=PLAINTEXT://:9092,SSL://:9094,CONTROLLER://:9093
advertised.listeners=PLAINTEXT://localhost:9092,SSL://localhost:9094,CONTROLLER://localhost:9093
```

The default `listener.security.protocol.map` already maps `SSL:SSL`, so it can stay as it is.
Keep `inter.broker.listener.name=PLAINTEXT`; a single node doesn't need TLS to itself.

**Add the keystore**: append at the end of the file:

```properties
############################# SSL #############################
ssl.keystore.type=JKS
ssl.keystore.location=C:/tools/kafka_2.13-4.4.0/config/kafka.server.keystore.jks
ssl.keystore.password=changeit
ssl.key.password=changeit
ssl.client.auth=none
ssl.endpoint.identification.algorithm=https
```

Use **forward slashes** in Windows paths. In `.properties` files a backslash is an escape
character, so `C:\tools\...` would not be read correctly.

**Restart the broker** (the storage doesn't need to be formatted again):

```bat
cd C:\tools\kafka_2.13-4.4.0
bin\windows\kafka-server-start.bat config\server.properties
```

The log should show `Awaiting socket connections on 0.0.0.0:9094` and `Kafka Server started`. A
wrong path or password stops the broker at start with an `SSL` / `KeyStore` error.

## 3. Configure clients

**Kafka command-line tools**: create `config/client-ssl.properties`:

```properties
security.protocol=SSL
ssl.truststore.type=JKS
ssl.truststore.location=C:/tools/kafka_2.13-4.4.0/config/kafka.client.truststore.jks
ssl.truststore.password=changeit
```

**Any Java client** (BW, Camel, your own code) needs the same four settings with bootstrap server
`localhost:9094`.

**Equinox topic creation**: to make Equinox create topics over SSL instead of PLAINTEXT, change
`etc/local.kafka.cfg` (other keys are passed to the Kafka AdminClient as they are):

```properties
bootstrap.servers = localhost:9094
topics = etc/kafka-topics.conf
security.protocol = SSL
ssl.truststore.type = JKS
ssl.truststore.location = C:/tools/kafka_2.13-4.4.0/config/kafka.client.truststore.jks
ssl.truststore.password = changeit
```

## 4. Test

```bat
cd C:\tools\kafka_2.13-4.4.0
rem works: lists the topics over TLS
bin\windows\kafka-topics.bat --bootstrap-server localhost:9094 --command-config config\client-ssl.properties --list
```

- **Without the truststore**, e.g. a properties file with only `security.protocol=SSL`, the client
  fails with `failed authentication due to: SSL handshake failed`. This shows the broker really
  uses TLS on 9094.
- **To see the certificate and TLS version:**
  `echo | openssl s_client -connect localhost:9094 -servername localhost`. This should show
  `subject=... CN=localhost` and `TLSv1.3`.
- On Windows, the Kafka tools print `main ERROR Reconfiguration failed: No configuration found ...`.
  This comes from log4j and you can ignore it.

## Optional: mutual TLS

To make clients show a certificate too:

1. Create a client keystore with `keytool -genkeypair ... -keystore kafka.client.keystore.jks -storetype JKS`
   (any CN, e.g. `CN=bw-client`). Export its certificate.
2. Import that certificate into a broker truststore `kafka.server.truststore.jks`.
3. In `server.properties`, set `ssl.client.auth=required` and add `ssl.truststore.type=JKS`,
   `ssl.truststore.location=...kafka.server.truststore.jks` and `ssl.truststore.password=changeit`.
4. Add `ssl.keystore.type=JKS`, `ssl.keystore.location=...kafka.client.keystore.jks`,
   `ssl.keystore.password` and `ssl.key.password` to the client settings.

## Windows notes

- **`bin\windows\kafka-server-stop.bat` doesn't work on current Windows 11**, because it uses
  `wmic`, which is no longer installed. To stop the broker, press Ctrl+C in its window, or end the
  `java.exe` process that listens on port 9092:
  `Stop-Process -Id (Get-NetTCPConnection -State Listen -LocalPort 9092).OwningProcess`.
- **`kafka-server-start.bat` has no `-daemon` option.** Run it in its own window instead.
- **Don't commit keystores.** They contain the private key. Keep them in the Kafka `config` folder,
  not in this repository.

Tested against Kafka 4.4.0 (single KRaft node, Windows 11, JDK 25): JKS keystore and truststore
made with the commands above; listing topics over SSL with the truststore; refused without it;
`openssl s_client` showed TLSv1.3 and the `localhost` certificate. Mutual TLS has not been tested.
