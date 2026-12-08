#!/bin/sh
# Instala o Elo para o usuário atual, em ~/.local, sem root.
#   ./install.sh            compila em modo release e instala
#   ./install.sh --no-build instala o que já está compilado
set -eu
here=$(cd "$(dirname "$0")" && pwd)
target="${CARGO_TARGET_DIR:-$here/target}/release"

if [ "${1:-}" != "--no-build" ]; then
    (cd "$here" && nice -n 19 cargo build --release -p elo-daemon -p elo-gtk -p elo-cli)
fi

install -Dm755 "$target/elod" "$HOME/.local/bin/elod"
install -Dm755 "$target/elo-gtk" "$HOME/.local/bin/elo-gtk"
install -Dm755 "$target/elo" "$HOME/.local/bin/elo"
# A sessão gráfica não tem ~/.local/bin no PATH: o atalho leva o caminho completo.
sed "s|^Exec=elo-gtk|Exec=$HOME/.local/bin/elo-gtk|" "$here/dist/app.elo.Elo.desktop" > "$HOME/.local/share/applications/app.elo.Elo.desktop"
install -Dm644 "$here/dist/app.elo.Elo.svg" "$HOME/.local/share/icons/hicolor/scalable/apps/app.elo.Elo.svg"
install -Dm644 "$here/dist/elod.service" "$HOME/.config/systemd/user/elod.service"
install -Dm755 "$here/dist/nautilus-send.sh" "$HOME/.local/share/nautilus/scripts/Enviar para o celular"

extension="$HOME/.local/share/gnome-shell/extensions/elo-clipboard@elo.app"
mkdir -p "$extension"
cp "$here/gnome-extension/elo-clipboard@elo.app/"* "$extension/"

systemctl --user daemon-reload
systemctl --user enable elod.service
systemctl --user restart elod.service
# No Wayland o Shell só enxerga extensão nova depois de sair e entrar; até lá o `enable` falha.
# Nesse caso a extensão entra direto na lista de habilitadas e carrega na próxima sessão.
if ! gnome-extensions enable elo-clipboard@elo.app 2>/dev/null && command -v gsettings >/dev/null; then
    enabled=$(gsettings get org.gnome.shell enabled-extensions)
    case "$enabled" in
        *elo-clipboard@elo.app*) ;;
        "@as []") gsettings set org.gnome.shell enabled-extensions "['elo-clipboard@elo.app']" ;;
        *) gsettings set org.gnome.shell enabled-extensions "${enabled%]}, 'elo-clipboard@elo.app']" ;;
    esac
fi

echo "Elo instalado. Para a área de transferência automática no GNOME, saia e entre de novo na sessão."
