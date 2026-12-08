// O GNOME não expõe a área de transferência a programas em segundo plano no Wayland. Esta
// extensão publica `app.elo.Clipboard` no barramento de sessão para o `elod` ler, gravar e
// saber quando o conteúdo muda.

import GLib from "gi://GLib";
import Gio from "gi://Gio";
import Meta from "gi://Meta";
import St from "gi://St";
import { Extension } from "resource:///org/gnome/shell/extensions/extension.js";

const BUS_NAME = "app.elo.Clipboard";
const OBJECT_PATH = "/app/elo/Clipboard";
const INTERFACE = `
<node>
  <interface name="app.elo.Clipboard">
    <method name="GetText"><arg type="s" name="text" direction="out"/></method>
    <method name="SetText"><arg type="s" name="text" direction="in"/></method>
    <signal name="Changed"><arg type="s" name="text"/></signal>
  </interface>
</node>`;

export default class EloClipboardExtension extends Extension {
  enable() {
    this._clipboard = St.Clipboard.get_default();
    this._lastText = "";
    this._exported = Gio.DBusExportedObject.wrapJSObject(INTERFACE, this);
    this._exported.export(Gio.DBus.session, OBJECT_PATH);
    this._nameId = Gio.bus_own_name_on_connection(
      Gio.DBus.session,
      BUS_NAME,
      Gio.BusNameOwnerFlags.NONE,
      null,
      null,
    );
    this._selection = global.display.get_selection();
    this._ownerChangedId = this._selection.connect("owner-changed", (_selection, type) =>
      this._onOwnerChanged(type),
    );
  }

  disable() {
    this._selection.disconnect(this._ownerChangedId);
    Gio.bus_unown_name(this._nameId);
    this._exported.unexport();
    this._exported = null;
    this._selection = null;
    this._clipboard = null;
  }

  GetTextAsync(_parameters, invocation) {
    this._clipboard.get_text(St.ClipboardType.CLIPBOARD, (_clipboard, text) => {
      invocation.return_value(new GLib.Variant("(s)", [text ?? ""]));
    });
  }

  SetText(text) {
    this._lastText = text;
    this._clipboard.set_text(St.ClipboardType.CLIPBOARD, text);
  }

  _onOwnerChanged(type) {
    if (type !== Meta.SelectionType.SELECTION_CLIPBOARD) return;
    this._clipboard.get_text(St.ClipboardType.CLIPBOARD, (_clipboard, text) =>
      this._emitChanged(text),
    );
  }

  // O texto que o próprio Elo gravou não volta como mudança.
  _emitChanged(text) {
    if (!text || text === this._lastText) return;
    this._lastText = text;
    this._exported.emit_signal("Changed", new GLib.Variant("(s)", [text]));
  }
}
