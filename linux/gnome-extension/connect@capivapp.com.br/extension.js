// Extensão do Elo: ponte da área de transferência, celular no topo da tela e busca da Visão Geral.

import * as Main from "resource:///org/gnome/shell/ui/main.js";
import { Extension } from "resource:///org/gnome/shell/extensions/extension.js";

import { ClipboardBridge } from "./clipboard.js";
import { DaemonClient } from "./daemon.js";
import { EloIndicator } from "./indicator.js";
import { EloSearchProvider } from "./search.js";

// O GNOME não tem API pública para acrescentar busca: usamos a interna, com proteção, para que
// uma mudança nela só desligue a busca e não a extensão inteira.
const searchResults = () => Main.overview.searchController?._searchResults;

export default class EloExtension extends Extension {
  enable() {
    this._clipboard = new ClipboardBridge();
    this._daemon = new DaemonClient();
    this._indicator = new EloIndicator(this._daemon);
    Main.panel.addToStatusArea(this.uuid, this._indicator);
    this._search = new EloSearchProvider(this._daemon);
    try {
      searchResults()?._registerProvider(this._search);
    } catch (error) {
      console.warn(`CapivaConnect: busca indisponível: ${error.message}`);
    }
  }

  disable() {
    try {
      searchResults()?._unregisterProvider(this._search);
    } catch (error) {
      console.warn(`CapivaConnect: ${error.message}`);
    }
    this._indicator.destroy();
    this._daemon.destroy();
    this._clipboard.destroy();
    this._search = null;
    this._indicator = null;
    this._daemon = null;
    this._clipboard = null;
  }
}
