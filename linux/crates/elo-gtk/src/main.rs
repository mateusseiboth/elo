//! `elo-gtk`: o app GTK. Sem argumentos abre a janela principal; `--reply` abre a resposta
//! rápida de uma notificação; `--mirror` mostra a tela do celular lida da entrada padrão.

mod client;
mod device_page;
mod gallery;
mod messages;
mod mirror;
mod reply;
mod widgets;
mod window;

use adw::prelude::*;
use gtk::gio;

const APP_ID: &str = "br.com.capivapp.connect";

type ModeStrategy = fn(&adw::Application, Vec<String>);

/// O primeiro argumento escolhe a janela.
const MODES: [(&str, ModeStrategy); 2] = [("--reply", reply::show), ("--mirror", mirror::show)];

/// `--device <id>` abre a janela já no aparelho; `--open gallery|messages` abre a seção.
fn read_arg(args: &[String], flag: &str) -> Option<String> {
    let position = args.iter().position(|arg| arg == flag)?;
    args.get(position + 1).cloned()
}

fn load_style() {
    let provider = gtk::CssProvider::new();
    provider.load_from_string(include_str!("style.css"));
    if let Some(display) = gtk::gdk::Display::default() {
        gtk::style_context_add_provider_for_display(&display, &provider, gtk::STYLE_PROVIDER_PRIORITY_APPLICATION);
    }
}

fn main() -> gtk::glib::ExitCode {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let mode = args.first().and_then(|first| MODES.iter().find(|(flag, _)| flag == first)).map(|(_, show)| *show);
    // `ELO_GTK_NON_UNIQUE` abre outra instância sem acordar a janela já aberta (capturas de tela).
    let independent = mode.is_some() || std::env::var_os("ELO_GTK_NON_UNIQUE").is_some();
    let flags = match independent {
        true => gio::ApplicationFlags::NON_UNIQUE,
        false => gio::ApplicationFlags::default(),
    };
    let app = adw::Application::builder().application_id(APP_ID).flags(flags).build();
    app.connect_startup(|_| load_style());
    app.connect_activate(move |app| {
        let rest = args.iter().skip(1).cloned().collect();
        match mode {
            Some(show) => show(app, rest),
            None => window::show(app, read_arg(&args, "--device"), read_arg(&args, "--open"), read_arg(&args, "--thread")),
        }
    });
    app.run_with_args::<&str>(&[])
}
