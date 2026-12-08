// Cliente do `elod` (`app.elo.Daemon`): guarda a lista de aparelhos e avisa quando ela muda.

import GLib from "gi://GLib";
import Gio from "gi://Gio";

const INTERFACE = `
<node>
  <interface name="app.elo.Daemon">
    <method name="ListDevices"><arg type="s" direction="out"/></method>
    <method name="Invoke">
      <arg type="s" name="device" direction="in"/>
      <arg type="s" name="action" direction="in"/>
      <arg type="s" name="args" direction="in"/>
      <arg type="s" direction="out"/>
    </method>
    <signal name="DevicesChanged"/>
    <signal name="DeviceChanged"><arg type="s"/></signal>
  </interface>
</node>`;

const DaemonProxy = Gio.DBusProxy.makeProxyWrapper(INTERFACE);

const findGtkApp = () =>
  GLib.find_program_in_path("elo-gtk") ??
  GLib.build_filenamev([GLib.get_home_dir(), ".local", "bin", "elo-gtk"]);

/** Abre o app GTK do Elo com os argumentos (`--device`, `--open`, `--thread`). */
export const launchEloApp = (args = []) => {
  try {
    GLib.spawn_async(null, [findGtkApp(), ...args], null, GLib.SpawnFlags.DEFAULT, null);
  } catch (error) {
    console.warn(`Elo: não abriu o app: ${error.message}`);
  }
};

export class DaemonClient {
  constructor() {
    this.devices = [];
    this._listeners = new Set();
    this._signalIds = [];
    this._proxy = new DaemonProxy(
      Gio.DBus.session,
      "app.elo.Daemon",
      "/app/elo/Daemon",
      (_proxy, error) => this._onReady(error),
      null,
      Gio.DBusProxyFlags.DO_NOT_AUTO_START,
    );
  }

  /** Aparelhos pareados e conectados agora. */
  get connected() {
    return this.devices.filter((device) => device.paired && device.reachable);
  }

  onChanged(listener) {
    this._listeners.add(listener);
    return () => this._listeners.delete(listener);
  }

  invoke(deviceId, action, args = {}) {
    this._proxy.InvokeRemote(deviceId, action, JSON.stringify(args), (_result, error) => {
      if (error) console.warn(`Elo: ${action} falhou: ${error.message}`);
    });
  }

  destroy() {
    this._signalIds.forEach((id) => this._proxy.disconnectSignal(id));
    this._listeners.clear();
  }

  _onReady(error) {
    if (error) return console.warn(`Elo: sem o serviço: ${error.message}`);
    this._signalIds.push(this._proxy.connectSignal("DevicesChanged", () => this.refresh()));
    this._signalIds.push(this._proxy.connectSignal("DeviceChanged", () => this.refresh()));
    this._proxy.connect("notify::g-name-owner", () => this.refresh());
    this.refresh();
  }

  refresh() {
    this._proxy.ListDevicesRemote((result, error) => {
      const [text] = result ?? ["[]"];
      this.devices = error ? [] : JSON.parse(text);
      this._listeners.forEach((listener) => listener());
    });
  }
}
