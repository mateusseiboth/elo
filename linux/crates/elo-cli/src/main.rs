//! `elo`: linha de comando do Elo, para scripts e para o "Enviar para o celular" do Nautilus.
//!
//! ```text
//! elo devices                 lista os aparelhos
//! elo send <arquivo>...       envia arquivos
//! elo url <endereço>          abre um link no aparelho
//! elo text <texto>            manda texto (vai para a área de transferência dele)
//! elo clipboard               manda o que está copiado aqui
//! elo ring                    faz o aparelho tocar
//! elo ping [mensagem]         chama a atenção no aparelho
//! elo handoff <link>          sugere continuar o link no aparelho
//! elo invoke <ação> [json]    chama qualquer ação do daemon
//! ```
//! `--device <id ou nome>` escolhe o aparelho; sem ele, vale o único pareado e conectado.

use std::process::ExitCode;

use serde_json::{Value, json};

const USAGE: &str = "Uso: elo devices | send <arquivos> | url <link> | text <texto> | clipboard | ring | ping | handoff <link> | invoke <ação> [json]";

/// O zbus 6 não tem mais API bloqueante: cada chamada roda no `block_on` dele.
struct Daemon {
    proxy: zbus::Proxy<'static>,
}

impl Daemon {
    fn connect() -> zbus::Result<Daemon> {
        zbus::block_on(async {
            let bus = zbus::Connection::session().await?;
            let proxy = zbus::Proxy::new(
                &bus,
                "br.com.capivapp.connect.Daemon",
                "/br/com/capivapp/connect/Daemon",
                "br.com.capivapp.connect.Daemon",
            )
            .await?;
            Ok(Daemon { proxy })
        })
    }

    fn devices(&self) -> Vec<Value> {
        let text: String = zbus::block_on(self.proxy.call("ListDevices", &())).unwrap_or_default();
        serde_json::from_str(&text).unwrap_or_default()
    }

    fn invoke(&self, device_id: &str, action: &str, args: &Value) -> Result<Value, String> {
        let reply: Result<String, zbus::Error> =
            zbus::block_on(self.proxy.call("Invoke", &(device_id, action, args.to_string())));
        reply.map(|text| serde_json::from_str(&text).unwrap_or(Value::Null)).map_err(|error| match error {
            zbus::Error::MethodError(_, Some(message), _) => message,
            other => other.to_string(),
        })
    }
}

fn is_ready(device: &Value) -> bool {
    device["paired"] == true && device["reachable"] == true
}

fn is_named(device: &Value, wanted: &str) -> bool {
    device["id"] == wanted || device["name"].as_str().is_some_and(|name| name.eq_ignore_ascii_case(wanted))
}

/// Aparelho pelo id ou nome; sem filtro, o único pareado e conectado.
fn find_device(devices: &[Value], wanted: Option<&str>) -> Result<String, String> {
    let matches: Vec<&Value> = devices
        .iter()
        .filter(|device| is_ready(device))
        .filter(|device| wanted.is_none_or(|wanted| is_named(device, wanted)))
        .collect();
    match matches.as_slice() {
        [device] => Ok(device["id"].as_str().unwrap_or_default().to_owned()),
        [] => Err("Nenhum aparelho pareado e conectado.".into()),
        _ => Err("Mais de um aparelho conectado. Escolha com --device.".into()),
    }
}

fn describe_state(device: &Value) -> &'static str {
    match (device["paired"].as_bool(), device["reachable"].as_bool()) {
        (Some(true), Some(true)) => "conectado",
        (Some(true), _) => "fora de alcance",
        _ => "não pareado",
    }
}

fn list_devices(daemon: &Daemon) {
    for device in daemon.devices() {
        println!(
            "{}  {}  ({})",
            device["id"].as_str().unwrap_or_default(),
            device["name"].as_str().unwrap_or_default(),
            describe_state(&device)
        );
    }
}

fn build_paths(args: &[String]) -> Value {
    let paths: Vec<String> =
        args.iter().filter_map(|path| std::fs::canonicalize(path).ok()).map(|path| path.display().to_string()).collect();
    json!({ "paths": paths })
}

type CommandBuilder = fn(&[String]) -> (&'static str, Value);

/// Subcomando → ação do daemon e argumentos.
const COMMANDS: [(&str, CommandBuilder); 7] = [
    ("send", |args| ("share.files", build_paths(args))),
    ("url", |args| ("share.url", json!({ "url": args.join(" ") }))),
    ("text", |args| ("share.text", json!({ "text": args.join(" ") }))),
    ("clipboard", |_| ("clipboard.send", json!({}))),
    ("ring", |_| ("findmyphone.ring", json!({}))),
    ("ping", |args| ("ping.send", json!({ "message": args.join(" ") }))),
    ("handoff", |args| ("handoff.send", json!({ "url": args.join(" "), "title": args.join(" ") }))),
];

/// Separa `--device <valor>` do resto dos argumentos.
fn split_device_flag(args: Vec<String>) -> (Option<String>, Vec<String>) {
    let Some(position) = args.iter().position(|arg| arg == "--device") else {
        return (None, args);
    };
    let wanted = args.get(position + 1).cloned();
    let rest = args
        .into_iter()
        .enumerate()
        .filter(|(index, _)| *index != position && *index != position + 1)
        .map(|(_, arg)| arg)
        .collect();
    (wanted, rest)
}

fn resolve_action(command: &str, args: &[String]) -> Result<(String, Value), String> {
    if command == "invoke" {
        let action = args.first().ok_or("Diga a ação, por exemplo share.url.")?;
        let payload = args.get(1).and_then(|text| serde_json::from_str(text).ok()).unwrap_or_else(|| json!({}));
        return Ok((action.clone(), payload));
    }
    let (_, build) =
        COMMANDS.iter().find(|(name, _)| *name == command).ok_or_else(|| format!("Comando desconhecido: {command}"))?;
    let (action, payload) = build(args);
    Ok((action.to_owned(), payload))
}

fn run(args: Vec<String>) -> Result<(), String> {
    let daemon =
        Daemon::connect().map_err(|_| "O CapivaConnect não está rodando. Inicie com: systemctl --user start elod".to_owned())?;
    let (wanted, rest) = split_device_flag(args);
    let Some((command, command_args)) = rest.split_first() else {
        return Err(USAGE.into());
    };
    if command == "devices" {
        list_devices(&daemon);
        return Ok(());
    }
    let device_id = find_device(&daemon.devices(), wanted.as_deref())?;
    let (action, payload) = resolve_action(command, command_args)?;
    println!("{}", daemon.invoke(&device_id, &action, &payload)?);
    Ok(())
}

fn main() -> ExitCode {
    match run(std::env::args().skip(1).collect()) {
        Ok(()) => ExitCode::SUCCESS,
        Err(message) => {
            eprintln!("{message}");
            ExitCode::FAILURE
        }
    }
}
