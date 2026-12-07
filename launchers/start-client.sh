#!/bin/sh
set -eu
SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
cd "$SCRIPT_DIR"
export REMOTE_AIME_SERVER_URL="${REMOTE_AIME_SERVER_URL:-http://localhost:18765}"
exec java -jar "$SCRIPT_DIR/remoteaime-client.jar" "$@"
