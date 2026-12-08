//! Peças de interface usadas em várias telas.

use adw::prelude::*;
use serde_json::Value;

pub fn build_button(label: &str, icon: &str) -> gtk::Button {
    let content = adw::ButtonContent::builder().label(label).icon_name(icon).build();
    gtk::Button::builder().child(&content).valign(gtk::Align::Center).build()
}

pub fn build_icon_button(icon: &str, tooltip: &str) -> gtk::Button {
    gtk::Button::builder().icon_name(icon).tooltip_text(tooltip).valign(gtk::Align::Center).css_classes(["flat"]).build()
}

pub fn find_device_icon(device_type: &str) -> &'static str {
    match device_type {
        "phone" => "phone-symbolic",
        "tablet" => "tablet-symbolic",
        "tv" => "tv-symbolic",
        _ => "computer-symbolic",
    }
}

/// "Conectado · 80%", "Fora de alcance", "Não pareado"...
pub fn describe_device_state(device: &Value) -> String {
    let paired = device["paired"].as_bool().unwrap_or(false);
    let reachable = device["reachable"].as_bool().unwrap_or(false);
    let battery = device["status"]["battery"]["charge"].as_i64().filter(|charge| *charge >= 0);
    let state = match (device["pairState"].as_str().unwrap_or_default(), paired, reachable) {
        ("requested", _, _) => "Aguardando o outro aparelho",
        ("requestedByPeer", _, _) => "Quer parear",
        (_, true, true) => "Conectado",
        (_, true, false) => "Fora de alcance",
        _ => "Não pareado",
    };
    match battery {
        Some(charge) => format!("{state} · {charge}%"),
        None => state.to_owned(),
    }
}

pub fn show_toast(widget: &impl IsA<gtk::Widget>, message: &str) {
    let overlay = widget.ancestor(adw::ToastOverlay::static_type()).and_downcast::<adw::ToastOverlay>();
    if let Some(overlay) = overlay {
        overlay.add_toast(adw::Toast::new(message));
    }
}
