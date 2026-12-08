use serde_json::json;
use sha2::{Digest, Sha256};

use crate::{Packet, types};

/// Diferença máxima de relógio aceita num pedido de pareamento.
const MAX_CLOCK_SKEW_SECONDS: i64 = 30 * 60;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PairState {
    NotPaired,
    /// Nós pedimos e aguardamos a resposta.
    Requested {
        timestamp: i64,
    },
    /// O outro pediu e aguardamos o usuário.
    RequestedByPeer {
        timestamp: i64,
    },
    Paired,
}

impl PairState {
    /// Timestamp do pareamento em curso, usado no código de verificação.
    pub fn pending_timestamp(self) -> Option<i64> {
        match self {
            PairState::Requested { timestamp } | PairState::RequestedByPeer { timestamp } => Some(timestamp),
            PairState::NotPaired | PairState::Paired => None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PairMessage {
    Request { timestamp: i64 },
    Accept,
    Reject,
}

impl PairMessage {
    pub fn from_packet(packet: &Packet) -> Option<PairMessage> {
        if !packet.is(types::PAIR) {
            return None;
        }
        let wants_pair = packet.body_bool("pair")?;
        let message = match (wants_pair, packet.body_i64("timestamp")) {
            (false, _) => PairMessage::Reject,
            (true, Some(timestamp)) => PairMessage::Request { timestamp },
            (true, None) => PairMessage::Accept,
        };
        Some(message)
    }
}

/// O que o pacote recebido significa para quem está acima (UI, guarda de confiança).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PairOutcome {
    Nothing,
    IncomingRequest,
    /// Estava pareado e o outro pediu de novo: descartar a confiança antiga e perguntar.
    UnpairedAndRequested,
    Paired,
    Rejected,
    Unpaired,
    ClockSkew,
}

/// Transições iguais às do `PairingHandler` do kdeconnect-kde.
pub fn apply_pair_message(state: PairState, message: &PairMessage, now: i64) -> (PairState, PairOutcome) {
    match (state, *message) {
        (PairState::Requested { .. }, PairMessage::Accept | PairMessage::Request { .. }) => {
            (PairState::Paired, PairOutcome::Paired)
        }
        (PairState::Paired, PairMessage::Request { timestamp }) => {
            let (next, outcome) = receive_request(timestamp, now);
            let outcome = match outcome {
                PairOutcome::IncomingRequest => PairOutcome::UnpairedAndRequested,
                PairOutcome::ClockSkew => PairOutcome::Unpaired,
                other => other,
            };
            (next, outcome)
        }
        (PairState::NotPaired, PairMessage::Request { timestamp }) => receive_request(timestamp, now),
        (PairState::Requested { .. } | PairState::RequestedByPeer { .. }, PairMessage::Reject) => {
            (PairState::NotPaired, PairOutcome::Rejected)
        }
        (PairState::Paired, PairMessage::Reject) => (PairState::NotPaired, PairOutcome::Unpaired),
        (PairState::RequestedByPeer { .. }, PairMessage::Request { .. }) | (_, PairMessage::Accept | PairMessage::Reject) => {
            (state, PairOutcome::Nothing)
        }
    }
}

fn receive_request(timestamp: i64, now: i64) -> (PairState, PairOutcome) {
    match is_pair_timestamp_fresh(timestamp, now) {
        true => (PairState::RequestedByPeer { timestamp }, PairOutcome::IncomingRequest),
        false => (PairState::NotPaired, PairOutcome::ClockSkew),
    }
}

pub fn is_pair_timestamp_fresh(timestamp: i64, now: i64) -> bool {
    (now - timestamp).abs() <= MAX_CLOCK_SKEW_SECONDS
}

pub fn build_pair_request(timestamp: i64) -> Packet {
    Packet::new(types::PAIR, json!({ "pair": true, "timestamp": timestamp }))
}

pub fn build_pair_response(accepted: bool) -> Packet {
    Packet::new(types::PAIR, json!({ "pair": accepted }))
}

/// Código de 8 dígitos que os dois aparelhos mostram durante o pareamento.
///
/// As chaves são o SPKI DER. A maior (comparação de bytes sem sinal) vai primeiro, como no
/// kdeconnect-kde e no kdeconnect-android; a especificação diz "ordem alfabética", mas o código
/// das duas implementações oficiais é o que vale.
pub fn verification_key(local_public_key: &[u8], remote_public_key: &[u8], timestamp: i64) -> String {
    let (first, second) = match local_public_key >= remote_public_key {
        true => (local_public_key, remote_public_key),
        false => (remote_public_key, local_public_key),
    };
    let digest = Sha256::new().chain_update(first).chain_update(second).chain_update(timestamp.to_string()).finalize();
    hex::encode_upper(&digest[..4])
}
