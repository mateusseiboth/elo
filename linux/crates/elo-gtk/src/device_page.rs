//! Página de um aparelho: pareamento ou, se pareado, os cartões de cada função.

use std::rc::Rc;

use adw::prelude::*;
use gtk::glib;
use serde_json::{Value, json};

use crate::widgets::{build_button, build_icon_button, find_device_icon, show_toast};
use crate::window::AppState;

/// Chamada ao daemon disparada por um botão.
pub type DaemonCall = fn(Rc<AppState>, String) -> std::pin::Pin<Box<dyn std::future::Future<Output = ()>>>;

/// O que cada cartão precisa para agir sobre o aparelho.
#[derive(Clone)]
pub struct PageContext {
    pub state: Rc<AppState>,
    pub device_id: String,
}

impl PageContext {
    /// Chama a ação e mostra `done` (ou o erro) num aviso.
    pub fn invoke(&self, action: &str, args: Value, done: Option<&'static str>) {
        let context = self.clone();
        let action = action.to_owned();
        glib::spawn_future_local(async move {
            let result = context.state.client.invoke(&context.device_id, &action, args).await;
            let message = match (&result, done) {
                (Ok(_), Some(done)) => done.to_owned(),
                (Ok(_), None) => return,
                (Err(error), _) => error.clone(),
            };
            show_toast(&context.state.navigation, &message);
        });
    }

    pub fn call_daemon(&self, call: DaemonCall) {
        glib::spawn_future_local(call(self.state.clone(), self.device_id.clone()));
    }
}

pub struct DevicePage {
    pub navigation_page: adw::NavigationPage,
    scroller: gtk::ScrolledWindow,
    title: adw::WindowTitle,
    context: PageContext,
}

impl DevicePage {
    pub fn new(state: Rc<AppState>, device_id: &str) -> DevicePage {
        let title = adw::WindowTitle::new("", "");
        let header = adw::HeaderBar::builder().title_widget(&title).build();
        let scroller = gtk::ScrolledWindow::builder().vexpand(true).hscrollbar_policy(gtk::PolicyType::Never).build();
        let view = adw::ToolbarView::new();
        view.add_top_bar(&header);
        view.set_content(Some(&scroller));
        let navigation_page = adw::NavigationPage::new(&view, "Aparelho");
        DevicePage { navigation_page, scroller, title, context: PageContext { state, device_id: device_id.to_owned() } }
    }

    /// Remonta o conteúdo sem perder a rolagem.
    pub fn update(&self, device: Option<&Value>) {
        let Some(device) = device else {
            self.scroller.set_child(Some(&build_gone_page()));
            return;
        };
        let name = device["name"].as_str().unwrap_or_default();
        self.title.set_title(name);
        self.title.set_subtitle(&crate::widgets::describe_device_state(device));
        self.navigation_page.set_title(name);
        let position = self.scroller.vadjustment().value();
        self.scroller.set_child(Some(&build_content(&self.context, device)));
        let adjustment = self.scroller.vadjustment();
        glib::idle_add_local_once(move || adjustment.set_value(position));
    }
}

fn build_gone_page() -> adw::StatusPage {
    adw::StatusPage::builder()
        .title("Aparelho esquecido")
        .description("Escolha outro na lista.")
        .icon_name("phone-symbolic")
        .build()
}

fn has_capability(device: &Value, list: &str, kind: &str) -> bool {
    device[list].as_array().is_some_and(|items| items.iter().any(|item| item == kind))
}

/// O aparelho aceita receber `kind` de nós.
fn accepts(device: &Value, kind: &str) -> bool {
    has_capability(device, "incomingCapabilities", kind)
}

/// O aparelho manda `kind` para nós.
fn provides(device: &Value, kind: &str) -> bool {
    has_capability(device, "outgoingCapabilities", kind)
}

type SectionBuilder = fn(&PageContext, &Value) -> Option<gtk::Widget>;

const SECTIONS: [SectionBuilder; 8] = [
    build_hero,
    build_call_group,
    build_media_group,
    build_share_group,
    build_explore_group,
    build_notifications_group,
    build_device_group,
    build_unpair_group,
];

fn build_content(context: &PageContext, device: &Value) -> gtk::Widget {
    let paired = device["paired"].as_bool().unwrap_or(false);
    let reachable = device["reachable"].as_bool().unwrap_or(false);
    let pair_state = device["pairState"].as_str().unwrap_or_default();
    match (pair_state, paired, reachable) {
        ("requestedByPeer", _, _) => build_incoming_request(context, device),
        ("requested", _, _) => build_waiting_page(device),
        (_, false, _) => build_pair_page(context, device),
        (_, true, false) => build_offline_page(context, device),
        _ => build_paired_page(context, device),
    }
}

fn build_paired_page(context: &PageContext, device: &Value) -> gtk::Widget {
    let column = gtk::Box::builder()
        .orientation(gtk::Orientation::Vertical)
        .spacing(24)
        .margin_top(24)
        .margin_bottom(24)
        .margin_start(12)
        .margin_end(12)
        .build();
    for section in SECTIONS.iter().filter_map(|build| build(context, device)) {
        column.append(&section);
    }
    adw::Clamp::builder().maximum_size(760).child(&column).build().upcast()
}

fn build_pair_page(context: &PageContext, device: &Value) -> gtk::Widget {
    let page = adw::StatusPage::builder()
        .title(device["name"].as_str().unwrap_or_default())
        .description("Pareie para usar este aparelho com o computador.")
        .icon_name(find_device_icon(device["type"].as_str().unwrap_or_default()))
        .build();
    let button =
        gtk::Button::builder().label("Parear").halign(gtk::Align::Center).css_classes(["pill", "suggested-action"]).build();
    let context = context.clone();
    button.connect_clicked(move |_| {
        context.call_daemon(|state, device_id| {
            Box::pin(async move {
                let _ = state.client.proxy.request_pairing(&device_id).await;
            })
        });
    });
    page.set_child(Some(&button));
    page.upcast()
}

fn build_waiting_page(device: &Value) -> gtk::Widget {
    let code = device["verificationCode"].as_str().unwrap_or_default();
    adw::StatusPage::builder()
        .title("Aceite no outro aparelho")
        .description(format!("Confira se ele mostra o código {code}."))
        .icon_name("dialog-password-symbolic")
        .build()
        .upcast()
}

fn build_incoming_request(context: &PageContext, device: &Value) -> gtk::Widget {
    let code = device["verificationCode"].as_str().unwrap_or_default();
    let page = adw::StatusPage::builder()
        .title(format!("\"{}\" quer parear", device["name"].as_str().unwrap_or_default()))
        .description(format!("Confira se o outro aparelho mostra o código {code}."))
        .icon_name("dialog-password-symbolic")
        .build();
    let buttons = gtk::Box::builder().spacing(12).halign(gtk::Align::Center).build();
    let reject = gtk::Button::builder().label("Recusar").css_classes(["pill"]).build();
    let accept = gtk::Button::builder().label("Parear").css_classes(["pill", "suggested-action"]).build();
    let reject_context = context.clone();
    reject.connect_clicked(move |_| {
        reject_context.call_daemon(|state, device_id| {
            Box::pin(async move {
                let _ = state.client.proxy.reject_pairing(&device_id).await;
            })
        });
    });
    let accept_context = context.clone();
    accept.connect_clicked(move |_| {
        accept_context.call_daemon(|state, device_id| {
            Box::pin(async move {
                let _ = state.client.proxy.accept_pairing(&device_id).await;
            })
        });
    });
    buttons.append(&reject);
    buttons.append(&accept);
    page.set_child(Some(&buttons));
    page.upcast()
}

fn build_offline_page(context: &PageContext, device: &Value) -> gtk::Widget {
    let page = adw::StatusPage::builder()
        .title("Fora de alcance")
        .description("Abra o CapivaConnect no aparelho e conecte os dois na mesma rede.")
        .icon_name(find_device_icon(device["type"].as_str().unwrap_or_default()))
        .build();
    page.set_child(build_unpair_group(context, device).as_ref());
    page.upcast()
}

// ---------------------------------------------------------------- cartões

fn build_group(title: &str) -> adw::PreferencesGroup {
    adw::PreferencesGroup::builder().title(title).build()
}

fn build_action_row(title: &str, subtitle: &str, icon: &str) -> adw::ActionRow {
    let row = adw::ActionRow::builder().title(title).subtitle(subtitle).build();
    row.add_prefix(&gtk::Image::from_icon_name(icon));
    row
}

fn add_action_button(
    context: &PageContext,
    row: &adw::ActionRow,
    label: &str,
    icon: &str,
    action: &'static str,
    done: Option<&'static str>,
) {
    let button = build_button(label, icon);
    let context = context.clone();
    button.connect_clicked(move |_| context.invoke(action, json!({}), done));
    row.add_suffix(&button);
}

fn build_call_group(context: &PageContext, device: &Value) -> Option<gtk::Widget> {
    let call = device["status"]["call"].as_object()?;
    let group = build_group("Chamada");
    let caller = call.get("caller").and_then(Value::as_str).unwrap_or_default();
    let row = build_action_row(caller, "Ligação no celular", "call-start-symbolic");
    let can_control = accepts(device, "kdeconnect.elo.telephony.action");
    let ringing = call.get("event").and_then(Value::as_str) == Some("ringing");
    let buttons: Vec<(&str, &str, &'static str)> = match (can_control, ringing) {
        (true, true) => {
            vec![("Recusar", "call-stop-symbolic", "telephony.reject"), ("Atender", "call-start-symbolic", "telephony.answer")]
        }
        (true, false) => vec![("Encerrar", "call-stop-symbolic", "telephony.hangup")],
        (false, _) => vec![("Silenciar", "audio-volume-muted-symbolic", "telephony.mute")],
    };
    for (label, icon, action) in buttons {
        add_action_button(context, &row, label, icon, action, None);
    }
    group.add(&row);
    Some(group.upcast())
}

fn describe_battery(battery: &Value) -> Option<String> {
    let charge = battery["charge"].as_i64().filter(|charge| *charge >= 0)?;
    let charging = match battery["isCharging"].as_bool().unwrap_or(false) {
        true => ", carregando",
        false => "",
    };
    Some(format!("{charge}%{charging}"))
}

fn build_device_group(context: &PageContext, device: &Value) -> Option<gtk::Widget> {
    let group = build_group("Aparelho");
    let mut has_rows = false;
    if let Some(battery) = describe_battery(&device["status"]["battery"]) {
        group.add(&build_action_row("Bateria", &battery, "battery-symbolic"));
        has_rows = true;
    }
    let signal = device["status"]["signal"].as_object().and_then(|signals| signals.values().next().cloned());
    if let Some(signal) = signal {
        let strength = signal["signalStrength"].as_i64().unwrap_or(0);
        let subtitle = format!("{} · {}/4", signal["networkType"].as_str().unwrap_or_default(), strength);
        group.add(&build_action_row("Sinal", &subtitle, "network-cellular-symbolic"));
        has_rows = true;
    }
    if accepts(device, "kdeconnect.findmyphone.request") {
        let row = build_action_row("Encontrar", "Faz o aparelho tocar alto", "find-location-symbolic");
        add_action_button(context, &row, "Tocar", "audio-volume-high-symbolic", "findmyphone.ring", Some("Tocando no aparelho"));
        group.add(&row);
        has_rows = true;
    }
    has_rows.then(|| group.upcast())
}

fn build_media_group(context: &PageContext, device: &Value) -> Option<gtk::Widget> {
    if !provides(device, "kdeconnect.mpris") {
        return None;
    }
    let players = device["status"]["media"].as_array().cloned().unwrap_or_default();
    let group = build_group("Tocando no aparelho");
    if players.is_empty() {
        group.add(&build_action_row("Nada tocando", "Abra um app de música ou vídeo no aparelho", "audio-x-generic-symbolic"));
        return Some(group.upcast());
    }
    let cards = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(12).build();
    for player in &players {
        cards.append(&build_player_card(context, player));
    }
    group.add(&cards);
    Some(group.upcast())
}

fn build_album_art(player: &Value) -> gtk::Widget {
    const ART_SIZE: i32 = 112;
    let path = player["eloArtUrl"].as_str().and_then(|url| url.strip_prefix("file://")).map(str::to_owned);
    let content: gtk::Widget = match path {
        Some(path) => {
            let picture = gtk::Picture::builder().content_fit(gtk::ContentFit::Cover).build();
            picture.set_filename(Some(&path));
            picture.upcast()
        }
        None => gtk::Image::builder().icon_name("audio-x-generic-symbolic").pixel_size(44).opacity(0.6).build().upcast(),
    };
    // A capa pede o tamanho natural da imagem; os `Clamp` seguram o quadrado.
    let width = adw::Clamp::builder().maximum_size(ART_SIZE).tightening_threshold(ART_SIZE).child(&content).build();
    let square = adw::Clamp::builder()
        .orientation(gtk::Orientation::Vertical)
        .maximum_size(ART_SIZE)
        .tightening_threshold(ART_SIZE)
        .child(&width)
        .build();
    let frame = gtk::Box::builder()
        .width_request(ART_SIZE)
        .height_request(ART_SIZE)
        .hexpand(false)
        .halign(gtk::Align::Start)
        .valign(gtk::Align::Center)
        .css_classes(["elo-art"])
        .overflow(gtk::Overflow::Hidden)
        .build();
    content.set_size_request(ART_SIZE, ART_SIZE);
    frame.append(&square);
    frame.upcast()
}

fn build_player_card(context: &PageContext, player: &Value) -> gtk::Widget {
    let name = player["player"].as_str().unwrap_or_default().to_owned();
    let title = player["title"].as_str().filter(|title| !title.is_empty()).unwrap_or(&name).to_owned();
    let artist = player["artist"].as_str().unwrap_or_default();
    let subtitle = [artist, name.as_str()].iter().filter(|part| !part.is_empty()).copied().collect::<Vec<_>>().join(" · ");

    let card = gtk::Box::builder().spacing(16).css_classes(["card", "elo-media-card"]).build();
    card.append(&build_album_art(player));
    let column =
        gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(4).valign(gtk::Align::Center).hexpand(true).build();
    column.append(
        &gtk::Label::builder()
            .label(&title)
            .xalign(0.0)
            .ellipsize(gtk::pango::EllipsizeMode::End)
            .css_classes(["elo-media-title"])
            .build(),
    );
    column.append(
        &gtk::Label::builder()
            .label(&subtitle)
            .xalign(0.0)
            .ellipsize(gtk::pango::EllipsizeMode::End)
            .css_classes(["dim-label"])
            .build(),
    );
    let length = player["length"].as_f64().unwrap_or(0.0);
    if length > 0.0 {
        let progress = gtk::ProgressBar::builder()
            .fraction((player["pos"].as_f64().unwrap_or(0.0) / length).clamp(0.0, 1.0))
            .margin_top(6)
            .build();
        column.append(&progress);
    }
    let controls = build_player_controls(context, &name, player["isPlaying"].as_bool().unwrap_or(false));
    if let Some(volume) = player["volume"].as_i64() {
        controls.append(&build_volume_control(context, &name, volume));
    }
    column.append(&controls);
    card.append(&column);
    card.upcast()
}

/// Volume em passos de 10: botões em vez de arrastar, porque cada atualização remonta a página.
fn build_volume_control(context: &PageContext, name: &str, volume: i64) -> gtk::Box {
    const STEP: i64 = 10;
    let control = gtk::Box::builder().spacing(4).hexpand(true).halign(gtk::Align::End).valign(gtk::Align::Center).build();
    let steps =
        [("audio-volume-low-symbolic", "Diminuir o volume", -STEP), ("audio-volume-high-symbolic", "Aumentar o volume", STEP)];
    let label = gtk::Label::builder().label(format!("{volume}%")).width_chars(4).css_classes(["numeric", "dim-label"]).build();
    for (index, (icon, tooltip, delta)) in steps.into_iter().enumerate() {
        let button = build_icon_button(icon, tooltip);
        let context = context.clone();
        let name = name.to_owned();
        let target = (volume + delta).clamp(0, 100);
        button.connect_clicked(move |_| context.invoke("mprisremote.volume", json!({ "player": name, "volume": target }), None));
        control.append(&button);
        if index == 0 {
            control.append(&label);
        }
    }
    control
}

fn build_player_controls(context: &PageContext, name: &str, playing: bool) -> gtk::Box {
    let controls = gtk::Box::builder().spacing(8).margin_top(6).build();
    let play_icon = match playing {
        true => "media-playback-pause-symbolic",
        false => "media-playback-start-symbolic",
    };
    let buttons = [
        ("media-skip-backward-symbolic", "Previous", "Anterior", false),
        (play_icon, "PlayPause", "Tocar ou pausar", true),
        ("media-skip-forward-symbolic", "Next", "Próxima", false),
    ];
    for (icon, action, tooltip, is_main) in buttons {
        let button = build_icon_button(icon, tooltip);
        if is_main {
            button.set_css_classes(&["suggested-action", "elo-play-button"]);
        }
        let context = context.clone();
        let name = name.to_owned();
        button.connect_clicked(move |_| context.invoke("mprisremote.control", json!({ "player": name, "action": action }), None));
        controls.append(&button);
    }
    controls
}

/// Cabeçalho com o aparelho em destaque, bateria e ações rápidas.
#[expect(clippy::unnecessary_wraps, reason = "assinatura comum da tabela SECTIONS")]
fn build_hero(context: &PageContext, device: &Value) -> Option<gtk::Widget> {
    let hero = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(18).css_classes(["elo-hero"]).build();
    let top = gtk::Box::builder().spacing(20).build();
    let icon = gtk::Image::builder()
        .icon_name(find_device_icon(device["type"].as_str().unwrap_or_default()))
        .pixel_size(64)
        .css_classes(["elo-hero-icon"])
        .valign(gtk::Align::Center)
        .build();
    top.append(&icon);
    let column =
        gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(6).valign(gtk::Align::Center).hexpand(true).build();
    column.append(
        &gtk::Label::builder()
            .label(device["name"].as_str().unwrap_or_default())
            .xalign(0.0)
            .css_classes(["elo-hero-name"])
            .build(),
    );
    column.append(
        &gtk::Label::builder()
            .label(crate::widgets::describe_device_state(device))
            .xalign(0.0)
            .css_classes(["elo-hero-state"])
            .build(),
    );
    if let Some(charge) = device["status"]["battery"]["charge"].as_f64().filter(|charge| *charge >= 0.0) {
        let level = gtk::LevelBar::builder()
            .min_value(0.0)
            .max_value(100.0)
            .value(charge)
            .css_classes(["elo-battery"])
            .margin_top(4)
            .build();
        level.remove_offset_value(Some(gtk::LEVEL_BAR_OFFSET_LOW));
        level.remove_offset_value(Some(gtk::LEVEL_BAR_OFFSET_HIGH));
        level.remove_offset_value(Some(gtk::LEVEL_BAR_OFFSET_FULL));
        column.append(&level);
    }
    top.append(&column);
    hero.append(&top);
    hero.append(&build_quick_actions(context, device));
    Some(hero.upcast())
}

type QuickAction = (&'static str, &'static str, &'static str, fn(&PageContext));

fn build_quick_actions(context: &PageContext, device: &Value) -> gtk::Box {
    let actions: [(&str, QuickAction); 6] = [
        ("kdeconnect.share.request", ("document-send-symbolic", "Enviar", "", pick_files)),
        (
            "kdeconnect.clipboard",
            ("edit-paste-symbolic", "Copiar lá", "", |context| {
                context.invoke("clipboard.send", json!({}), Some("Área de transferência enviada"));
            }),
        ),
        ("kdeconnect.elo.gallery.request", ("image-x-generic-symbolic", "Galeria", "", crate::gallery::open)),
        (
            "kdeconnect.findmyphone.request",
            ("find-location-symbolic", "Tocar", "", |context| {
                context.invoke("findmyphone.ring", json!({}), Some("Tocando no aparelho"));
            }),
        ),
        ("kdeconnect.sms.request", ("mail-unread-symbolic", "Mensagens", "", crate::messages::open)),
        (
            "kdeconnect.ping",
            ("preferences-system-notifications-symbolic", "Chamar", "", |context| {
                context.invoke("ping.send", json!({}), Some("Chamado enviado"));
            }),
        ),
    ];
    let row = gtk::Box::builder().spacing(18).halign(gtk::Align::Start).build();
    for (capability, (icon, label, _, run)) in actions {
        if !accepts(device, capability) {
            continue;
        }
        let item = gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(6).build();
        let button = gtk::Button::builder()
            .icon_name(icon)
            .tooltip_text(label)
            .css_classes(["elo-quick-button"])
            .halign(gtk::Align::Center)
            .build();
        let context = context.clone();
        button.connect_clicked(move |_| run(&context));
        item.append(&button);
        item.append(&gtk::Label::builder().label(label).css_classes(["elo-quick-label"]).build());
        row.append(&item);
    }
    row
}

fn build_share_group(context: &PageContext, device: &Value) -> Option<gtk::Widget> {
    if !accepts(device, "kdeconnect.share.request") {
        return None;
    }
    let group = build_group("Enviar");
    let files = build_action_row("Arquivos", "Fotos, documentos, o que for", "document-send-symbolic");
    let pick = build_button("Escolher", "folder-open-symbolic");
    let pick_context = context.clone();
    pick.connect_clicked(move |_| pick_files(&pick_context));
    files.add_suffix(&pick);
    group.add(&files);

    if accepts(device, "kdeconnect.clipboard") {
        let clipboard = build_action_row("Área de transferência", "Manda o que está copiado agora", "edit-paste-symbolic");
        add_action_button(
            context,
            &clipboard,
            "Enviar",
            "document-send-symbolic",
            "clipboard.send",
            Some("Área de transferência enviada"),
        );
        group.add(&clipboard);
    }

    let entry = adw::EntryRow::builder().title("Link ou texto").show_apply_button(true).build();
    let entry_context = context.clone();
    entry.connect_apply(move |entry| {
        let text = entry.text().trim().to_owned();
        let is_link = text.starts_with("http://") || text.starts_with("https://");
        let (action, args, done) = match is_link {
            true => ("share.url", json!({ "url": text }), "Link aberto no aparelho"),
            false => ("share.text", json!({ "text": text }), "Texto enviado"),
        };
        entry_context.invoke(action, args, Some(done));
        entry.set_text("");
    });
    group.add(&entry);

    if accepts(device, "kdeconnect.elo.handoff") {
        let handoff = adw::EntryRow::builder().title("Continuar no aparelho (link)").show_apply_button(true).build();
        let handoff_context = context.clone();
        handoff.connect_apply(move |entry| {
            let url = entry.text().trim().to_owned();
            handoff_context.invoke("handoff.send", json!({ "url": url, "title": url }), Some("Sugestão enviada ao aparelho"));
            entry.set_text("");
        });
        group.add(&handoff);
    }
    Some(group.upcast())
}

fn pick_files(context: &PageContext) {
    let dialog = gtk::FileDialog::builder().title("Enviar arquivos").modal(true).build();
    let context = context.clone();
    glib::spawn_future_local(async move {
        let Ok(files) = dialog.open_multiple_future(Some(&context.state.window)).await else {
            return;
        };
        let paths: Vec<String> = (0..files.n_items())
            .filter_map(|index| files.item(index).and_downcast::<gtk::gio::File>())
            .filter_map(|file| file.path())
            .map(|path| path.display().to_string())
            .collect();
        show_toast(&context.state.navigation, "Enviando");
        context.invoke("share.files", json!({ "paths": paths }), Some("Arquivos enviados"));
    });
}

fn build_explore_group(context: &PageContext, device: &Value) -> Option<gtk::Widget> {
    let group = build_group("No computador");
    let mut has_rows = false;
    if accepts(device, "kdeconnect.elo.gallery.request") {
        group.add(&build_navigation_row(
            context,
            "Galeria",
            "Fotos e vídeos do aparelho",
            "image-x-generic-symbolic",
            crate::gallery::open,
        ));
        has_rows = true;
    }
    if provides(device, "kdeconnect.sms.messages") {
        group.add(&build_navigation_row(
            context,
            "Mensagens",
            "Ler e responder SMS",
            "mail-unread-symbolic",
            crate::messages::open,
        ));
        has_rows = true;
    }
    if accepts(device, "kdeconnect.elo.screen.request") {
        let row = build_action_row("Tela do aparelho", "Ver e controlar com o mouse", "video-display-symbolic");
        add_action_button(
            context,
            &row,
            "Espelhar",
            "view-mirror-symbolic",
            "screen.start",
            Some("Aceite no aparelho para começar"),
        );
        group.add(&row);
        has_rows = true;
    }
    if accepts(device, "kdeconnect.elo.camera.request") {
        group.add(&build_camera_row(context, device));
        has_rows = true;
    }
    has_rows.then(|| group.upcast())
}

fn build_navigation_row(
    context: &PageContext,
    title: &str,
    subtitle: &str,
    icon: &str,
    open: fn(&PageContext),
) -> adw::ActionRow {
    let row = build_action_row(title, subtitle, icon);
    row.set_activatable(true);
    row.add_suffix(&gtk::Image::from_icon_name("go-next-symbolic"));
    let context = context.clone();
    row.connect_activated(move |_| open(&context));
    row
}

fn build_camera_row(context: &PageContext, device: &Value) -> adw::SwitchRow {
    let active = device["status"]["camera"]["active"].as_bool().unwrap_or(false);
    let row = adw::SwitchRow::builder()
        .title("Câmera como webcam")
        .subtitle("Aparece como câmera nos apps de vídeo")
        .active(active)
        .build();
    row.add_prefix(&gtk::Image::from_icon_name("camera-web-symbolic"));
    let context = context.clone();
    row.connect_active_notify(move |row| {
        let (action, done) = match row.is_active() {
            true => ("camera.start", "Aceite no aparelho para ligar a câmera"),
            false => ("camera.stop", "Câmera desligada"),
        };
        context.invoke(action, json!({}), Some(done));
    });
    row
}

fn build_notifications_group(context: &PageContext, device: &Value) -> Option<gtk::Widget> {
    let notifications = device["status"]["notifications"].as_array().filter(|list| !list.is_empty())?;
    let group = build_group("Notificações");
    for notification in notifications.iter().take(12) {
        group.add(&build_notification_row(context, notification));
    }
    Some(group.upcast())
}

/// Duas primeiras linhas com texto, até 160 caracteres: e-mail longo não vira um paredão.
fn summarize_text(text: &str) -> String {
    const MAX_CHARS: usize = 160;
    let lines: Vec<&str> = text.lines().map(str::trim).filter(|line| !line.is_empty()).take(2).collect();
    let joined = lines.join("\n");
    match joined.chars().count() > MAX_CHARS {
        true => format!("{}…", joined.chars().take(MAX_CHARS).collect::<String>().trim_end()),
        false => joined,
    }
}

fn build_notification_row(context: &PageContext, notification: &Value) -> adw::ActionRow {
    let app = notification["appName"].as_str().unwrap_or_default();
    let title = notification["title"].as_str().unwrap_or_default();
    let row = adw::ActionRow::builder()
        .title(format!("{app}: {title}"))
        .subtitle(summarize_text(notification["text"].as_str().unwrap_or_default()))
        .subtitle_lines(2)
        .build();
    let id = notification["id"].as_str().unwrap_or_default().to_owned();
    if let Some(reply_id) = notification["replyId"].as_str() {
        let button = gtk::Button::builder().label("Responder").valign(gtk::Align::Center).css_classes(["flat"]).build();
        let context = context.clone();
        let reply_id = reply_id.to_owned();
        let title = title.to_owned();
        button.connect_clicked(move |_| crate::reply::present_dialog(&context, &reply_id, &title));
        row.add_suffix(&button);
    }
    if notification["isClearable"].as_bool().unwrap_or(false) {
        let button = build_icon_button("window-close-symbolic", "Dispensar");
        let context = context.clone();
        button.connect_clicked(move |_| context.invoke("notifications.dismiss", json!({ "id": id }), None));
        row.add_suffix(&button);
    }
    row
}

#[expect(clippy::unnecessary_wraps, reason = "assinatura comum da tabela SECTIONS")]
fn build_unpair_group(context: &PageContext, _device: &Value) -> Option<gtk::Widget> {
    let group = build_group("");
    let row = build_action_row("Desparear", "O aparelho vai precisar parear de novo", "edit-delete-symbolic");
    let button = gtk::Button::builder().label("Desparear").valign(gtk::Align::Center).css_classes(["destructive-action"]).build();
    let context = context.clone();
    button.connect_clicked(move |_| {
        context.call_daemon(|state, device_id| {
            Box::pin(async move {
                let _ = state.client.proxy.unpair(&device_id).await;
            })
        });
    });
    row.add_suffix(&button);
    group.add(&row);
    Some(group.upcast())
}
