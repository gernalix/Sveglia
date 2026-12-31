#!/bin/sh
set -eu
root="$HOME/.local/lib/sveglia"
bin="$HOME/.local/bin/sveglia"
unit="$HOME/.config/systemd/user/sveglia.service"
test -f "$root/.installed"
systemctl --user disable --now sveglia.service
"$bin" recover
# Non toccare altri file presenti nell'albero, dati privati o voci del portachiavi.
unlink "$bin"
unlink "$unit"
unlink "$root/current"
for release in "$root"/release-????????; do
    test -d "$release" && test ! -L "$release" && test -f "$release/uninstall.sh" || continue
    for installed in "$release"/companion/*.py "$release"/LICENSE "$release"/NOTICE "$release"/uninstall.sh \
        "$release"/previous-cli "$release"/previous-unit; do
        if test -f "$installed"; then unlink "$installed"; fi
    done
    rmdir "$release/companion" "$release" 2>/dev/null || true
done
unlink "$root/.installed"
rmdir "$root" 2>/dev/null || true
systemctl --user daemon-reload
echo "Servizio rimosso. Dati personali e credenziali conservati."
