#!/bin/sh
cd "$(dirname "$0")" || exit 1
PIDFILE=var/equinox.pid
if [ ! -f "$PIDFILE" ] || ! kill -0 "$(cat "$PIDFILE")" 2>/dev/null; then
  echo "Equinox is not running"; rm -f "$PIDFILE"; exit 1
fi
PID=$(cat "$PIDFILE")
kill "$PID"
for i in $(seq 1 30); do kill -0 "$PID" 2>/dev/null || { rm -f "$PIDFILE"; echo "Equinox stopped"; exit 0; }; sleep 1; done
echo "Still running after 30s, killing"; kill -9 "$PID"; rm -f "$PIDFILE"
