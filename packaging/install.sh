#!/bin/sh
# Installazione per l'utente corrente. I dati non risiedono nell'albero del programma.
set -eu
umask 077
cd "$(dirname "$0")/.."
for binary in python3 pw-play pactl secret-tool systemctl; do
    command -v "$binary" >/dev/null || { echo "Manca $binary" >&2; exit 1; }
done
/usr/bin/python3 -c 'import sys; assert sys.version_info >= (3,11)'
root="$HOME/.local/lib/sveglia"
bin="$HOME/.local/bin/sveglia"
unit="$HOME/.config/systemd/user/sveglia.service"
if [ ! -f "$root/.installed" ] && { [ -e "$bin" ] || [ -e "$unit" ] || [ -e "$root" ]; }; then
    echo "Percorso già utilizzato da un'altra installazione" >&2
    exit 1
fi
mkdir -p "$root" "$(dirname "$bin")" "$(dirname "$unit")"
release=$(mktemp -d "$root/release-XXXXXXXX")
mkdir "$release/companion"
install -m 600 companion/*.py "$release/companion/"
install -m 600 LICENSE "$release/LICENSE"
install -m 700 packaging/uninstall.sh "$release/uninstall.sh"
(cd "$release" && /usr/bin/python3 -B -m companion --help >/dev/null)
if systemctl --user is-active --quiet sveglia.service; then
    systemctl --user stop sveglia.service
fi
ln -s "$release" "$release.link"
mv -Tf "$release.link" "$root/current"
install -m 700 packaging/sveglia "$bin"
install -m 600 packaging/sveglia.service "$unit"
touch "$root/.installed"
systemctl --user daemon-reload
systemctl --user enable --now sveglia.service
systemctl --user is-active --quiet sveglia.service
"$bin" doctor
