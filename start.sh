#!/bin/sh
# Usage: ./start.sh        run in foreground with local console
#        ./start.sh -d     run detached; connect with: ssh -p 2222 localhost
# Java: the java in PATH, or set EQUINOX_JAVA_HOME to a JDK 25 folder (for example an unzipped Temurin JDK).
cd "$(dirname "$0")" || exit 1
if [ -n "$EQUINOX_JAVA_HOME" ]; then
  [ -x "$EQUINOX_JAVA_HOME/bin/java" ] || { echo "EQUINOX_JAVA_HOME=$EQUINOX_JAVA_HOME has no bin/java"; exit 1; }
  PATH="$EQUINOX_JAVA_HOME/bin:$PATH"; export PATH
fi
LAUNCHER=$(ls plugins/org.eclipse.equinox.launcher_*.jar 2>/dev/null | sort | tail -n 1)
[ -n "$LAUNCHER" ] || { echo "No Equinox launcher in plugins/: run 'java Bootstrap.java' first"; exit 1; }
PIDFILE=var/equinox.pid
# The SSH console keeps its host key and authorized_keys here (not in git)
mkdir -p configuration/ssh
# Runtime output (not in git): equinox.out, equinox.pid, recordings/, logs/
mkdir -p var/logs
# The IBM MQ client writes its log to the current folder unless told otherwise
SYSPROPS="-Dcom.ibm.msg.client.commonservices.log.outputName=var/logs/mqjms.log"

# Java 25 or newer: "java -fullversion" prints: openjdk full version "25.0.1+8-LTS"
JV=$(java -fullversion 2>&1 | sed -n 's/.*"\(.*\)".*/\1/p')
[ -n "$JV" ] || { echo "Java not found: put a JDK 25 bin folder in PATH, or set EQUINOX_JAVA_HOME"; exit 1; }
JMAJOR=${JV%%[.+-]*}
case "$JMAJOR" in ''|*[!0-9]*) JMAJOR=0 ;; esac
if [ "$JMAJOR" -lt 25 ]; then
  echo "Java 25 or newer is needed, found $JV: put a JDK 25 bin folder first in PATH, or set EQUINOX_JAVA_HOME"; exit 1
fi

if [ "$1" = "-d" ]; then
  shift
  if [ -f "$PIDFILE" ] && kill -0 "$(cat "$PIDFILE")" 2>/dev/null; then
    echo "Equinox already running (pid $(cat "$PIDFILE"))"; exit 1
  fi
  # --nointeractive: no shell on stdin (closed when detached), so Gogo does not stop the framework
  nohup java $SYSPROPS -Dgosh.args=--nointeractive -jar "$LAUNCHER" -configuration configuration "$@" < /dev/null > var/equinox.out 2>&1 &
  echo $! > "$PIDFILE"
  echo "Equinox started (pid $!), output in var/equinox.out"
  echo "Connect: ssh -p 2222 localhost"
else
  exec java $SYSPROPS -jar "$LAUNCHER" -configuration configuration -console "$@"
fi
