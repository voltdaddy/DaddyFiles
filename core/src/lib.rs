//! Moves files between devices without losing a byte. See `docs/DESIGN.md`.

pub mod board;
pub mod cable;
pub mod discover;
pub mod files;
pub mod identity;
pub mod link;
pub mod node;
mod receive;
pub mod send;
pub mod store;
pub mod wire;

pub use board::{State, Transfer, View};
pub use files::Pick;
pub use identity::{DeviceId, Peer};
pub use node::{Config, Node};
pub use send::Target;

pub type Result<T> = std::result::Result<T, Error>;

#[derive(Debug, thiserror::Error)]
pub enum Error {
    #[error("{0}")]
    Io(#[from] std::io::Error),
    #[error("the connection was closed")]
    Closed,
    #[error("the other device does not answer")]
    Silent,
    #[error("encryption: {0}")]
    Crypto(String),
    #[error("the other device sent something unexpected: {0}")]
    Protocol(String),
}
