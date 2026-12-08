use elo_protocol::{PairMessage, build_pair_request, build_pair_response, is_pair_timestamp_fresh, verification_key};
use serde_json::Value;

#[test]
fn verification_key_matches_the_shared_vector() {
    let path = concat!(env!("CARGO_MANIFEST_DIR"), "/../../../protocol/fixtures/pairing-verification-vector.json");
    let vector: Value = serde_json::from_str(&std::fs::read_to_string(path).unwrap()).unwrap();
    let local = hex::decode(vector["localPublicKeyHex"].as_str().unwrap()).unwrap();
    let remote = hex::decode(vector["remotePublicKeyHex"].as_str().unwrap()).unwrap();
    let timestamp = vector["timestamp"].as_i64().unwrap();

    let key = verification_key(&local, &remote, timestamp);

    assert_eq!(key, vector["expectedKey"].as_str().unwrap());
}

#[test]
fn verification_key_is_the_same_on_both_sides() {
    assert_eq!(verification_key(b"abc", b"abd", 10), verification_key(b"abd", b"abc", 10));
}

#[test]
fn pair_timestamp_tolerates_thirty_minutes() {
    let now = 1_765_190_400;

    assert!(is_pair_timestamp_fresh(now - 1800, now));
    assert!(is_pair_timestamp_fresh(now + 1800, now));
    assert!(!is_pair_timestamp_fresh(now - 1801, now));
    assert!(!is_pair_timestamp_fresh(now + 1801, now));
}

#[test]
fn pair_request_carries_the_timestamp() {
    let packet = build_pair_request(1_765_190_400);

    assert_eq!(packet.kind, "kdeconnect.pair");
    assert_eq!(packet.body_bool("pair"), Some(true));
    assert_eq!(packet.body_i64("timestamp"), Some(1_765_190_400));
}

#[test]
fn pair_response_has_no_timestamp() {
    let packet = build_pair_response(false);

    assert_eq!(packet.body_bool("pair"), Some(false));
    assert_eq!(packet.body_i64("timestamp"), None);
}

#[test]
fn pair_message_tells_request_from_accept_and_reject() {
    assert_eq!(PairMessage::from_packet(&build_pair_request(5)), Some(PairMessage::Request { timestamp: 5 }));
    assert_eq!(PairMessage::from_packet(&build_pair_response(true)), Some(PairMessage::Accept));
    assert_eq!(PairMessage::from_packet(&build_pair_response(false)), Some(PairMessage::Reject));
}

mod state_machine {
    use elo_protocol::{PairMessage, PairOutcome, PairState, apply_pair_message};

    const NOW: i64 = 1_765_190_400;

    fn apply(state: PairState, message: PairMessage) -> (PairState, PairOutcome) {
        apply_pair_message(state, &message, NOW)
    }

    #[test]
    fn fresh_request_becomes_an_incoming_request() {
        let result = apply(PairState::NotPaired, PairMessage::Request { timestamp: NOW });

        assert_eq!(result, (PairState::RequestedByPeer { timestamp: NOW }, PairOutcome::IncomingRequest));
    }

    #[test]
    fn stale_request_is_refused_for_clock_skew() {
        let result = apply(PairState::NotPaired, PairMessage::Request { timestamp: NOW - 3600 });

        assert_eq!(result, (PairState::NotPaired, PairOutcome::ClockSkew));
    }

    #[test]
    fn accept_after_our_request_pairs() {
        let requested = PairState::Requested { timestamp: NOW };

        assert_eq!(apply(requested, PairMessage::Accept), (PairState::Paired, PairOutcome::Paired));
    }

    #[test]
    fn crossed_requests_pair_both_sides() {
        let requested = PairState::Requested { timestamp: NOW };

        assert_eq!(apply(requested, PairMessage::Request { timestamp: NOW }), (PairState::Paired, PairOutcome::Paired));
    }

    #[test]
    fn accept_without_our_request_is_ignored() {
        assert_eq!(apply(PairState::NotPaired, PairMessage::Accept), (PairState::NotPaired, PairOutcome::Nothing));
        assert_eq!(apply(PairState::Paired, PairMessage::Accept), (PairState::Paired, PairOutcome::Nothing));
    }

    #[test]
    fn repeated_request_from_peer_changes_nothing() {
        let waiting = PairState::RequestedByPeer { timestamp: NOW };

        assert_eq!(apply(waiting, PairMessage::Request { timestamp: NOW }), (waiting, PairOutcome::Nothing));
    }

    #[test]
    fn request_from_a_paired_peer_restarts_pairing() {
        let result = apply(PairState::Paired, PairMessage::Request { timestamp: NOW });

        assert_eq!(result, (PairState::RequestedByPeer { timestamp: NOW }, PairOutcome::UnpairedAndRequested));
    }

    #[test]
    fn reject_ends_a_pending_pairing() {
        let ours = apply(PairState::Requested { timestamp: NOW }, PairMessage::Reject);
        let theirs = apply(PairState::RequestedByPeer { timestamp: NOW }, PairMessage::Reject);

        assert_eq!(ours, (PairState::NotPaired, PairOutcome::Rejected));
        assert_eq!(theirs, (PairState::NotPaired, PairOutcome::Rejected));
    }

    #[test]
    fn reject_from_a_paired_peer_unpairs() {
        assert_eq!(apply(PairState::Paired, PairMessage::Reject), (PairState::NotPaired, PairOutcome::Unpaired));
    }

    #[test]
    fn reject_when_not_paired_changes_nothing() {
        assert_eq!(apply(PairState::NotPaired, PairMessage::Reject), (PairState::NotPaired, PairOutcome::Nothing));
    }

    #[test]
    fn pending_timestamp_is_exposed_for_the_verification_key() {
        assert_eq!(PairState::Requested { timestamp: 7 }.pending_timestamp(), Some(7));
        assert_eq!(PairState::RequestedByPeer { timestamp: 8 }.pending_timestamp(), Some(8));
        assert_eq!(PairState::Paired.pending_timestamp(), None);
    }
}
