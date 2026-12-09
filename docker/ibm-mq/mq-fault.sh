#!/bin/sh
# Simulate IBM MQ errors for BW tests against the local queue manager (docker compose in this folder).
#
#   ./mq-fault.sh put-inhibited   <queue>         MQPUT fails with 2051 MQRC_PUT_INHIBITED
#   ./mq-fault.sh queue-full      <queue>         MQPUT fails with 2053 MQRC_Q_FULL
#   ./mq-fault.sh msg-too-big     <queue> [bytes] MQPUT of a message over [bytes] (default 10) fails with 2030
#   ./mq-fault.sh not-authorized  <queue>         MQOPEN fails with 2035 MQRC_NOT_AUTHORIZED (user app)
#   ./mq-fault.sh drop-connections                active clients get 2009 MQRC_CONNECTION_BROKEN on their next call
#   ./mq-fault.sh channel-stopped                 new connections fail with 2537 MQRC_CHANNEL_NOT_AVAILABLE
#   ./mq-fault.sh qmgr-down                       the queue manager stops: clients fail with 2538 / 2009
#
#   ./mq-fault.sh reset  [<queue>]                undo everything above (for the queue, if given)
#   ./mq-fault.sh status [<queue>]                show the queue's limits and the channel state
#
# channel-stopped, drop-connections and qmgr-down affect every client, including Equinox routes.
cd "$(dirname "$0")" || exit 1
QM=QM1
CHANNEL=DEV.APP.SVRCONN
CONTAINER=ibm-mq

mqsc() {
  printf '%s\n' "$@" | docker exec -i "$CONTAINER" runmqsc "$QM" | grep -E 'AMQ[0-9]{4}[EW]|^ +[A-Z]+\(' | grep -vE 'AMQ8147E|AMQ9533W'
}

need_queue() {
  [ -n "$1" ] || { echo "Missing queue name"; exit 2; }
}

running() {
  [ "$(docker inspect -f '{{.State.Running}}' "$CONTAINER" 2>/dev/null)" = true ]
}

case "$1" in
  put-inhibited)
    need_queue "$2"; mqsc "ALTER QLOCAL('$2') PUT(DISABLED)" ;;
  queue-full)
    need_queue "$2"; mqsc "ALTER QLOCAL('$2') MAXDEPTH(0)" ;;
  msg-too-big)
    need_queue "$2"; mqsc "ALTER QLOCAL('$2') MAXMSGL(${3:-10})" ;;
  not-authorized)
    # a profile for exactly this queue is more specific than CUSTOMER.** / DEV.** and wins
    need_queue "$2"; mqsc "SET AUTHREC PROFILE('$2') OBJTYPE(QUEUE) PRINCIPAL('app') AUTHADD(INQ,DSP)" ;;
  drop-connections)
    # STATUS(INACTIVE): running instances end, new connections are still accepted
    mqsc "STOP CHANNEL($CHANNEL) MODE(FORCE) STATUS(INACTIVE)" ;;
  channel-stopped)
    mqsc "STOP CHANNEL($CHANNEL) MODE(FORCE) STATUS(STOPPED)" ;;
  qmgr-down)
    docker compose stop mq ;;
  reset)
    if ! running; then
      docker compose start mq
      echo "Waiting for $QM..."
      until [ "$(docker inspect -f '{{.State.Health.Status}}' "$CONTAINER")" = healthy ]; do
        timeout 2 tail -f /dev/null
      done
    fi
    mqsc "START CHANNEL($CHANNEL)"
    if [ -n "$2" ]; then
      mqsc "ALTER QLOCAL('$2') PUT(ENABLED) MAXDEPTH(5000) MAXMSGL(4194304)"
      mqsc "DELETE AUTHREC PROFILE('$2') OBJTYPE(QUEUE) PRINCIPAL('app')"
    fi
    echo "Reset done" ;;
  status)
    running || { echo "Queue manager container is not running"; exit 1; }
    [ -n "$2" ] && mqsc "DISPLAY QLOCAL('$2') PUT MAXDEPTH MAXMSGL CURDEPTH" \
                        "DISPLAY AUTHREC PROFILE('$2') OBJTYPE(QUEUE)"
    mqsc "DISPLAY CHSTATUS($CHANNEL)" "DISPLAY CHANNEL($CHANNEL) MCAUSER" ;;
  *)
    sed -n '2,17p' "$0" | sed 's/^# \{0,1\}//'; exit 2 ;;
esac
