//! Protocole ReBoy Remote, version 1. Voir docs/remote-protocol.md.
//!
//! Le téléphone se connecte au PC (Wi-Fi, câble USB ou Bluetooth) puis envoie l'image et le son ;
//! le PC renvoie les « pong » (mesure du délai) et les touches du clavier.
//! Tous les nombres sont en petit-boutiste (little-endian).

use std::io::{self, Read, Write};

pub const MAGIC: &[u8; 4] = b"RBRM";
pub const VERSION: u8 = 1;

/// Port TCP (Wi-Fi, câble USB via partage de connexion ou adb reverse).
pub const TCP_PORT: u16 = 47700;
/// Port UDP de découverte : le téléphone envoie « RBRM? », le PC répond « RBRM! ».
pub const DISCOVERY_PORT: u16 = 47701;
pub const DISCOVERY_ASK: &[u8] = b"RBRM?";
pub const DISCOVERY_ANSWER: &[u8] = b"RBRM!";

/// Service Bluetooth (RFCOMM) annoncé par le PC.
#[allow(dead_code)] // utilisé par le Bluetooth Windows
pub const BT_SERVICE_UUID: &str = "7f3c2a10-5b8e-4d6a-9c1f-2e4b6d8a0c13";

// Téléphone → PC
pub const MSG_SESSION: u8 = 0x01;
pub const MSG_VIDEO: u8 = 0x02;
pub const MSG_AUDIO: u8 = 0x03;
pub const MSG_PING: u8 = 0x04;
pub const MSG_END: u8 = 0x05;
// PC → téléphone
pub const MSG_BUTTONS: u8 = 0x81;
pub const MSG_KEYFRAME: u8 = 0x82;
pub const MSG_PONG: u8 = 0x84;

pub const VIDEO_KEYFRAME: u8 = 0x01;

const MAX_MESSAGE: usize = 8 << 20;

pub struct Message {
    pub kind: u8,
    pub payload: Vec<u8>,
}

pub fn read_message(r: &mut impl Read) -> io::Result<Message> {
    let mut head = [0u8; 5];
    r.read_exact(&mut head)?;
    let len = u32::from_le_bytes([head[1], head[2], head[3], head[4]]) as usize;
    if len > MAX_MESSAGE {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "message trop grand"));
    }
    let mut payload = vec![0u8; len];
    r.read_exact(&mut payload)?;
    Ok(Message { kind: head[0], payload })
}

pub fn write_message(w: &mut impl Write, kind: u8, payload: &[u8]) -> io::Result<()> {
    let mut buf = Vec::with_capacity(5 + payload.len());
    buf.push(kind);
    buf.extend_from_slice(&(payload.len() as u32).to_le_bytes());
    buf.extend_from_slice(payload);
    w.write_all(&buf)?;
    w.flush()
}

/// Accueil : le téléphone envoie « RBRM » + version, le PC répond « RBRM » + version + son nom.
pub fn server_handshake(stream: &mut (impl Read + Write), pc_name: &str) -> io::Result<()> {
    let mut hello = [0u8; 5];
    stream.read_exact(&mut hello)?;
    if &hello[..4] != MAGIC {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "ce n'est pas ReBoy"));
    }
    if hello[4] != VERSION {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            format!("version {} du téléphone, {} attendue : mets ReBoy à jour", hello[4], VERSION),
        ));
    }
    let name = pc_name.as_bytes();
    let name = &name[..name.len().min(255)];
    let mut answer = Vec::with_capacity(6 + name.len());
    answer.extend_from_slice(MAGIC);
    answer.push(VERSION);
    answer.push(name.len() as u8);
    answer.extend_from_slice(name);
    stream.write_all(&answer)?;
    stream.flush()
}

#[derive(Clone, Debug)]
pub struct SessionInfo {
    pub platform: u8,
    pub width: usize,
    pub height: usize,
    pub audio_rate: u32,
    pub audio_channels: u8,
    pub title: String,
}

impl SessionInfo {
    pub fn parse(p: &[u8]) -> Option<SessionInfo> {
        if p.len() < 12 {
            return None;
        }
        let title_len = u16::from_le_bytes([p[10], p[11]]) as usize;
        let title = p.get(12..12 + title_len).map(|t| String::from_utf8_lossy(t).into_owned()).unwrap_or_default();
        let info = SessionInfo {
            platform: p[0],
            width: u16::from_le_bytes([p[1], p[2]]) as usize,
            height: u16::from_le_bytes([p[3], p[4]]) as usize,
            audio_rate: u32::from_le_bytes([p[5], p[6], p[7], p[8]]),
            audio_channels: p[9],
            title,
        };
        (info.width > 0 && info.height > 0 && info.width <= 1024 && info.height <= 1024).then_some(info)
    }

    pub fn platform_name(&self) -> &'static str {
        match self.platform {
            0 => "GBA",
            1 => "GBC",
            2 => "NDS",
            3 => "ReBoy",
            _ => "?",
        }
    }
}

/// Touches (même ordre que EmuButton dans l'appli Android).
pub mod button {
    pub const UP: u16 = 1 << 0;
    pub const DOWN: u16 = 1 << 1;
    pub const LEFT: u16 = 1 << 2;
    pub const RIGHT: u16 = 1 << 3;
    pub const A: u16 = 1 << 4;
    pub const B: u16 = 1 << 5;
    pub const X: u16 = 1 << 6;
    pub const Y: u16 = 1 << 7;
    pub const L: u16 = 1 << 8;
    pub const R: u16 = 1 << 9;
    pub const START: u16 = 1 << 10;
    pub const SELECT: u16 = 1 << 11;
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn message_round_trip() {
        let mut buf = Vec::new();
        write_message(&mut buf, MSG_PING, &[1, 2, 3]).unwrap();
        let m = read_message(&mut buf.as_slice()).unwrap();
        assert_eq!(m.kind, MSG_PING);
        assert_eq!(m.payload, vec![1, 2, 3]);
    }

    #[test]
    fn session_parse() {
        let mut p = vec![2u8];
        p.extend_from_slice(&256u16.to_le_bytes());
        p.extend_from_slice(&192u16.to_le_bytes());
        p.extend_from_slice(&48000u32.to_le_bytes());
        p.push(2);
        p.extend_from_slice(&(5u16).to_le_bytes());
        p.extend_from_slice(b"Zelda");
        let s = SessionInfo::parse(&p).unwrap();
        assert_eq!((s.width, s.height, s.audio_rate, s.audio_channels), (256, 192, 48000, 2));
        assert_eq!(s.title, "Zelda");
        assert_eq!(s.platform_name(), "NDS");
    }
}
