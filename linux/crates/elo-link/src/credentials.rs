use std::path::Path;

use rcgen::{CertificateParams, DistinguishedName, DnType, KeyPair, PKCS_ECDSA_P256_SHA256};
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer};
use time::{Duration, OffsetDateTime};

use crate::LinkError;

const CERTIFICATE_FILE: &str = "certificate.der";
const PRIVATE_KEY_FILE: &str = "private_key.der";

/// Certificado autoassinado do aparelho: `CN=<deviceId>, O=KDE, OU=KDE Connect`, EC P-256.
#[derive(Clone)]
pub struct Credentials {
    pub certificate: CertificateDer<'static>,
    private_key: Vec<u8>,
}

impl std::fmt::Debug for Credentials {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter.debug_struct("Credentials").field("certificate", &self.certificate.len()).finish_non_exhaustive()
    }
}

impl Credentials {
    pub fn generate(device_id: &str) -> Result<Credentials, LinkError> {
        let key_pair = KeyPair::generate_for(&PKCS_ECDSA_P256_SHA256)?;
        let certificate = build_params(device_id).self_signed(&key_pair)?;
        Ok(Credentials { certificate: certificate.der().clone(), private_key: key_pair.serialize_der() })
    }

    /// Lê de `dir`; gera e grava (modo 0600) se faltar ou se o CN não for o `device_id`.
    pub fn load_or_create(dir: &Path, device_id: &str) -> Result<Credentials, LinkError> {
        let stored =
            read_stored(dir).filter(|credentials| read_common_name(&credentials.certificate).as_deref() == Some(device_id));
        let Some(credentials) = stored else {
            let credentials = Credentials::generate(device_id)?;
            credentials.save(dir)?;
            return Ok(credentials);
        };
        Ok(credentials)
    }

    pub fn private_key(&self) -> PrivateKeyDer<'static> {
        PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(self.private_key.clone()))
    }

    /// SPKI DER, usado no código de verificação do pareamento.
    ///
    /// # Panics
    /// Nunca: o certificado foi gerado ou validado por este mesmo módulo.
    pub fn public_key(&self) -> Vec<u8> {
        read_public_key(&self.certificate).expect("o próprio certificado sempre é legível")
    }

    fn save(&self, dir: &Path) -> Result<(), LinkError> {
        std::fs::create_dir_all(dir)?;
        write_private(&dir.join(CERTIFICATE_FILE), &self.certificate)?;
        write_private(&dir.join(PRIVATE_KEY_FILE), &self.private_key)?;
        Ok(())
    }
}

fn build_params(device_id: &str) -> CertificateParams {
    let mut params = CertificateParams::default();
    let mut name = DistinguishedName::new();
    name.push(DnType::CommonName, device_id);
    name.push(DnType::OrganizationName, "KDE");
    name.push(DnType::OrganizationalUnitName, "KDE Connect");
    params.distinguished_name = name;
    let now = OffsetDateTime::now_utc();
    params.not_before = now - Duration::days(365);
    params.not_after = now + Duration::days(3650);
    params
}

fn read_stored(dir: &Path) -> Option<Credentials> {
    let certificate = std::fs::read(dir.join(CERTIFICATE_FILE)).ok()?;
    let private_key = std::fs::read(dir.join(PRIVATE_KEY_FILE)).ok()?;
    Some(Credentials { certificate: CertificateDer::from(certificate), private_key })
}

fn write_private(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    use std::io::Write;
    use std::os::unix::fs::OpenOptionsExt;
    let mut file = std::fs::OpenOptions::new().write(true).create(true).truncate(true).mode(0o600).open(path)?;
    file.write_all(bytes)
}

pub fn read_public_key(certificate: &[u8]) -> Option<Vec<u8>> {
    let (_, parsed) = x509_parser::parse_x509_certificate(certificate).ok()?;
    Some(parsed.public_key().raw.to_vec())
}

pub fn read_common_name(certificate: &[u8]) -> Option<String> {
    let (_, parsed) = x509_parser::parse_x509_certificate(certificate).ok()?;
    let common_name = parsed.subject().iter_common_name().next()?;
    common_name.as_str().ok().map(str::to_owned)
}
