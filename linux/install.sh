#!/bin/sh
# Instala o CapivaConnect para o usuário atual, em ~/.local, sem root.
#   ./install.sh            compila em modo release e instala
#   ./install.sh --no-build instala o que já está compilado
set -eu
here=$(cd "$(dirname "$0")" && pwd)
target="${CARGO_TARGET_DIR:-$here/target}/release"

if [ "${1:-}" != "--no-build" ]; then
    (cd "$here" && nice -n 19 cargo build --release -p elo-daemon -p elo-gtk -p elo-cli)
fi

# Instalação antiga, de quando o app se chamava Elo (app.elo.Elo / elo-clipboard@elo.app).
rm -f "$HOME/.local/share/applications/app.elo.Elo.desktop" "$HOME/.local/share/icons/hicolor/scalable/apps/app.elo.Elo.svg"
rm -rf "$HOME/.local/share/gnome-shell/extensions/elo-clipboard@elo.app"
if command -v gsettings >/dev/null; then
    old_list=$(gsettings get org.gnome.shell enabled-extensions)
    new_list=$(printf '%s' "$old_list" | sed "s/, 'elo-clipboard@elo.app'//; s/'elo-clipboard@elo.app', //; s/'elo-clipboard@elo.app'//")
    [ "$old_list" = "$new_list" ] || gsettings set org.gnome.shell enabled-extensions "$new_list"
fi

install -Dm755 "$target/elod" "$HOME/.local/bin/elod"
install -Dm755 "$target/elo-gtk" "$HOME/.local/bin/elo-gtk"
install -Dm755 "$target/elo" "$HOME/.local/bin/elo"
# A sessão gráfica não tem ~/.local/bin no PATH: o atalho leva o caminho completo.
sed "s|^Exec=elo-gtk|Exec=$HOME/.local/bin/elo-gtk|" "$here/dist/br.com.capivapp.connect.desktop" > "$HOME/.local/share/applications/br.com.capivapp.connect.desktop"
install -Dm644 "$here/dist/br.com.capivapp.connect.png" "$HOME/.local/share/icons/hicolor/512x512/apps/br.com.capivapp.connect.png"
rm -f "$HOME/.local/share/icons/hicolor/scalable/apps/br.com.capivapp.connect.svg"
gtk-update-icon-cache -q -t "$HOME/.local/share/icons/hicolor" 2>/dev/null || true
install -Dm644 "$here/dist/elod.service" "$HOME/.config/systemd/user/elod.service"
install -Dm755 "$here/dist/nautilus-send.sh" "$HOME/.local/share/nautilus/scripts/Enviar para o celular"

extension="$HOME/.local/share/gnome-shell/extensions/connect@capivapp.com.br"
mkdir -p "$extension"
cp "$here/gnome-extension/connect@capivapp.com.br/"* "$extension/"

systemctl --user daemon-reload
systemctl --user enable elod.service
systemctl --user restart elod.service
# No Wayland o Shell só enxerga extensão nova depois de sair e entrar; até lá o `enable` falha.
# Nesse caso a extensão entra direto na lista de habilitadas e carrega na próxima sessão.
if ! gnome-extensions enable connect@capivapp.com.br 2>/dev/null && command -v gsettings >/dev/null; then
    enabled=$(gsettings get org.gnome.shell enabled-extensions)
    case "$enabled" in
        *connect@capivapp.com.br*) ;;
        "@as []") gsettings set org.gnome.shell enabled-extensions "['connect@capivapp.com.br']" ;;
        *) gsettings set org.gnome.shell enabled-extensions "${enabled%]}, 'connect@capivapp.com.br']" ;;
    esac
fi

echo "CapivaConnect instalado. Para a área de transferência automática no GNOME, saia e entre de novo na sessão."
