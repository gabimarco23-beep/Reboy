//! Bluetooth : le PC annonce un service RFCOMM ; le téléphone (jumelé au PC) s'y connecte.
//!
//! Sous Windows, une socket Bluetooth est une socket Winsock ordinaire : une fois acceptée, on
//! l'enveloppe dans un `TcpStream` pour réutiliser exactement le même code que le Wi-Fi.

#[allow(unused_imports)]
use crate::server::{Shared, Transport};
use std::sync::Arc;

pub fn start(shared: Arc<Shared>) {
    let result = imp::start(shared.clone());
    shared.status.lock().unwrap().bluetooth = Some(result);
}

#[cfg(windows)]
mod imp {
    use super::*;
    use crate::protocol::BT_SERVICE_UUID;
    use std::mem::{size_of, zeroed};
    use std::net::TcpStream;
    use std::os::windows::io::FromRawSocket;
    use windows_sys::core::GUID;
    use windows_sys::Win32::Devices::Bluetooth::{AF_BTH, BTHPROTO_RFCOMM, NS_BTH, SOCKADDR_BTH};
    use windows_sys::Win32::Networking::WinSock::{
        accept, bind, getsockname, listen, socket, WSAGetLastError, WSASetServiceW, WSAStartup, CSADDR_INFO,
        INVALID_SOCKET, RNRSERVICE_REGISTER, SOCKADDR, SOCKET_ADDRESS, SOCK_STREAM, WSADATA, WSAQUERYSETW,
    };

    const BT_PORT_ANY: u32 = 0xFFFF_FFFF;

    fn guid(uuid: &str) -> GUID {
        let hex: String = uuid.chars().filter(|c| c.is_ascii_hexdigit()).collect();
        let v = u128::from_str_radix(&hex, 16).unwrap_or(0);
        GUID::from_u128(v)
    }

    pub fn start(shared: Arc<Shared>) -> Result<(), String> {
        unsafe {
            let mut data: WSADATA = zeroed();
            WSAStartup(0x0202, &mut data);
            let s = socket(AF_BTH as i32, SOCK_STREAM as i32, BTHPROTO_RFCOMM as i32);
            if s == INVALID_SOCKET {
                return Err(format!("pas de Bluetooth sur ce PC (erreur {})", WSAGetLastError()));
            }
            let mut addr: SOCKADDR_BTH = zeroed();
            addr.addressFamily = AF_BTH;
            addr.port = BT_PORT_ANY;
            let len = size_of::<SOCKADDR_BTH>() as i32;
            if bind(s, &addr as *const _ as *const SOCKADDR, len) != 0 {
                return Err(format!("Bluetooth indisponible (bind {})", WSAGetLastError()));
            }
            if listen(s, 2) != 0 {
                return Err(format!("Bluetooth indisponible (listen {})", WSAGetLastError()));
            }
            let mut name_len = len;
            getsockname(s, &mut addr as *mut _ as *mut SOCKADDR, &mut name_len);

            // Annonce du service (SDP) pour que le téléphone le trouve par son UUID.
            // Les structures doivent rester en mémoire pendant tout l'enregistrement : on les « fuit » exprès.
            let addr_box = Box::leak(Box::new(addr));
            let csa = Box::leak(Box::new(CSADDR_INFO {
                LocalAddr: SOCKET_ADDRESS { lpSockaddr: addr_box as *mut _ as *mut SOCKADDR, iSockaddrLength: len },
                RemoteAddr: SOCKET_ADDRESS { lpSockaddr: std::ptr::null_mut(), iSockaddrLength: 0 },
                iSocketType: SOCK_STREAM as i32,
                iProtocol: BTHPROTO_RFCOMM as i32,
            }));
            let class_id = Box::leak(Box::new(guid(BT_SERVICE_UUID)));
            let name: &'static mut [u16] = Box::leak("ReBoy Remote\0".encode_utf16().collect::<Vec<_>>().into_boxed_slice());
            let mut qs: WSAQUERYSETW = zeroed();
            qs.dwSize = size_of::<WSAQUERYSETW>() as u32;
            qs.lpszServiceInstanceName = name.as_mut_ptr();
            qs.lpServiceClassId = class_id;
            qs.dwNameSpace = NS_BTH;
            qs.dwNumberOfCsAddrs = 1;
            qs.lpcsaBuffer = csa;
            if WSASetServiceW(&qs, RNRSERVICE_REGISTER, 0) != 0 {
                return Err(format!("impossible d'annoncer le service Bluetooth (erreur {})", WSAGetLastError()));
            }

            let listener = s as usize;
            std::thread::Builder::new()
                .name("reboy-bluetooth".into())
                .spawn(move || loop {
                    let mut peer: SOCKADDR_BTH = zeroed();
                    let mut plen = size_of::<SOCKADDR_BTH>() as i32;
                    let c = accept(listener as _, &mut peer as *mut _ as *mut SOCKADDR, &mut plen);
                    if c == INVALID_SOCKET {
                        std::thread::sleep(std::time::Duration::from_millis(500));
                        continue;
                    }
                    let stream = TcpStream::from_raw_socket(c as u64);
                    let a = peer.btAddr;
                    let label = format!(
                        "{:02X}:{:02X}:{:02X}:{:02X}:{:02X}:{:02X}",
                        (a >> 40) & 0xff, (a >> 32) & 0xff, (a >> 24) & 0xff, (a >> 16) & 0xff, (a >> 8) & 0xff, a & 0xff
                    );
                    shared.accept(stream, Transport::Bluetooth, label);
                })
                .map_err(|e| e.to_string())?;
            Ok(())
        }
    }
}

#[cfg(not(windows))]
mod imp {
    use super::*;

    pub fn start(_shared: Arc<Shared>) -> Result<(), String> {
        Err("Windows uniquement pour l'instant (sinon Wi-Fi ou câble)".into())
    }
}
