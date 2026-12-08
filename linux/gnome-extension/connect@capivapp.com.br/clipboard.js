// O GNOME não expõe a área de transferência a programas em segundo plano no Wayland. Esta ponte
// publica `br.com.capivapp.connect.Clipboard` no barramento de sessão para o `elod` ler, gravar e saber quando o
// conteúdo muda: texto, imagem ou arquivos copiados no Nautilus.

import GLib from "gi://GLib";
import Gio from "gi://Gio";
import Meta from "gi://Meta";
import St from "gi://St";

const BUS_NAME = "br.com.capivapp.connect.Clipboard";
const OBJECT_PATH = "/br/com/capivapp/connect/Clipboard";
const INTERFACE = `
<node>
  <interface name="br.com.capivapp.connect.Clipboard">
    <method name="GetText"><arg type="s" name="text" direction="out"/></method>
    <method name="SetText"><arg type="s" name="text" direction="in"/></method>
    <method name="GetMimeTypes"><arg type="as" name="types" direction="out"/></method>
    <method name="GetContent">
      <arg type="s" name="mime" direction="in"/>
      <arg type="ay" name="data" direction="out"/>
    </method>
    <method name="SetContent">
      <arg type="s" name="mime" direction="in"/>
      <arg type="ay" name="data" direction="in"/>
    </method>
    <signal name="Changed"><arg type="s" name="text"/></signal>
    <signal name="ContentChanged"><arg type="as" name="types"/></signal>
  </interface>
</node>`;

// Conteúdo que não é texto: vai como arquivo, não como o caminho em texto.
const isFileContent = (mime) =>
  mime.startsWith("image/") || mime === "x-special/gnome-copied-files";

export class ClipboardBridge {
  constructor() {
    this._clipboard = St.Clipboard.get_default();
    this._lastText = "";
    this._ignoreNextChange = false;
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

  destroy() {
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

  GetMimeTypes() {
    return this._clipboard.get_mimetypes(St.ClipboardType.CLIPBOARD);
  }

  GetContentAsync([mime], invocation) {
    this._clipboard.get_content(St.ClipboardType.CLIPBOARD, mime, (_clipboard, bytes) => {
      const data = bytes ? bytes.toArray() : new Uint8Array();
      invocation.return_value(new GLib.Variant("(ay)", [data]));
    });
  }

  // O que o Elo grava não volta como mudança.
  SetContent(mime, data) {
    this._ignoreNextChange = true;
    this._clipboard.set_content(St.ClipboardType.CLIPBOARD, mime, new GLib.Bytes(data));
  }

  _onOwnerChanged(type) {
    if (type !== Meta.SelectionType.SELECTION_CLIPBOARD) return;
    if (this._ignoreNextChange) {
      this._ignoreNextChange = false;
      return;
    }
    const mimes = this._clipboard.get_mimetypes(St.ClipboardType.CLIPBOARD);
    if (mimes.some(isFileContent)) {
      this._exported.emit_signal("ContentChanged", new GLib.Variant("(as)", [mimes]));
      return;
    }
    this._clipboard.get_text(St.ClipboardType.CLIPBOARD, (_clipboard, text) =>
      this._emitChanged(text),
    );
  }

  _emitChanged(text) {
    if (!text || text === this._lastText) return;
    this._lastText = text;
    this._exported.emit_signal("Changed", new GLib.Variant("(s)", [text]));
  }
}
