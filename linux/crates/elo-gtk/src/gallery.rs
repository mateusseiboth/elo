//! Galeria do aparelho: grade de miniaturas, álbuns e "abrir neste computador".

use std::cell::{Cell, RefCell};
use std::rc::Rc;

use adw::prelude::*;
use gtk::glib;
use serde_json::{Value, json};

use crate::device_page::PageContext;
use crate::widgets::show_toast;

const PAGE_SIZE: i64 = 60;
const TILE_SIZE: i32 = 176;

struct GalleryState {
    context: PageContext,
    grid: gtk::FlowBox,
    more: gtk::Button,
    album: RefCell<Option<String>>,
    oldest: Cell<Option<i64>>,
    /// Muda quando o álbum muda: miniaturas de uma carga antiga não entram na nova.
    generation: Cell<u32>,
}

pub fn open(context: &PageContext) {
    let grid = gtk::FlowBox::builder()
        .homogeneous(true)
        .halign(gtk::Align::Center)
        .selection_mode(gtk::SelectionMode::None)
        .column_spacing(10)
        .row_spacing(10)
        .min_children_per_line(2)
        .max_children_per_line(10)
        .valign(gtk::Align::Start)
        .build();
    let more =
        gtk::Button::builder().label("Carregar mais").halign(gtk::Align::Center).css_classes(["pill"]).visible(false).build();
    let column = gtk::Box::builder()
        .orientation(gtk::Orientation::Vertical)
        .spacing(18)
        .margin_top(18)
        .margin_bottom(24)
        .margin_start(18)
        .margin_end(18)
        .build();
    column.append(&grid);
    column.append(&more);

    let albums = gtk::DropDown::from_strings(&["Todas"]);
    let header = adw::HeaderBar::new();
    header.pack_end(&albums);
    let view = adw::ToolbarView::new();
    view.add_top_bar(&header);
    view.set_content(Some(&gtk::ScrolledWindow::builder().child(&column).vexpand(true).build()));
    context.state.navigation.push(&adw::NavigationPage::new(&view, "Galeria"));

    let state = Rc::new(GalleryState {
        context: context.clone(),
        grid,
        more: more.clone(),
        album: RefCell::default(),
        oldest: Cell::default(),
        generation: Cell::default(),
    });
    let more_state = state.clone();
    more.connect_clicked(move |_| load_page(&more_state));
    load_albums(&state, &albums);
    load_page(&state);
}

fn load_albums(state: &Rc<GalleryState>, dropdown: &gtk::DropDown) {
    let state = state.clone();
    let dropdown = dropdown.clone();
    glib::spawn_future_local(async move {
        let Ok(reply) = state.context.state.client.invoke(&state.context.device_id, "gallery.albums", json!({})).await else {
            return;
        };
        let names: Vec<String> = reply["albums"]
            .as_array()
            .into_iter()
            .flatten()
            .filter_map(|album| album["name"].as_str().map(str::to_owned))
            .collect();
        let labels: Vec<&str> = std::iter::once("Todas").chain(names.iter().map(String::as_str)).collect();
        dropdown.set_model(Some(&gtk::StringList::new(&labels)));
        let select_state = state.clone();
        dropdown.connect_selected_notify(move |dropdown| {
            let selected = usize::try_from(dropdown.selected()).unwrap_or(0);
            select_state.album.replace(selected.checked_sub(1).and_then(|index| names.get(index).cloned()));
            restart(&select_state);
        });
    });
}

fn restart(state: &Rc<GalleryState>) {
    state.generation.set(state.generation.get() + 1);
    state.oldest.set(None);
    state.grid.remove_all();
    load_page(state);
}

fn load_page(state: &Rc<GalleryState>) {
    let state = state.clone();
    state.more.set_visible(false);
    glib::spawn_future_local(async move {
        let mut args = json!({ "limit": PAGE_SIZE });
        if let Some(album) = state.album.borrow().as_ref() {
            args["album"] = json!(album);
        }
        if let Some(before) = state.oldest.get() {
            args["before"] = json!(before);
        }
        let generation = state.generation.get();
        let reply = match state.context.state.client.invoke(&state.context.device_id, "gallery.items", args).await {
            Ok(reply) => reply,
            Err(error) => {
                show_toast(&state.grid, &error);
                return;
            }
        };
        let items = reply["items"].as_array().cloned().unwrap_or_default();
        state.oldest.set(items.last().and_then(|item| item["takenAt"].as_i64()));
        state.more.set_visible(reply["hasMore"].as_bool().unwrap_or(false));
        let tiles: Vec<(String, gtk::Picture)> = items.iter().map(|item| add_tile(&state, item)).collect();
        for (item_id, picture) in tiles {
            if state.generation.get() != generation {
                return;
            }
            let reply = state
                .context
                .state
                .client
                .invoke(&state.context.device_id, "gallery.thumbnail", json!({ "itemId": item_id, "size": 320 }))
                .await;
            if let Some(path) = reply.ok().and_then(|reply| reply["path"].as_str().map(str::to_owned)) {
                picture.set_filename(Some(&path));
            }
        }
    });
}

fn add_tile(state: &Rc<GalleryState>, item: &Value) -> (String, gtk::Picture) {
    let item_id = item["id"].as_str().unwrap_or_default().to_owned();
    let picture = gtk::Picture::builder()
        .content_fit(gtk::ContentFit::Cover)
        .width_request(TILE_SIZE)
        .height_request(TILE_SIZE)
        .hexpand(false)
        .build();
    // A miniatura pede o próprio tamanho natural; os dois `Clamp` seguram o bloco quadrado.
    let square = adw::Clamp::builder()
        .orientation(gtk::Orientation::Vertical)
        .maximum_size(TILE_SIZE)
        .tightening_threshold(TILE_SIZE)
        .child(&adw::Clamp::builder().maximum_size(TILE_SIZE).tightening_threshold(TILE_SIZE).child(&picture).build())
        .build();
    let overlay = gtk::Overlay::builder().child(&square).css_classes(["elo-tile"]).overflow(gtk::Overflow::Hidden).build();
    if item["mime"].as_str().is_some_and(|mime| mime.starts_with("video/")) {
        let badge = gtk::Image::builder()
            .icon_name("media-playback-start-symbolic")
            .halign(gtk::Align::End)
            .valign(gtk::Align::End)
            .css_classes(["elo-video-badge"])
            .build();
        overlay.add_overlay(&badge);
    }
    let button = gtk::Button::builder()
        .child(&overlay)
        .css_classes(["flat", "elo-tile-button"])
        .halign(gtk::Align::Center)
        .valign(gtk::Align::Start)
        .tooltip_text(item["filename"].as_str().unwrap_or_default())
        .build();
    let open_state = state.clone();
    let open_id = item_id.clone();
    button.connect_clicked(move |button| {
        show_toast(button, "Abrindo");
        open_state.context.invoke("gallery.download", json!({ "itemId": open_id, "open": true }), None);
    });
    state.grid.append(&button);
    (item_id, picture)
}
