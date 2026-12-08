//! Resposta rápida a uma notificação do celular (o GNOME não tem resposta embutida).

use adw::prelude::*;
use gtk::glib;
use serde_json::json;

use crate::client::Client;
use crate::device_page::PageContext;

fn build_entry() -> gtk::Entry {
    gtk::Entry::builder().placeholder_text("Escreva a resposta").activates_default(true).hexpand(true).build()
}

fn build_dialog(title: &str, entry: &gtk::Entry) -> adw::AlertDialog {
    let dialog = adw::AlertDialog::new(Some(&format!("Responder a {title}")), None);
    dialog.set_extra_child(Some(entry));
    dialog.add_responses(&[("cancel", "Cancelar"), ("send", "Enviar")]);
    dialog.set_response_appearance("send", adw::ResponseAppearance::Suggested);
    dialog.set_default_response(Some("send"));
    dialog
}

async fn send_reply(client: &Client, device_id: &str, reply_id: &str, message: &str) -> Result<(), String> {
    client.invoke(device_id, "notifications.reply", json!({ "replyId": reply_id, "message": message })).await.map(|_| ())
}

/// Dentro da janela principal.
pub fn present_dialog(context: &PageContext, reply_id: &str, title: &str) {
    let entry = build_entry();
    let dialog = build_dialog(title, &entry);
    let window = context.state.window.clone();
    let context = context.clone();
    let reply_id = reply_id.to_owned();
    dialog.connect_response(Some("send"), move |_, _| {
        let context = context.clone();
        let reply_id = reply_id.clone();
        let message = entry.text().to_string();
        glib::spawn_future_local(async move {
            let result = send_reply(&context.state.client, &context.device_id, &reply_id, &message).await;
            let text = result.map_or_else(|error| error, |()| "Resposta enviada".to_owned());
            crate::widgets::show_toast(&context.state.navigation, &text);
        });
    });
    dialog.present(Some(&window));
}

/// `elo-gtk --reply <aparelho> <replyId> <título>`: aberto pelo botão da notificação.
pub fn show(app: &adw::Application, args: Vec<String>) {
    let [device_id, reply_id, title] = [0, 1, 2].map(|index| args.get(index).cloned().unwrap_or_default());
    let entry = build_entry();
    let send = gtk::Button::builder().label("Enviar").css_classes(["pill", "suggested-action"]).halign(gtk::Align::End).build();
    let column = gtk::Box::builder()
        .orientation(gtk::Orientation::Vertical)
        .spacing(14)
        .margin_top(18)
        .margin_bottom(18)
        .margin_start(18)
        .margin_end(18)
        .build();
    column.append(
        &gtk::Label::builder()
            .label(&title)
            .xalign(0.0)
            .css_classes(["title-3"])
            .ellipsize(gtk::pango::EllipsizeMode::End)
            .build(),
    );
    column.append(&entry);
    column.append(&send);
    let view = adw::ToolbarView::new();
    view.add_top_bar(&adw::HeaderBar::builder().title_widget(&adw::WindowTitle::new("Responder", "")).build());
    view.set_content(Some(&column));
    let window = adw::ApplicationWindow::builder().application(app).default_width(440).content(&view).build();
    window.set_default_widget(Some(&send));

    let reply_window = window.clone();
    send.connect_clicked(move |_| {
        let window = reply_window.clone();
        let (device_id, reply_id, message) = (device_id.clone(), reply_id.clone(), entry.text().to_string());
        glib::spawn_future_local(async move {
            if let Ok(client) = Client::connect().await {
                let _ = send_reply(&client, &device_id, &reply_id, &message).await;
            }
            window.close();
        });
    });
    window.present();
}
