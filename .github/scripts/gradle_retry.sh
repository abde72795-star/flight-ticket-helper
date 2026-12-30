#!/usr/bin/env bash
set -uo pipefail

# One invocation per CI stage keeps the compile acceptance gate visible as its own
# GitHub Actions step while preserving the original low-memory runner settings.
(
  while true; do
    echo "[monitor $(date -u +%T)] $(free -m | awk '/^Mem:/{print \"mem_used=\"$3\"MB mem_avail=\"$7\"MB\"} /^Swap:/{print \"swap_used=\"$3\"MB\"}' | tr '\n' ' ')disk_free=$(df -h --output=avail / | tail -1 | tr -d ' ')"
    sleep 30
  done
) &
monitor_pid=$!
trap 'kill "$monitor_pid" 2>/dev/null || true' EXIT

low_memory=(--no-parallel --max-workers=2 "-Dorg.gradle.jvmargs=-Xmx3g -Dfile.encoding=UTF-8" "-Pkotlin.daemon.jvmargs=-Xmx2g")

retry_gradle() {
  local attempt=1 status=0 log_file="$RUNNER_TEMP/gradle-attempt.log"
  while (( attempt <= 3 )); do
    echo "Gradle command attempt ${attempt}/3: $*"
    set +e
    ./gradlew "${low_memory[@]}" "$@" 2>&1 | tee "$log_file"
    status=${PIPESTATUS[0]}
    set -e
    if (( status == 0 )); then return 0; fi
    if ! grep -Eiq 'HTTP (429|5[0-9][0-9])|Too Many Requests|Service Unavailable|temporarily unavailable|Connection reset|Connection timed out|Read timed out|UnknownHostException|Could not (GET|HEAD)' "$log_file"; then
      echo "Non-transient Gradle failure; stopping without retry."
      return "$status"
    fi
    if (( attempt == 3 )); then break; fi
    local delay=$(( attempt * 20 ))
    echo "Transient repository/network failure; retrying in ${delay}s."
    sleep "$delay"
    ((attempt+=1))
  done
  return "$status"
}

if (( $# == 0 )); then
  echo "Usage: gradle_retry.sh <Gradle task> [arguments...]" >&2
  exit 2
fi

retry_gradle "$@"
