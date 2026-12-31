#!/usr/bin/env bash
# Container Fedora a rete spenta e senza periferiche audio fisiche.
set -euo pipefail
test "$(id -u)" = 10001
test ! -e /dev/snd
test "$HOME" = /tmp/home
test "$XDG_RUNTIME_DIR" = /tmp/runtime
test -e /.dockerenv
umask 077
mkdir -p "$HOME" "$XDG_RUNTIME_DIR"
if [ -z "${DBUS_SESSION_BUS_ADDRESS:-}" ]; then
    exec dbus-run-session -- bash ci/pipewire.sh
fi
export XDG_DATA_HOME="$HOME/data" XDG_STATE_HOME="$HOME/state" PULSE_SERVER="unix:$XDG_RUNTIME_DIR/pulse/native"
cat /etc/fedora-release
python3 --version
pipewire --version
python3 -m unittest discover -s tests -q
pipewire >"$HOME/pipewire.log" 2>&1 &
core=$!
for i in {1..100}; do
    if [ -S "$XDG_RUNTIME_DIR/pipewire-0" ]; then break; fi
    sleep 0.1
done
wireplumber >"$HOME/policy.log" 2>&1 &
policy=$!
pipewire-pulse >"$HOME/pulse.log" 2>&1 &
pulse=$!
finish() {
    local rc=$?
    kill "$pulse" "$policy" "$core" 2>/dev/null || true
    wait || true
    if [ "$rc" -ne 0 ]; then tail -n 12 "$HOME"/*.log; fi
}
trap finish EXIT
for i in {1..100}; do
    if pactl info >/dev/null 2>&1; then break; fi
    sleep 0.1
done
pactl load-module module-null-sink sink_name=ae_ci channels=2 >/dev/null
pactl set-default-sink ae_ci
python3 -m ci.pipewire_check
