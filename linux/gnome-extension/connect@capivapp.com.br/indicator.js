// Celular no topo da tela: ícone com a bateria e um menu com o estado e as ações rápidas.

import Clutter from "gi://Clutter";
import GObject from "gi://GObject";
import St from "gi://St";
import * as PanelMenu from "resource:///org/gnome/shell/ui/panelMenu.js";
import * as PopupMenu from "resource:///org/gnome/shell/ui/popupMenu.js";

import { launchEloApp } from "./daemon.js";

const describeState = (device) => {
  const battery = device.status?.battery;
  const parts = ["Conectado"];
  if (battery && battery.charge >= 0)
    parts.push(`${battery.charge}%${battery.isCharging ? ", carregando" : ""}`);
  const signal = Object.values(device.status?.signal ?? {})[0];
  if (signal) parts.push(`sinal ${signal.signalStrength}/4`);
  return parts.join(" · ");
};

const accepts = (device, kind) => (device.incomingCapabilities ?? []).includes(kind);

// Cada ação aparece só se o aparelho aceita o pacote.
const ACTIONS = [
  {
    kind: "kdeconnect.findmyphone.request",
    label: "Tocar o aparelho",
    run: (daemon, device) => daemon.invoke(device.id, "findmyphone.ring"),
  },
  {
    kind: "kdeconnect.clipboard",
    label: "Enviar a área de transferência",
    run: (daemon, device) => daemon.invoke(device.id, "clipboard.send"),
  },
  {
    kind: "kdeconnect.elo.gallery.request",
    label: "Galeria",
    run: (_daemon, device) => launchEloApp(["--device", device.id, "--open", "gallery"]),
  },
  {
    kind: "kdeconnect.sms.request",
    label: "Mensagens",
    run: (_daemon, device) => launchEloApp(["--device", device.id, "--open", "messages"]),
  },
];

export const EloIndicator = GObject.registerClass(
  class EloIndicator extends PanelMenu.Button {
    _init(daemon) {
      super._init(0.5, "CapivaConnect");
      this._daemon = daemon;
      const box = new St.BoxLayout({ style_class: "panel-status-menu-box" });
      this._icon = new St.Icon({ icon_name: "phone-symbolic", style_class: "system-status-icon" });
      this._label = new St.Label({ y_align: Clutter.ActorAlign.CENTER });
      box.add_child(this._icon);
      box.add_child(this._label);
      this.add_child(box);
      this._unsubscribe = daemon.onChanged(() => this._rebuild());
      this._rebuild();
    }

    destroy() {
      this._unsubscribe();
      super.destroy();
    }

    _rebuild() {
      const devices = this._daemon.connected;
      this.visible = devices.length > 0;
      const charge = devices[0]?.status?.battery?.charge;
      this._label.text = charge >= 0 ? ` ${charge}%` : "";
      this.menu.removeAll();
      devices.forEach((device, index) => this._addDevice(device, index > 0));
      this.menu.addMenuItem(new PopupMenu.PopupSeparatorMenuItem());
      this.menu.addAction("Abrir o CapivaConnect", () => launchEloApp([]));
    }

    _addDevice(device, needsSeparator) {
      if (needsSeparator) this.menu.addMenuItem(new PopupMenu.PopupSeparatorMenuItem());
      const header = new PopupMenu.PopupImageMenuItem(device.name, "phone-symbolic");
      header.label.style = "font-weight: bold;";
      header.connect("activate", () => launchEloApp(["--device", device.id]));
      this.menu.addMenuItem(header);
      const state = new PopupMenu.PopupMenuItem(describeState(device), { reactive: false });
      this.menu.addMenuItem(state);
      this._addNowPlaying(device);
      this._addNotifications(device);
      ACTIONS.filter((action) => accepts(device, action.kind)).forEach((action) =>
        this.menu.addAction(action.label, () => action.run(this._daemon, device)),
      );
    }

    _addNowPlaying(device) {
      const playing = (device.status?.media ?? []).find((player) => player.isPlaying);
      if (!playing) return;
      const text = [playing.title, playing.artist].filter(Boolean).join(" · ");
      this.menu.addMenuItem(
        new PopupMenu.PopupImageMenuItem(text, "audio-x-generic-symbolic", { reactive: false }),
      );
    }

    _addNotifications(device) {
      const count = (device.status?.notifications ?? []).length;
      if (count === 0) return;
      const label = count === 1 ? "1 notificação" : `${count} notificações`;
      this.menu.addAction(label, () => launchEloApp(["--device", device.id]));
    }
  },
);
