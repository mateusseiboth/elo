//! Tipos de pacote. A base é do KDE Connect; `ELO_*` são as extensões descritas em
//! `protocol/README.md`.

pub const IDENTITY: &str = "kdeconnect.identity";
pub const PAIR: &str = "kdeconnect.pair";

pub const PING: &str = "kdeconnect.ping";
pub const BATTERY: &str = "kdeconnect.battery";
pub const BATTERY_REQUEST: &str = "kdeconnect.battery.request";
pub const CLIPBOARD: &str = "kdeconnect.clipboard";
pub const CLIPBOARD_CONNECT: &str = "kdeconnect.clipboard.connect";
pub const CONNECTIVITY_REPORT: &str = "kdeconnect.connectivity_report";
pub const FIND_MY_PHONE: &str = "kdeconnect.findmyphone.request";
pub const LOCK: &str = "kdeconnect.lock";
pub const LOCK_REQUEST: &str = "kdeconnect.lock.request";
pub const MOUSEPAD_REQUEST: &str = "kdeconnect.mousepad.request";
pub const MOUSEPAD_ECHO: &str = "kdeconnect.mousepad.echo";
pub const MOUSEPAD_KEYBOARD_STATE: &str = "kdeconnect.mousepad.keyboardstate";
pub const MPRIS: &str = "kdeconnect.mpris";
pub const MPRIS_REQUEST: &str = "kdeconnect.mpris.request";
pub const NOTIFICATION: &str = "kdeconnect.notification";
pub const NOTIFICATION_ACTION: &str = "kdeconnect.notification.action";
pub const NOTIFICATION_REPLY: &str = "kdeconnect.notification.reply";
pub const NOTIFICATION_REQUEST: &str = "kdeconnect.notification.request";
pub const RUN_COMMAND: &str = "kdeconnect.runcommand";
pub const RUN_COMMAND_REQUEST: &str = "kdeconnect.runcommand.request";
pub const SFTP: &str = "kdeconnect.sftp";
pub const SFTP_REQUEST: &str = "kdeconnect.sftp.request";
pub const SHARE_REQUEST: &str = "kdeconnect.share.request";
pub const SHARE_REQUEST_UPDATE: &str = "kdeconnect.share.request.update";
pub const SMS_MESSAGES: &str = "kdeconnect.sms.messages";
pub const SMS_REQUEST: &str = "kdeconnect.sms.request";
pub const SMS_REQUEST_CONVERSATIONS: &str = "kdeconnect.sms.request_conversations";
pub const SMS_REQUEST_CONVERSATION: &str = "kdeconnect.sms.request_conversation";
pub const SMS_REQUEST_ATTACHMENT: &str = "kdeconnect.sms.request_attachment";
pub const SMS_ATTACHMENT_FILE: &str = "kdeconnect.sms.attachment_file";
pub const SYSTEM_VOLUME: &str = "kdeconnect.systemvolume";
pub const SYSTEM_VOLUME_REQUEST: &str = "kdeconnect.systemvolume.request";
pub const TELEPHONY: &str = "kdeconnect.telephony";
pub const TELEPHONY_REQUEST_MUTE: &str = "kdeconnect.telephony.request_mute";

pub const ELO_GALLERY_REQUEST: &str = "kdeconnect.elo.gallery.request";
pub const ELO_GALLERY_ALBUMS: &str = "kdeconnect.elo.gallery.albums";
pub const ELO_GALLERY_ITEMS: &str = "kdeconnect.elo.gallery.items";
pub const ELO_GALLERY_THUMBNAIL: &str = "kdeconnect.elo.gallery.thumbnail";
pub const ELO_GALLERY_FILE: &str = "kdeconnect.elo.gallery.file";
pub const ELO_GALLERY_CHANGED: &str = "kdeconnect.elo.gallery.changed";
pub const ELO_HANDOFF: &str = "kdeconnect.elo.handoff";
pub const ELO_CAMERA: &str = "kdeconnect.elo.camera";
pub const ELO_CAMERA_REQUEST: &str = "kdeconnect.elo.camera.request";
pub const ELO_SCREEN: &str = "kdeconnect.elo.screen";
pub const ELO_SCREEN_REQUEST: &str = "kdeconnect.elo.screen.request";
pub const ELO_SCREEN_INPUT: &str = "kdeconnect.elo.screen.input";
pub const ELO_TELEPHONY_ACTION: &str = "kdeconnect.elo.telephony.action";
pub const ELO_CLIPBOARD_FILE: &str = "kdeconnect.elo.clipboard.file";

pub const CONTACTS_REQUEST_ALL: &str = "kdeconnect.contacts.request_all_uids_timestamps";
pub const CONTACTS_REQUEST_VCARDS: &str = "kdeconnect.contacts.request_vcards_by_uid";
pub const CONTACTS_RESPONSE_UIDS: &str = "kdeconnect.contacts.response_uids_timestamps";
pub const CONTACTS_RESPONSE_VCARDS: &str = "kdeconnect.contacts.response_vcards";
