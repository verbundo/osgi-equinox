#!/bin/sh
# Publish a test message to a queue of the local IBM MQ, and optionally wait for the reply.
# Uses the MQ messaging REST API (https://localhost:9443), so no MQ client is needed.
#
#   ./mq-send.sh [options] <queue> <file | ->
#
#   -r <queue>      reply queue: set ReplyToQ and wait for the reply
#   -k              match the reply by the request's CorrelId (needs -c) instead of its MsgId
#   -t <seconds>    how long to wait for the reply (default 30)
#   -c <id>         CorrelId of the request: ID:<48 hex digits>, or text (up to 24 characters)
#   -P              persistent message (default: not persistent)
#   -o <file>       write the reply body to this file (default: standard output)
#   -v              print the request's MsgId and the reply's MQ headers on standard error
#
# The body is sent as text (format MQSTR). Message properties and binary bodies are not
# supported by the REST API of this MQ version.
#
# Exit status: 0 sent (and reply received), 1 no reply within the timeout, 2 error.
# Settings from the environment: MQ_REST (https://localhost:9443), MQ_QMGR (QM1), MQ_USER (app),
# MQ_PASSWORD (default: secrets/app-password next to this script).
DIR=$(cd "$(dirname "$0")" && pwd)
REST=${MQ_REST:-https://localhost:9443}
QMGR=${MQ_QMGR:-QM1}
USER=${MQ_USER:-app}
PASSWORD=${MQ_PASSWORD:-$(cat "$DIR/secrets/app-password" 2>/dev/null)}

reply_queue= ; match=msgid ; timeout=30 ; correl= ; ctype="text/plain;charset=utf-8"
persistence=nonPersistent ; out= ; verbose=
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

usage() { sed -n '2,20p' "$0" | sed 's/^# \{0,1\}//'; exit 2; }

while getopts "r:kt:c:Po:vh" opt; do
  case $opt in
    r) reply_queue=$OPTARG ;;
    k) match=correlid ;;
    t) timeout=$OPTARG ;;
    c) correl=$OPTARG ;;
    P) persistence=persistent ;;
    o) out=$OPTARG ;;
    v) verbose=1 ;;
    *) usage ;;
  esac
done
shift $((OPTIND - 1))
[ $# -eq 2 ] || usage
queue=$1 ; body=$2
[ "$body" = - ] || [ -f "$body" ] || { echo "No such file: $body" >&2; exit 2; }
[ "$match" = correlid ] && [ -z "$correl" ] && { echo "-k needs -c" >&2; exit 2; }

# text CorrelId -> ID:<48 hex digits>, padded with zeros like MQ does
if [ -n "$correl" ] && [ "${correl#ID:}" = "$correl" ]; then
  hex=$(printf '%s' "$correl" | head -c 24 | od -An -tx1 | tr -d ' \n')
  correl="ID:$(printf '%-48s' "$hex" | tr ' ' 0)"
fi

header() {  # value of header $1 in file $2
  tr -d '\r' < "$2" | awk -F': ' -v h="$1" 'tolower($1)==h {print $2}'
}

curl_mq() {
  curl -sk -u "$USER:$PASSWORD" -H "ibm-mq-rest-csrf-token: x" "$@"
}

# ---- send
set -- -H "Content-Type: $ctype" -H "ibm-mq-md-persistence: $persistence"
[ -n "$reply_queue" ] && set -- "$@" -H "ibm-mq-md-replyTo: $reply_queue"
[ -n "$correl" ] && set -- "$@" -H "ibm-mq-md-correlationId: $correl"
status=$(curl_mq "$@" --data-binary @"$body" -D "$tmp/sent.h" -o "$tmp/sent.b" -w '%{http_code}' \
  "$REST/ibmmq/rest/v3/messaging/qmgr/$QMGR/queue/$queue/message")
if [ "$status" != 201 ]; then
  echo "Send to $queue failed: HTTP $status $(cat "$tmp/sent.b")" >&2; exit 2
fi
msgid=$(header ibm-mq-md-messageid "$tmp/sent.h")
[ -n "$verbose" ] && echo "sent to $queue, MsgId $msgid" >&2
[ -z "$reply_queue" ] && exit 0

# ---- wait for the reply
want=$msgid ; [ "$match" = correlid ] && want=$correl
status=$(curl_mq -X DELETE -D "$tmp/reply.h" -o "$tmp/reply.b" -w '%{http_code}' \
  "$REST/ibmmq/rest/v3/messaging/qmgr/$QMGR/queue/$reply_queue/message?correlationId=$want&wait=$((timeout * 1000))")
case $status in
  200)
    [ -n "$verbose" ] && tr -d '\r' < "$tmp/reply.h" | grep -i '^ibm-mq-' >&2
    if [ -n "$out" ]; then cp "$tmp/reply.b" "$out"; else cat "$tmp/reply.b"; echo; fi
    exit 0 ;;
  204)
    echo "No reply on $reply_queue with CorrelId $want within ${timeout}s" >&2; exit 1 ;;
  *)
    echo "Waiting on $reply_queue failed: HTTP $status $(cat "$tmp/reply.b")" >&2; exit 2 ;;
esac
