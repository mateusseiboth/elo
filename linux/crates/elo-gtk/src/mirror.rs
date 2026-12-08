//! Tela do celular numa janela: `elo-gtk --mirror <aparelho> <nome> <largura> <altura>`.
//!
//! O `elod` escreve o H.264 na entrada padrão; o `GStreamer` decodifica e o `gtk4paintablesink`
//! desenha. Toques e teclas voltam pela ação `screen.input`.

use std::cell::Cell;
use std::io::Read;
use std::rc::Rc;

use adw::prelude::*;
use gstreamer as gst;
use gstreamer::prelude::*;
use gstreamer_app as gst_app;
use gtk::{gdk, glib};
use serde_json::{Value, json};

use crate::client::Client;

const PIPELINE: &str = "appsrc name=source is-live=true do-timestamp=true format=time \
    caps=video/x-h264,stream-format=byte-stream ! h264parse ! avdec_h264 ! videoconvert ! \
    gtk4paintablesink name=sink sync=false";
const CHUNK: usize = 64 * 1024;

/// Teclas especiais do espelhamento (`{action: "key", key}`).
const SPECIAL_KEYS: [(gdk::Key, &str); 8] = [
    (gdk::Key::BackSpace, "backspace"),
    (gdk::Key::Return, "enter"),
    (gdk::Key::Tab, "tab"),
    (gdk::Key::Escape, "escape"),
    (gdk::Key::Left, "left"),
    (gdk::Key::Right, "right"),
    (gdk::Key::Up, "up"),
    (gdk::Key::Down, "down"),
];

struct Mirror {
    device_id: String,
    picture: gtk::Picture,
    client: Option<Client>,
    drag_start: Cell<(f64, f64)>,
}

impl Mirror {
    fn send(&self, input: Value) {
        let Some(client) = self.client.clone() else {
            return;
        };
        let device_id = self.device_id.clone();
        glib::spawn_future_local(async move {
            let _ = client.invoke(&device_id, "screen.input", input).await;
        });
    }

    /// Ponto do widget → posição relativa (0 a 1) na imagem, descontando as faixas pretas.
    fn normalize(&self, x: f64, y: f64) -> Option<(f64, f64)> {
        let paintable = self.picture.paintable()?;
        let (video_width, video_height) = (f64::from(paintable.intrinsic_width()), f64::from(paintable.intrinsic_height()));
        let (width, height) = (f64::from(self.picture.width()), f64::from(self.picture.height()));
        if video_width <= 0.0 || video_height <= 0.0 {
            return None;
        }
        let scale = (width / video_width).min(height / video_height);
        let (offset_x, offset_y) = ((width - video_width * scale) / 2.0, (height - video_height * scale) / 2.0);
        let (relative_x, relative_y) = ((x - offset_x) / (video_width * scale), (y - offset_y) / (video_height * scale));
        let inside = (0.0..=1.0).contains(&relative_x) && (0.0..=1.0).contains(&relative_y);
        inside.then_some((relative_x, relative_y))
    }

    fn touch(&self, action: &str, x: f64, y: f64) {
        if let Some((x, y)) = self.normalize(x, y) {
            self.send(json!({ "action": action, "x": x, "y": y }));
        }
    }
}

fn build_pipeline() -> Result<(gst::Pipeline, gst_app::AppSrc, gdk::Paintable), String> {
    gst::init().map_err(|error| error.to_string())?;
    let element = gst::parse::launch(PIPELINE).map_err(|error| error.to_string())?;
    let pipeline = gst::glib::object::Cast::downcast::<gst::Pipeline>(element).map_err(|_| "pipeline".to_owned())?;
    let source = pipeline
        .by_name("source")
        .and_then(|element| gst::glib::object::Cast::downcast::<gst_app::AppSrc>(element).ok())
        .ok_or("appsrc")?;
    let sink = pipeline.by_name("sink").ok_or("gtk4paintablesink")?;
    let object = gst::glib::object::ObjectExt::property::<gst::glib::Object>(&sink, "paintable");
    // O GStreamer e o GTK usam versões diferentes dos bindings do glib, mas o objeto em C é o
    // mesmo `GdkPaintable`: a conversão é só de tipo do lado do Rust.
    let paintable: gdk::Paintable = unsafe {
        glib::translate::from_glib_none(
            gst::glib::translate::ToGlibPtr::<*mut gst::glib::gobject_ffi::GObject>::to_glib_none(&object)
                .0
                .cast::<gdk::ffi::GdkPaintable>(),
        )
    };
    Ok((pipeline, source, paintable))
}

/// Lê a entrada padrão numa thread e empurra para o `appsrc`.
fn feed_stdin(source: gst_app::AppSrc) {
    std::thread::spawn(move || {
        let mut stdin = std::io::stdin().lock();
        let mut buffer = vec![0u8; CHUNK];
        while let Ok(read) = stdin.read(&mut buffer) {
            if read == 0 || source.push_buffer(gst::Buffer::from_slice(buffer[..read].to_vec())).is_err() {
                break;
            }
        }
        let _ = source.end_of_stream();
    });
}

fn build_nav_bar(mirror: &Rc<Mirror>) -> gtk::Box {
    let bar = gtk::Box::builder().spacing(28).halign(gtk::Align::Center).margin_top(8).margin_bottom(8).build();
    let buttons = [
        ("go-previous-symbolic", "back", "Voltar"),
        ("go-home-symbolic", "home", "Início"),
        ("view-app-grid-symbolic", "recents", "Recentes"),
    ];
    for (icon, action, tooltip) in buttons {
        let button = gtk::Button::builder().icon_name(icon).tooltip_text(tooltip).css_classes(["circular", "flat"]).build();
        let mirror = mirror.clone();
        button.connect_clicked(move |_| mirror.send(json!({ "action": action })));
        bar.append(&button);
    }
    bar
}

fn connect_input(mirror: &Rc<Mirror>) {
    let drag = gtk::GestureDrag::new();
    let begin = mirror.clone();
    drag.connect_drag_begin(move |_, x, y| {
        begin.drag_start.set((x, y));
        begin.touch("down", x, y);
    });
    let update = mirror.clone();
    drag.connect_drag_update(move |_, dx, dy| {
        let (x, y) = update.drag_start.get();
        update.touch("move", x + dx, y + dy);
    });
    let end = mirror.clone();
    drag.connect_drag_end(move |_, dx, dy| {
        let (x, y) = end.drag_start.get();
        end.touch("up", x + dx, y + dy);
    });
    mirror.picture.add_controller(drag);

    let keys = gtk::EventControllerKey::new();
    let typing = mirror.clone();
    keys.connect_key_pressed(move |_, key, _, _| {
        let special = SPECIAL_KEYS.iter().find(|(candidate, _)| *candidate == key).map(|(_, name)| *name);
        let input = match (special, key.to_unicode()) {
            (Some(name), _) => json!({ "action": "key", "key": name }),
            (None, Some(char)) => json!({ "text": char.to_string() }),
            (None, None) => return glib::Propagation::Proceed,
        };
        typing.send(input);
        glib::Propagation::Stop
    });
    mirror.picture.add_controller(keys);
}

pub fn show(app: &adw::Application, args: Vec<String>) {
    let [device_id, name, width, height] = [0, 1, 2, 3].map(|index| args.get(index).cloned().unwrap_or_default());
    let (pipeline, source, paintable) = match build_pipeline() {
        Ok(parts) => parts,
        Err(error) => {
            eprintln!("espelhamento indisponível: {error}");
            app.quit();
            return;
        }
    };
    let picture = gtk::Picture::builder()
        .paintable(&paintable)
        .content_fit(gtk::ContentFit::Contain)
        .focusable(true)
        .vexpand(true)
        .css_classes(["elo-mirror"])
        .build();
    let view = adw::ToolbarView::new();
    view.add_top_bar(
        &adw::HeaderBar::builder().title_widget(&adw::WindowTitle::new(&name, "Clique e arraste para tocar na tela")).build(),
    );
    view.set_content(Some(&picture));

    let aspect_height = height.parse::<i32>().ok().filter(|value| *value > 0).unwrap_or(1600);
    let aspect_width = width.parse::<i32>().ok().filter(|value| *value > 0).unwrap_or(720);
    let window_height = 860;
    let window = adw::ApplicationWindow::builder()
        .application(app)
        .title(&name)
        .default_height(window_height)
        .default_width(window_height * aspect_width / aspect_height)
        .content(&view)
        .build();

    glib::spawn_future_local(async move {
        let mirror = Rc::new(Mirror {
            device_id,
            picture: picture.clone(),
            client: Client::connect().await.ok(),
            drag_start: Cell::default(),
        });
        view.add_bottom_bar(&build_nav_bar(&mirror));
        connect_input(&mirror);
        picture.grab_focus();
    });

    feed_stdin(source);
    let _ = pipeline.set_state(gst::State::Playing);
    let app = app.clone();
    window.connect_close_request(move |_| {
        let _ = pipeline.set_state(gst::State::Null);
        app.quit();
        glib::Propagation::Proceed
    });
    window.present();
}
