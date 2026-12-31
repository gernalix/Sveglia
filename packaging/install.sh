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
if [ -L "$bin" ] || [ -L "$unit" ] || [ -L "$root" ] ||
   { [ ! -f "$root/.installed" ] && { [ -e "$bin" ] || [ -e "$unit" ] || [ -e "$root" ]; }; }; then
    echo "Percorso già utilizzato da un'altra installazione" >&2
    exit 1
fi
mkdir -p "$root" "$(dirname "$bin")" "$(dirname "$unit")"
release=$(mktemp -d "$root/release-XXXXXXXX")
mkdir "$release/companion"
install -m 600 companion/*.py "$release/companion/"
install -m 600 LICENSE NOTICE "$release/"
install -m 700 packaging/uninstall.sh "$release/uninstall.sh"
(cd "$release" && /usr/bin/python3 -B -m companion --help >/dev/null)
previous=
active=no
if [ -L "$root/current" ]; then
    previous=$(readlink "$root/current")
    case "$previous" in
        "$root"/release-????????) test -d "$previous" && test -f "$previous/uninstall.sh" ;;
        *) echo "Collegamento precedente non valido" >&2; exit 1 ;;
    esac
    install -m 700 "$bin" "$release/previous-cli"
    install -m 600 "$unit" "$release/previous-unit"
fi
rollback_install() {
    code=$?
    trap - EXIT
    if [ "$code" -ne 0 ] && [ -n "$previous" ]; then
        echo "Aggiornamento interrotto. Ripristino della versione precedente." >&2
        systemctl --user stop sveglia.service || true
        ln -s "$previous" "$release.previous"
        mv -Tf "$release.previous" "$root/current"
        install -m 700 "$release/previous-cli" "$bin"
        install -m 600 "$release/previous-unit" "$unit"
        systemctl --user daemon-reload
        if [ "$active" = yes ]; then systemctl --user start sveglia.service; fi
    fi
    exit "$code"
}
if systemctl --user is-active --quiet sveglia.service; then
    test -n "$previous" || { echo "Servizio preesistente non gestito" >&2; exit 1; }
    active=yes
    systemctl --user stop sveglia.service
fi
trap rollback_install EXIT
ln -s "$release" "$release.link"
mv -Tf "$release.link" "$root/current"
install -m 700 packaging/sveglia "$bin"
install -m 600 packaging/sveglia.service "$unit"
touch "$root/.installed"
systemctl --user daemon-reload
systemctl --user enable --now sveglia.service
systemctl --user is-active --quiet sveglia.service
"$bin" doctor
trap - EXIT
if [ -n "$previous" ]; then
    unlink "$release/previous-cli"
    unlink "$release/previous-unit"
fi
