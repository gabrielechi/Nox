#!/usr/bin/env bash
# Builds the NOX server of this repository (src/Server) and starts it on 127.0.0.1:<port> with a throw-away data
# folder and the rate limits raised for tests, then waits until it answers. Used by the Android workflow; locally:
#   android/interop/start-server.sh 5080 /tmp/nox-interop
set -euo pipefail
port="${1:-5080}"
work="${2:-${RUNNER_TEMP:-/tmp}/nox-interop}"
root="$(cd "$(dirname "$0")/../.." && pwd)"

dotnet build "$root/src/Server/Server.csproj" --configuration Release --output "$work/server" --nologo --verbosity quiet
cd "$work/server"
Server__ListenAddress=127.0.0.1 Server__HttpPort="$port" Server__HttpsPort=0 Server__DataDirectory="$work/data" \
Security__LoginAttemptsPerMinute=10000 Security__UsernameChecksPerMinute=10000 Security__MessagesPerMinute=10000 \
Log__ToFile=false \
  nohup dotnet Server.dll > "$work/server.log" 2>&1 &

for _ in $(seq 1 90); do
  if curl --silent --output /dev/null "http://127.0.0.1:$port/"; then
    echo "NOX server listening on http://127.0.0.1:$port (log: $work/server.log)"
    exit 0
  fi
  sleep 1
done
echo "The NOX server did not start:" >&2
cat "$work/server.log" >&2
exit 1
