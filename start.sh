#!/bin/sh
# Usage: ./start.sh        run in foreground with local console
#        ./start.sh -d     run detached; connect with: ssh -p 2222 localhost
cd "$(dirname "$0")" || exit 1
LAUNCHER=$(ls plugins/org.eclipse.equinox.launcher_*.jar 2>/dev/null | sort | tail -n 1)
[ -n "$LAUNCHER" ] || { echo "No Equinox launcher in plugins/: run 'java Bootstrap.java' first"; exit 1; }
PIDFILE=equinox.pid
# The SSH console keeps its host key and authorized_keys here (not in git)
mkdir -p configuration/ssh

if [ "$1" = "-d" ]; then
  shift
  if [ -f "$PIDFILE" ] && kill -0 "$(cat "$PIDFILE")" 2>/dev/null; then
    echo "Equinox already running (pid $(cat "$PIDFILE"))"; exit 1
  fi
  # --nointeractive: no shell on stdin (closed when detached), so Gogo does not stop the framework
  nohup java -Dgosh.args=--nointeractive -jar "$LAUNCHER" -configuration configuration "$@" < /dev/null > equinox.out 2>&1 &
  echo $! > "$PIDFILE"
  echo "Equinox started (pid $!), output in equinox.out"
  echo "Connect: ssh -p 2222 localhost"
else
  exec java -jar "$LAUNCHER" -configuration configuration -console "$@"
fi
