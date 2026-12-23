//! Bluetooth, pour recevoir la diffusion du téléphone (cast.rs) : le PC annonce un service RFCOMM, le
//! téléphone jumelé s'y connecte. Une socket Bluetooth de Windows est une socket Winsock ordinaire : une
//! fois acceptée, elle devient un `TcpStream` et le reste du code est le même que pour le Wi-Fi.

use std::mem::{size_of, zeroed};
use std::net::TcpStream;
use std::os::windows::io::FromRawSocket;
use std::sync::{Mutex, Once};
use windows_sys::core::GUID;
use windows_sys::Win32::Devices::Bluetooth::{AF_BTH, BTHPROTO_RFCOMM, NS_BTH, SOCKADDR_BTH};
use windows_sys::Win32::Networking::WinSock::{
    accept, bind, getsockname, listen as listen_on, socket, WSAGetLastError, WSASetServiceW, WSAStartup, CSADDR_INFO, INVALID_SOCKET,
    RNRSERVICE_REGISTER, SOCKADDR, SOCKET_ADDRESS, SOCK_STREAM, WSADATA, WSAQUERYSETW,
};

const SERVICE: &str = "7f3c2a10-5b8e-4d6a-9c1f-2e4b6d8a0c13";
type Handler = Box<dyn Fn(TcpStream) + Send>;
/// Qui reçoit les connexions en ce moment. Le service, lui, reste annoncé jusqu'à la fermeture de ReBoy.
static HANDLER: Mutex<Option<Handler>> = Mutex::new(None);
static STARTED: Once = Once::new();

pub fn listen(accepted: Handler) {
    *HANDLER.lock().unwrap_or_else(|e| e.into_inner()) = Some(accepted);
    // Sans Bluetooth, il reste le Wi-Fi et le câble
    STARTED.call_once(|| {
        if let Err(e) = start() {
            eprintln!("{e}");
        }
    });
}

const BT_PORT_ANY: u32 = 0xFFFF_FFFF;

fn guid(uuid: &str) -> GUID {
    let hex: String = uuid.chars().filter(|c| c.is_ascii_hexdigit()).collect();
    let v = u128::from_str_radix(&hex, 16).unwrap_or(0);
    GUID::from_u128(v)
}

fn start() -> Result<(), String> {
    unsafe {
        let mut data: WSADATA = zeroed();
        WSAStartup(0x0202, &mut data);
        let s = socket(AF_BTH as i32, SOCK_STREAM, BTHPROTO_RFCOMM as i32);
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
        if listen_on(s, 2) != 0 {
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
            iSocketType: SOCK_STREAM,
            iProtocol: BTHPROTO_RFCOMM as i32,
        }));
        let class_id = Box::leak(Box::new(guid(SERVICE)));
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
            .name("bluetooth".into())
            .spawn(move || loop {
                let mut peer: SOCKADDR_BTH = zeroed();
                let mut plen = size_of::<SOCKADDR_BTH>() as i32;
                let c = accept(listener as _, &mut peer as *mut _ as *mut SOCKADDR, &mut plen);
                if c == INVALID_SOCKET {
                    std::thread::sleep(std::time::Duration::from_millis(500));
                    continue;
                }
                let stream = TcpStream::from_raw_socket(c as u64);
                if let Some(accepted) = &*HANDLER.lock().unwrap_or_else(|e| e.into_inner()) {
                    accepted(stream);
                }
            })
            .map_err(|e| e.to_string())?;
        Ok(())
    }
}
