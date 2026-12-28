//! An encrypted connection on which both sides can talk at the same time.

use crate::identity::{DeviceId, Identity};
use crate::{Error, Result};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::crypto::{CryptoProvider, ring, verify_tls13_signature};
use rustls::pki_types::{CertificateDer, PrivatePkcs8KeyDer, ServerName, UnixTime};
use rustls::server::danger::{ClientCertVerified, ClientCertVerifier};
use rustls::{ClientConfig, ClientConnection, Connection, DigitallySignedStruct, DistinguishedName, ServerConfig, ServerConnection, SignatureScheme};
use std::io::{ErrorKind, Read, Write};
use std::net::{Shutdown, SocketAddr, TcpStream};
use std::sync::{Arc, Mutex};
use std::time::Duration;

/// Accepts every certificate, but only from someone who holds its key. Who that is, is decided by the caller
/// from the [`DeviceId`]: there is no authority that could vouch for phones at home.
#[derive(Debug)]
struct AnyKey(Arc<CryptoProvider>);

impl AnyKey {
    fn check(&self, message: &[u8], cert: &CertificateDer<'_>, dss: &DigitallySignedStruct) -> std::result::Result<HandshakeSignatureValid, rustls::Error> {
        verify_tls13_signature(message, cert, dss, &self.0.signature_verification_algorithms)
    }
    fn no_tls12() -> std::result::Result<HandshakeSignatureValid, rustls::Error> {
        Err(rustls::Error::General("TLS 1.2 is not used".into()))
    }
}

impl ServerCertVerifier for AnyKey {
    fn verify_server_cert(&self, _: &CertificateDer<'_>, _: &[CertificateDer<'_>], _: &ServerName<'_>, _: &[u8], _: UnixTime) -> std::result::Result<ServerCertVerified, rustls::Error> {
        Ok(ServerCertVerified::assertion())
    }
    fn verify_tls12_signature(&self, _: &[u8], _: &CertificateDer<'_>, _: &DigitallySignedStruct) -> std::result::Result<HandshakeSignatureValid, rustls::Error> {
        Self::no_tls12()
    }
    fn verify_tls13_signature(&self, m: &[u8], c: &CertificateDer<'_>, d: &DigitallySignedStruct) -> std::result::Result<HandshakeSignatureValid, rustls::Error> {
        self.check(m, c, d)
    }
    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.0.signature_verification_algorithms.supported_schemes()
    }
}

impl ClientCertVerifier for AnyKey {
    fn root_hint_subjects(&self) -> &[DistinguishedName] {
        &[]
    }
    fn verify_client_cert(&self, _: &CertificateDer<'_>, _: &[CertificateDer<'_>], _: UnixTime) -> std::result::Result<ClientCertVerified, rustls::Error> {
        Ok(ClientCertVerified::assertion())
    }
    fn verify_tls12_signature(&self, _: &[u8], _: &CertificateDer<'_>, _: &DigitallySignedStruct) -> std::result::Result<HandshakeSignatureValid, rustls::Error> {
        Self::no_tls12()
    }
    fn verify_tls13_signature(&self, m: &[u8], c: &CertificateDer<'_>, d: &DigitallySignedStruct) -> std::result::Result<HandshakeSignatureValid, rustls::Error> {
        self.check(m, c, d)
    }
    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.0.signature_verification_algorithms.supported_schemes()
    }
}

/// The settings for both directions, made once.
#[derive(Clone)]
pub struct Secure {
    client: Arc<ClientConfig>,
    server: Arc<ServerConfig>,
}

impl Secure {
    // `ring` builds for every phone without extra tools. What it lacks is protection against quantum computers.
    #[allow(deprecated)]
    pub fn new(me: &Identity) -> Result<Self> {
        let provider = Arc::new(ring::default_provider());
        let crypto = |e: rustls::Error| Error::Crypto(e.to_string());
        let chain = || vec![CertificateDer::from(me.certificate.clone())];
        let key = || PrivatePkcs8KeyDer::from(me.key.clone()).into();
        let client = ClientConfig::builder_with_provider(provider.clone())
            .with_protocol_versions(&[&rustls::version::TLS13])
            .map_err(crypto)?
            .dangerous()
            .with_custom_certificate_verifier(Arc::new(AnyKey(provider.clone())))
            .with_client_auth_cert(chain(), key())
            .map_err(crypto)?;
        let mut server = ServerConfig::builder_with_provider(provider.clone())
            .with_protocol_versions(&[&rustls::version::TLS13])
            .map_err(crypto)?
            .with_client_cert_verifier(Arc::new(AnyKey(provider)))
            .with_single_cert(chain(), key())
            .map_err(crypto)?;
        // Without tickets every connection proves both keys again.
        server.send_tls13_tickets = 0;
        Ok(Secure { client: Arc::new(client), server: Arc::new(server) })
    }

    pub fn connect(&self, to: SocketAddr, patience: Duration) -> Result<Link> {
        let socket = TcpStream::connect_timeout(&to, patience)?;
        let name = ServerName::try_from("daddyfiles").expect("a valid name");
        let conn = ClientConnection::new(self.client.clone(), name).map_err(|e| Error::Crypto(e.to_string()))?;
        Link::start(conn.into(), socket, patience)
    }

    pub fn accept(&self, socket: TcpStream, patience: Duration) -> Result<Link> {
        let conn = ServerConnection::new(self.server.clone()).map_err(|e| Error::Crypto(e.to_string()))?;
        Link::start(conn.into(), socket, patience)
    }
}

/// One encrypted connection. `send` and `receive` may be used from different threads at the same time.
pub struct Link {
    conn: Mutex<Connection>,
    /// Held from encrypting until the bytes are in the socket, so that records go out in order.
    out: Mutex<Vec<u8>>,
    socket: TcpStream,
    inbox: Mutex<Inbox>,
    pub peer: DeviceId,
    pub address: SocketAddr,
}

struct Inbox {
    raw: Vec<u8>,
    plain: Vec<u8>,
    at: usize,
}

impl Link {
    fn start(mut conn: Connection, socket: TcpStream, patience: Duration) -> Result<Link> {
        socket.set_nodelay(true)?;
        socket.set_read_timeout(Some(patience))?;
        socket.set_write_timeout(Some(patience))?;
        let mut stream = &socket;
        while conn.is_handshaking() {
            conn.complete_io(&mut stream)?;
        }
        while conn.wants_write() {
            conn.write_tls(&mut stream)?;
        }
        let cert = conn.peer_certificates().and_then(|c| c.first()).ok_or_else(|| Error::Crypto("the other side has no certificate".into()))?;
        let peer = DeviceId::of_certificate(cert);
        conn.set_buffer_limit(None);
        socket.set_read_timeout(None)?;
        socket.set_write_timeout(None)?;
        let address = socket.peer_addr()?;
        // Data may have come along with the end of the handshake.
        let mut plain = Vec::new();
        take_plain(&mut conn, &mut plain)?;
        Ok(Link { conn: Mutex::new(conn), out: Mutex::new(Vec::new()), socket, inbox: Mutex::new(Inbox { raw: vec![0; 256 * 1024], plain, at: 0 }), peer, address })
    }

    pub fn local_address(&self) -> Result<SocketAddr> {
        Ok(self.socket.local_addr()?)
    }

    /// Encrypts and sends all parts, one after the other.
    pub fn send(&self, parts: &[&[u8]]) -> Result<()> {
        let mut out = self.out.lock().unwrap();
        out.clear();
        {
            let mut conn = self.conn.lock().unwrap();
            for part in parts {
                conn.writer().write_all(part)?;
            }
            while conn.wants_write() {
                conn.write_tls(&mut *out)?;
            }
        }
        (&self.socket).write_all(&out)?;
        Ok(())
    }

    /// Fills `into` completely, or fails with [`Error::Closed`] when the other side has gone.
    pub fn receive(&self, into: &mut [u8]) -> Result<()> {
        let mut inbox = self.inbox.lock().unwrap();
        let mut filled = 0;
        while filled < into.len() {
            let Inbox { raw, plain, at } = &mut *inbox;
            if *at < plain.len() {
                let n = (plain.len() - *at).min(into.len() - filled);
                into[filled..filled + n].copy_from_slice(&plain[*at..*at + n]);
                *at += n;
                filled += n;
                continue;
            }
            plain.clear();
            *at = 0;
            let got = match (&self.socket).read(raw) {
                Ok(0) => return Err(Error::Closed),
                Ok(n) => n,
                Err(e) if e.kind() == ErrorKind::Interrupted => continue,
                Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => return Err(Error::Silent),
                Err(e) => return Err(e.into()),
            };
            let mut encrypted = &raw[..got];
            let answer = {
                let mut conn = self.conn.lock().unwrap();
                while !encrypted.is_empty() {
                    conn.read_tls(&mut encrypted)?;
                    take_plain(&mut conn, plain)?;
                }
                conn.wants_write()
            };
            if answer {
                self.send(&[])?;
            }
        }
        Ok(())
    }

    /// How long `receive` waits before it says [`Error::Silent`].
    pub fn set_patience(&self, patience: Option<Duration>) -> Result<()> {
        Ok(self.socket.set_read_timeout(patience)?)
    }

    /// Ends every `send` and `receive` that is waiting, in any thread.
    pub fn close(&self) {
        let _ = self.socket.shutdown(Shutdown::Both);
    }
}

fn take_plain(conn: &mut Connection, into: &mut Vec<u8>) -> Result<()> {
    let state = conn.process_new_packets().map_err(|e| Error::Crypto(e.to_string()))?;
    let n = state.plaintext_bytes_to_read();
    if n > 0 {
        let from = into.len();
        into.resize(from + n, 0);
        conn.reader().read_exact(&mut into[from..])?;
    }
    Ok(())
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use std::net::TcpListener;
    use std::thread;

    pub fn pair() -> (Link, Link, DeviceId, DeviceId) {
        let (a, b) = (Identity::create().unwrap(), Identity::create().unwrap());
        let door = TcpListener::bind("127.0.0.1:0").unwrap();
        let to = door.local_addr().unwrap();
        let (sa, sb) = (Secure::new(&a).unwrap(), Secure::new(&b).unwrap());
        let other = thread::spawn(move || sb.accept(door.accept().unwrap().0, Duration::from_secs(5)).unwrap());
        let mine = sa.connect(to, Duration::from_secs(5)).unwrap();
        (mine, other.join().unwrap(), a.id, b.id)
    }

    #[test]
    fn both_sides_know_who_the_other_is() {
        let (a, b, ia, ib) = pair();
        assert_eq!((a.peer, b.peer), (ib, ia));
    }

    #[test]
    fn both_directions_work_at_the_same_time() {
        let (a, b, ..) = pair();
        let data: Vec<u8> = (0..9_000_000u32).map(|i| (i * 7 + (i >> 9)) as u8).collect();
        let talk = |l: &Link| {
            thread::scope(|s| {
                s.spawn(|| data.chunks(700_001).for_each(|c| l.send(&[&c[..c.len() / 3], &c[c.len() / 3..]]).unwrap()));
                let mut got = vec![0; data.len()];
                got.chunks_mut(123_457).for_each(|c| l.receive(c).unwrap());
                assert!(got == data);
            })
        };
        thread::scope(|s| {
            s.spawn(|| talk(&a));
            s.spawn(|| talk(&b));
        });
    }

    #[test]
    fn closing_wakes_the_other_side() {
        let (a, b, ..) = pair();
        let wait = thread::spawn(move || b.receive(&mut [0; 4]));
        a.close();
        assert!(wait.join().unwrap().is_err());
    }

    #[test]
    fn silence_is_noticed() {
        let (a, _b, ..) = pair();
        a.set_patience(Some(Duration::from_millis(60))).unwrap();
        assert!(matches!(a.receive(&mut [0; 4]), Err(Error::Silent)));
    }
}
