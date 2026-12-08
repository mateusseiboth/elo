//! Janela principal: aparelhos à esquerda, o aparelho escolhido à direita.

use std::cell::RefCell;
use std::rc::Rc;

use adw::prelude::*;
use futures_util::StreamExt;
use gtk::glib;
use serde_json::Value;

use crate::client::Client;
use crate::device_page::DevicePage;
use crate::widgets::{build_icon_button, describe_device_state, find_device_icon, show_toast};

type PageSlot = RefCell<Option<DevicePage>>;

pub struct AppState {
    pub client: Client,
    pub window: adw::ApplicationWindow,
    pub navigation: adw::NavigationView,
    list: gtk::ListBox,
    selected: RefCell<Option<String>>,
    page: PageSlot,
}

type SectionOpener = fn(&crate::device_page::PageContext);

/// Seções que `--open` sabe abrir.
const SECTIONS: [(&str, SectionOpener); 2] = [("gallery", crate::gallery::open), ("messages", crate::messages::open)];

pub fn show(
    app: &adw::Application,
    initial_device: Option<String>,
    initial_section: Option<String>,
    initial_thread: Option<String>,
) {
    if let Some(window) = app.active_window() {
        window.present();
        return;
    }
    let window =
        adw::ApplicationWindow::builder().application(app).title("CapivaConnect").default_width(1040).default_height(720).build();
    window.set_content(Some(&build_status("Conectando", "Procurando o serviço do CapivaConnect.", "content-loading-symbolic")));
    window.present();
    glib::spawn_future_local(async move {
        glib::g_debug!("elo", "conectando ao daemon");
        let Ok(client) = Client::connect().await else {
            window.set_content(Some(&build_offline_page(&window)));
            return;
        };
        if client.proxy.local_device().await.is_err() {
            window.set_content(Some(&build_offline_page(&window)));
            return;
        }
        glib::g_debug!("elo", "daemon respondeu");
        let state = build_layout(client, window);
        refresh_devices(&state).await;
        listen_signals(&state);
        let Some(device_id) = initial_device else {
            return;
        };
        select_device(&state, &device_id);
        let context = crate::device_page::PageContext { state: state.clone(), device_id };
        if let Some(thread_id) = initial_thread.and_then(|thread| thread.parse::<i64>().ok()) {
            crate::messages::open_thread(&context, thread_id);
            return;
        }
        let section = SECTIONS.iter().find(|(name, _)| initial_section.as_deref() == Some(*name));
        if let Some((_, open)) = section {
            open(&context);
        }
    });
}

fn build_status(title: &str, description: &str, icon: &str) -> adw::StatusPage {
    adw::StatusPage::builder().title(title).description(description).icon_name(icon).build()
}

/// O daemon não respondeu: oferece iniciar e tentar de novo.
fn build_offline_page(window: &adw::ApplicationWindow) -> gtk::Widget {
    let page =
        build_status("O CapivaConnect não está rodando", "Inicie o serviço para ver os aparelhos.", "network-offline-symbolic");
    let button =
        gtk::Button::builder().label("Iniciar").halign(gtk::Align::Center).css_classes(["pill", "suggested-action"]).build();
    let app_window = window.clone();
    button.connect_clicked(move |_| {
        let started = std::process::Command::new("systemctl")
            .args(["--user", "start", "elod.service"])
            .status()
            .is_ok_and(|status| status.success());
        if !started {
            let _ = std::process::Command::new(find_daemon()).spawn();
        }
        let window = app_window.clone();
        glib::timeout_add_seconds_local_once(2, move || {
            if let Some(app) = window.application().and_downcast::<adw::Application>() {
                window.close();
                show(&app, None, None, None);
            }
        });
    });
    page.set_child(Some(&button));
    let view = adw::ToolbarView::new();
    view.add_top_bar(&adw::HeaderBar::new());
    view.set_content(Some(&page));
    view.upcast()
}

fn find_daemon() -> std::path::PathBuf {
    let sibling = std::env::current_exe().ok().and_then(|exe| exe.parent().map(|dir| dir.join("elod")));
    sibling.filter(|path| path.exists()).unwrap_or_else(|| "elod".into())
}

fn build_layout(client: Client, window: adw::ApplicationWindow) -> Rc<AppState> {
    let list = gtk::ListBox::builder().css_classes(["navigation-sidebar"]).build();
    let sidebar_header = adw::HeaderBar::new();
    let refresh = build_icon_button("view-refresh-symbolic", "Procurar aparelhos");
    let add = build_icon_button("list-add-symbolic", "Adicionar por endereço");
    sidebar_header.pack_start(&add);
    sidebar_header.pack_end(&refresh);
    let sidebar = adw::ToolbarView::new();
    sidebar.add_top_bar(&sidebar_header);
    sidebar.set_content(Some(&gtk::ScrolledWindow::builder().child(&list).vexpand(true).build()));

    let navigation = adw::NavigationView::new();
    let empty = adw::ToolbarView::new();
    empty.add_top_bar(&adw::HeaderBar::new());
    empty.set_content(Some(&build_status(
        "Escolha um aparelho",
        "Abra o CapivaConnect no celular na mesma rede.",
        "phone-symbolic",
    )));
    navigation.add(&adw::NavigationPage::new(&empty, "CapivaConnect"));

    let split = adw::NavigationSplitView::new();
    split.set_sidebar(Some(&adw::NavigationPage::new(&sidebar, "Aparelhos")));
    split.set_content(Some(&adw::NavigationPage::new(&navigation, "CapivaConnect")));
    let toasts = adw::ToastOverlay::new();
    toasts.set_child(Some(&split));
    window.set_content(Some(&toasts));

    let state = Rc::new(AppState { client, window, navigation, list, selected: RefCell::default(), page: RefCell::default() });
    connect_sidebar(&state, &refresh, &add, &split);
    state
}

fn connect_sidebar(state: &Rc<AppState>, refresh: &gtk::Button, add: &gtk::Button, split: &adw::NavigationSplitView) {
    let refresh_state = state.clone();
    refresh.connect_clicked(move |button| {
        let state = refresh_state.clone();
        show_toast(button, "Procurando aparelhos");
        glib::spawn_future_local(async move {
            let _ = state.client.proxy.refresh().await;
        });
    });
    let add_state = state.clone();
    add.connect_clicked(move |_| ask_address(&add_state));
    let select_state = state.clone();
    let split = split.clone();
    state.list.connect_row_activated(move |_, row| {
        let device_id = row.widget_name().to_string();
        select_device(&select_state, &device_id);
        split.set_show_content(true);
    });
}

fn ask_address(state: &Rc<AppState>) {
    let entry = gtk::Entry::builder().placeholder_text("192.168.0.10").activates_default(true).build();
    let dialog =
        adw::AlertDialog::new(Some("Adicionar por endereço"), Some("Use quando o aparelho está em outra rede ou numa VPN."));
    dialog.set_extra_child(Some(&entry));
    dialog.add_responses(&[("cancel", "Cancelar"), ("add", "Adicionar")]);
    dialog.set_response_appearance("add", adw::ResponseAppearance::Suggested);
    dialog.set_default_response(Some("add"));
    let window = state.window.clone();
    let state = state.clone();
    dialog.connect_response(None, move |_, response| {
        if response != "add" {
            return;
        }
        let address = entry.text().to_string();
        let state = state.clone();
        glib::spawn_future_local(async move {
            let message = match state.client.proxy.connect_address(&address).await {
                Ok(()) => "Chamado enviado. O aparelho aparece em instantes.",
                Err(_) => "Endereço inválido.",
            };
            show_toast(&state.list, message);
        });
    });
    dialog.present(Some(&window));
}

pub fn select_device(state: &Rc<AppState>, device_id: &str) {
    state.selected.replace(Some(device_id.to_owned()));
    let page = DevicePage::new(state.clone(), device_id);
    state.navigation.replace(std::slice::from_ref(&page.navigation_page));
    state.page.replace(Some(page));
    reload_page(state);
}

fn reload_page(state: &Rc<AppState>) {
    let Some(device_id) = state.selected.borrow().clone() else {
        return;
    };
    let state = state.clone();
    glib::spawn_future_local(async move {
        let device = state.client.device(&device_id).await;
        if let Some(page) = state.page.borrow().as_ref() {
            page.update(device.as_ref());
        }
    });
}

async fn refresh_devices(state: &Rc<AppState>) {
    let devices = state.client.devices().await;
    while let Some(row) = state.list.first_child() {
        state.list.remove(&row);
    }
    for device in &devices {
        state.list.append(&build_device_row(device));
    }
    let placeholder = gtk::Label::builder().label("Nenhum aparelho por perto").css_classes(["dim-label"]).margin_top(24).build();
    state.list.set_placeholder(Some(&placeholder));
    reload_page(state);
}

fn build_device_row(device: &Value) -> adw::ActionRow {
    let row = adw::ActionRow::builder()
        .title(device["name"].as_str().unwrap_or_default())
        .subtitle(describe_device_state(device))
        .activatable(true)
        .name(device["id"].as_str().unwrap_or_default())
        .build();
    row.add_prefix(&gtk::Image::from_icon_name(find_device_icon(device["type"].as_str().unwrap_or_default())));
    row
}

fn listen_signals(state: &Rc<AppState>) {
    let devices_state = state.clone();
    glib::spawn_future_local(async move {
        let Ok(mut stream) = devices_state.client.proxy.receive_devices_changed().await else {
            return;
        };
        while stream.next().await.is_some() {
            refresh_devices(&devices_state).await;
        }
    });
    let selected_state = state.clone();
    glib::spawn_future_local(async move {
        let Ok(mut stream) = selected_state.client.proxy.receive_device_changed().await else {
            return;
        };
        while let Some(signal) = stream.next().await {
            let is_selected =
                signal.args().is_ok_and(|args| selected_state.selected.borrow().as_deref() == Some(args.device_id.as_str()));
            if is_selected {
                refresh_devices(&selected_state).await;
            }
        }
    });
    let pair_state = state.clone();
    glib::spawn_future_local(async move {
        let Ok(mut stream) = pair_state.client.proxy.receive_pair_requested().await else {
            return;
        };
        while let Some(signal) = stream.next().await {
            if let Ok(args) = signal.args() {
                ask_pairing(&pair_state, &args.device_id, &args.name, &args.code);
            }
        }
    });
}

fn ask_pairing(state: &Rc<AppState>, device_id: &str, name: &str, code: &str) {
    let dialog = adw::AlertDialog::new(
        Some(&format!("Parear com \"{name}\"?")),
        Some(&format!("Confira se o outro aparelho mostra o código {code}.")),
    );
    dialog.add_responses(&[("reject", "Recusar"), ("accept", "Parear")]);
    dialog.set_response_appearance("accept", adw::ResponseAppearance::Suggested);
    let window = state.window.clone();
    let state = state.clone();
    let device_id = device_id.to_owned();
    dialog.connect_response(None, move |_, response| {
        let state = state.clone();
        let device_id = device_id.clone();
        let accepted = response == "accept";
        glib::spawn_future_local(async move {
            let _ = match accepted {
                true => state.client.proxy.accept_pairing(&device_id).await,
                false => state.client.proxy.reject_pairing(&device_id).await,
            };
        });
    });
    dialog.present(Some(&window));
}
