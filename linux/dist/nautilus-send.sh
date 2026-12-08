#!/bin/sh
# Script do Nautilus: botão direito > Scripts > Enviar para o celular.
IFS='
'
# shellcheck disable=SC2086
exec elo send $NAUTILUS_SCRIPT_SELECTED_FILE_PATHS
