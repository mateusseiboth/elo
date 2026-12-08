//! Mensagens (SMS) do aparelho: conversas e balões, com envio.

use std::rc::Rc;

use adw::prelude::*;
use futures_util::StreamExt;
use gtk::glib;
use serde_json::{Value, json};

use crate::device_page::PageContext;
use crate::widgets::show_toast;

/// Tipo 2 no SMS do Android = mensagem enviada.
const SENT_TYPE: i64 = 2;

fn read_address(message: &Value) -> String {
    message["addresses"][0]["address"].as_str().unwrap_or_default().to_owned()
}

fn read_digits(number: &str) -> String {
    let digits: String = number.chars().filter(char::is_ascii_digit).collect();
    digits.chars().rev().take(8).collect()
}

/// Nome do contato pelo número (compara os 8 últimos dígitos).
async fn find_contact_name(context: &PageContext, number: &str) -> String {
    let device = context.state.client.device(&context.device_id).await.unwrap_or_default();
    let wanted = read_digits(number);
    let found = device["status"]["contacts"].as_object().and_then(|contacts| {
        contacts.values().find(|contact| {
            contact["numbers"]
                .as_array()
                .is_some_and(|numbers| numbers.iter().filter_map(Value::as_str).any(|candidate| read_digits(candidate) == wanted))
        })
    });
    found.and_then(|contact| contact["name"].as_str()).filter(|name| !name.is_empty()).unwrap_or(number).to_owned()
}

fn format_time(millis: i64) -> String {
    glib::DateTime::from_unix_local(millis / 1000)
        .and_then(|time| time.format("%d/%m %H:%M"))
        .map_or_default(|text| text.to_string())
}

/// Abre direto uma conversa (a busca do GNOME usa `--open messages --thread N`).
pub fn open_thread(context: &PageContext, thread_id: i64) {
    let context = Rc::new(context.clone());
    glib::spawn_future_local(async move {
        let device = context.state.client.device(&context.device_id).await.unwrap_or_default();
        let conversation = device["status"]["conversations"]
            .as_array()
            .into_iter()
            .flatten()
            .find(|item| item["threadId"] == thread_id)
            .cloned();
        let address = conversation.map_or_default(|item| item["address"].as_str().unwrap_or_default().to_owned());
        let name = find_contact_name(&context, &address).await;
        open_conversation(&context, thread_id, &address, &name);
    });
}

pub fn open(context: &PageContext) {
    let list = gtk::ListBox::builder()
        .css_classes(["boxed-list"])
        .selection_mode(gtk::SelectionMode::None)
        .valign(gtk::Align::Start)
        .build();
    let clamp = adw::Clamp::builder()
        .maximum_size(720)
        .child(&list)
        .margin_top(18)
        .margin_bottom(18)
        .margin_start(12)
        .margin_end(12)
        .build();
    let view = adw::ToolbarView::new();
    view.add_top_bar(&adw::HeaderBar::new());
    view.set_content(Some(&gtk::ScrolledWindow::builder().child(&clamp).vexpand(true).build()));
    context.state.navigation.push(&adw::NavigationPage::new(&view, "Mensagens"));
    list.set_placeholder(Some(
        &gtk::Label::builder().label("Carregando conversas").css_classes(["dim-label"]).margin_top(24).margin_bottom(24).build(),
    ));
    let context = Rc::new(context.clone());
    let list = Rc::new(list);
    glib::spawn_future_local(load_conversations(context, list));
}

async fn load_conversations(context: Rc<PageContext>, list: Rc<gtk::ListBox>) {
    let reply = match context.state.client.invoke(&context.device_id, "sms.conversations", json!({})).await {
        Ok(reply) => reply,
        Err(error) => {
            show_toast(list.as_ref(), &error);
            return;
        }
    };
    list.remove_all();
    for message in reply.as_array().into_iter().flatten() {
        let address = read_address(message);
        let name = find_contact_name(&context, &address).await;
        let row = adw::ActionRow::builder()
            .title(&name)
            .subtitle(message["body"].as_str().unwrap_or_default())
            .subtitle_lines(1)
            .activatable(true)
            .build();
        let avatar = adw::Avatar::new(40, Some(&name), true);
        row.add_prefix(&avatar);
        row.add_suffix(
            &gtk::Label::builder()
                .label(format_time(message["date"].as_i64().unwrap_or(0)))
                .css_classes(["dim-label", "caption"])
                .build(),
        );
        let thread_id = message["thread_id"].as_i64().unwrap_or(0);
        let open_context = context.clone();
        row.connect_activated(move |_| open_conversation(&open_context, thread_id, &address, &name));
        list.append(&row);
    }
}

fn open_conversation(context: &Rc<PageContext>, thread_id: i64, address: &str, name: &str) {
    let bubbles = gtk::Box::builder()
        .orientation(gtk::Orientation::Vertical)
        .spacing(6)
        .margin_top(18)
        .margin_bottom(18)
        .margin_start(12)
        .margin_end(12)
        .build();
    let scroller = gtk::ScrolledWindow::builder()
        .child(&adw::Clamp::builder().maximum_size(720).child(&bubbles).build())
        .vexpand(true)
        .build();
    let entry = gtk::Entry::builder().placeholder_text("Mensagem").hexpand(true).build();
    let send = gtk::Button::builder()
        .icon_name("paper-plane-symbolic")
        .css_classes(["circular", "suggested-action"])
        .tooltip_text("Enviar")
        .build();
    let composer = gtk::Box::builder().spacing(8).margin_top(8).margin_bottom(8).margin_start(12).margin_end(12).build();
    composer.append(&entry);
    composer.append(&send);
    let view = adw::ToolbarView::new();
    let header = adw::HeaderBar::builder().title_widget(&adw::WindowTitle::new(name, address)).build();
    let call = gtk::Button::builder().icon_name("call-start-symbolic").tooltip_text("Ligar pelo celular").build();
    let call_context = context.clone();
    let call_number = address.to_owned();
    call.connect_clicked(move |_| {
        call_context.invoke("telephony.call", json!({ "number": call_number }), Some("Ligando pelo celular"));
    });
    header.pack_end(&call);
    view.add_top_bar(&header);
    view.add_bottom_bar(&composer);
    view.set_content(Some(&scroller));
    context.state.navigation.push(&adw::NavigationPage::new(&view, name));

    let reload = {
        let context = context.clone();
        let bubbles = bubbles.clone();
        let scroller = scroller.clone();
        move || {
            let context = context.clone();
            let bubbles = bubbles.clone();
            let scroller = scroller.clone();
            glib::spawn_future_local(async move { load_messages(&context, thread_id, &bubbles, &scroller).await });
        }
    };
    reload();
    let send_context = context.clone();
    let address = address.to_owned();
    let send_reload = reload.clone();
    let submit = move |entry: &gtk::Entry| {
        let text = entry.text().trim().to_owned();
        if text.is_empty() {
            return;
        }
        entry.set_text("");
        send_context.invoke("sms.send", json!({ "addresses": [address], "text": text }), None);
        let reload = send_reload.clone();
        glib::timeout_add_seconds_local_once(2, reload);
    };
    let entry_submit = submit.clone();
    entry.connect_activate(move |entry| entry_submit(entry));
    send.connect_clicked(move |_| submit(&entry));
    listen_updates(context, thread_id, reload);
}

/// Mensagem nova nesta conversa recarrega os balões.
fn listen_updates(context: &Rc<PageContext>, thread_id: i64, reload: impl Fn() + 'static) {
    let context = context.clone();
    glib::spawn_future_local(async move {
        let Ok(mut notices) = context.state.client.proxy.receive_notice().await else {
            return;
        };
        while let Some(signal) = notices.next().await {
            let Ok(args) = signal.args() else {
                continue;
            };
            let data: Value = serde_json::from_str(&args.data).unwrap_or_default();
            let touches_thread = args.kind == "sms.updated"
                && data["threadIds"].as_array().is_some_and(|ids| ids.iter().any(|id| id == thread_id));
            if touches_thread {
                reload();
            }
        }
    });
}

async fn load_messages(context: &PageContext, thread_id: i64, bubbles: &gtk::Box, scroller: &gtk::ScrolledWindow) {
    let Ok(reply) = context
        .state
        .client
        .invoke(&context.device_id, "sms.conversation", json!({ "threadId": thread_id, "numberToRequest": 100 }))
        .await
    else {
        return;
    };
    while let Some(child) = bubbles.first_child() {
        bubbles.remove(&child);
    }
    reply.as_array().into_iter().flatten().for_each(|message| bubbles.append(&build_bubble(message)));
    let adjustment = scroller.vadjustment();
    glib::idle_add_local_once(move || adjustment.set_value(adjustment.upper()));
}

fn build_bubble(message: &Value) -> gtk::Widget {
    let sent = message["type"].as_i64() == Some(SENT_TYPE);
    let (align, classes) = match sent {
        true => (gtk::Align::End, vec!["elo-bubble", "sent"]),
        false => (gtk::Align::Start, vec!["elo-bubble"]),
    };
    let bubble =
        gtk::Box::builder().orientation(gtk::Orientation::Vertical).spacing(2).halign(align).css_classes(classes).build();
    bubble.append(
        &gtk::Label::builder()
            .label(message["body"].as_str().unwrap_or_default())
            .wrap(true)
            .max_width_chars(48)
            .xalign(0.0)
            .selectable(true)
            .build(),
    );
    bubble.append(
        &gtk::Label::builder()
            .label(format_time(message["date"].as_i64().unwrap_or(0)))
            .xalign(1.0)
            .css_classes(["elo-bubble-time"])
            .build(),
    );
    bubble.upcast()
}
