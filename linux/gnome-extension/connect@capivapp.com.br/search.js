// Busca da Visão Geral: "Ligar para Ana", conversas de SMS e ações do celular.

import GioUnix from "gi://GioUnix";
import St from "gi://St";

import { launchEloApp } from "./daemon.js";

const MAX_PER_KIND = 5;

/** Minúsculas e sem acento, para "joao" achar "João". */
const normalize = (text) =>
  String(text ?? "")
    .normalize("NFD")
    .replace(/\p{Diacritic}/gu, "")
    .toLowerCase();

const lastDigits = (number) =>
  String(number ?? "")
    .replace(/\D/g, "")
    .slice(-8);

const matches = (terms, haystack) => {
  const text = normalize(haystack);
  const digits = String(haystack).replace(/\D/g, "");
  return terms.every((term) => {
    const wanted = normalize(term);
    const wantedDigits = term.replace(/\D/g, "");
    return text.includes(wanted) || (wantedDigits.length >= 3 && digits.includes(wantedDigits));
  });
};

const findContactName = (device, address) => {
  const wanted = lastDigits(address);
  const contact = Object.values(device.status?.contacts ?? {}).find((candidate) =>
    (candidate.numbers ?? []).some((number) => lastDigits(number) === wanted),
  );
  return contact?.name || address;
};

const accepts = (device, kind) => (device.incomingCapabilities ?? []).includes(kind);

export class EloSearchProvider {
  constructor(daemon) {
    this._daemon = daemon;
    this._results = new Map();
    this.id = "br.com.capivapp.connect";
    this.isRemoteProvider = false;
    this.canLaunchSearch = true;
    this.appInfo = GioUnix.DesktopAppInfo.new("br.com.capivapp.connect.desktop");
  }

  getInitialResultSet(terms) {
    return Promise.resolve(this._search(terms));
  }

  getSubsearchResultSet(_previous, terms) {
    return Promise.resolve(this._search(terms));
  }

  getResultMetas(ids) {
    return Promise.resolve(
      ids
        .map((id) => this._results.get(id))
        .filter(Boolean)
        .map((result) => result.meta),
    );
  }

  filterResults(results, max) {
    return results.slice(0, max);
  }

  activateResult(id) {
    this._results.get(id)?.activate();
  }

  launchSearch() {
    launchEloApp([]);
  }

  _search(terms) {
    this._results.clear();
    this._daemon.connected.forEach((device) => {
      this._searchCalls(device, terms);
      this._searchConversations(device, terms);
      this._searchActions(device, terms);
    });
    return [...this._results.keys()];
  }

  _add(id, name, description, icon, activate) {
    const meta = {
      id,
      name,
      description,
      createIcon: (size) => new St.Icon({ icon_name: icon, icon_size: size }),
    };
    this._results.set(id, { meta, activate });
  }

  _searchCalls(device, terms) {
    if (!accepts(device, "kdeconnect.elo.telephony.action")) return;
    Object.values(device.status?.contacts ?? {})
      .flatMap((contact) =>
        (contact.numbers ?? []).map((number) => ({ name: contact.name, number })),
      )
      .filter(({ name, number }) => matches(terms, `${name} ${number}`))
      .slice(0, MAX_PER_KIND)
      .forEach(({ name, number }) =>
        this._add(
          `call|${device.id}|${number}`,
          `Ligar para ${name}`,
          `${number} · pelo ${device.name}`,
          "call-start-symbolic",
          () => this._daemon.invoke(device.id, "telephony.call", { number }),
        ),
      );
  }

  _searchConversations(device, terms) {
    (device.status?.conversations ?? [])
      .map((conversation) => ({
        ...conversation,
        name: findContactName(device, conversation.address),
      }))
      .filter((conversation) =>
        matches(terms, `${conversation.name} ${conversation.address} ${conversation.body}`),
      )
      .slice(0, MAX_PER_KIND)
      .forEach((conversation) =>
        this._add(
          `sms|${device.id}|${conversation.threadId}`,
          conversation.name,
          conversation.body,
          "mail-unread-symbolic",
          () => launchEloApp(["--device", device.id, "--thread", String(conversation.threadId)]),
        ),
      );
  }

  _searchActions(device, terms) {
    const actions = [
      {
        kind: "kdeconnect.findmyphone.request",
        words: "tocar encontrar achar procurar",
        label: `Tocar o ${device.name}`,
        icon: "find-location-symbolic",
        action: "findmyphone.ring",
      },
      {
        kind: "kdeconnect.clipboard",
        words: "enviar copiar area de transferencia colar",
        label: `Enviar a área de transferência para o ${device.name}`,
        icon: "edit-paste-symbolic",
        action: "clipboard.send",
      },
    ];
    actions
      .filter(
        (item) =>
          accepts(device, item.kind) && matches(terms, `${item.words} celular ${device.name}`),
      )
      .forEach((item) =>
        this._add(`${item.action}|${device.id}`, item.label, "CapivaConnect", item.icon, () =>
          this._daemon.invoke(device.id, item.action),
        ),
      );
  }
}
