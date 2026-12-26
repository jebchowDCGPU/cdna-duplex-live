#!/usr/bin/env bash
set -euo pipefail

pids="$(docker exec realtime1-omni pgrep -f '^/usr/bin/python3 /usr/local/bin/vllm serve ' || true)"
if [[ -n "$pids" ]]; then
  docker exec realtime1-omni kill -TERM $pids
fi
docker exec realtime1-omni python3 /staging/scripts/wait_duplex_port_free.py
bash /home/tai/realtime1-staging/scripts/launch_turbo_v11.sh
