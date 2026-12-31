//! Bluetooth, pour recevoir la diffusion du téléphone (cast.rs) : le PC annonce un service RFCOMM, le
//! téléphone jumelé s'y connecte. Une socket Bluetooth de Windows est une socket Winsock ordinaire : une
//! fois acceptée, elle devient un `TcpStream` et le reste du code est le même que pour le Wi-Fi.
//!
//! Le Bluetooth du PC peut être allumé ou coupé à tout moment : tout est alors recréé.

use std::mem::{size_of, zeroed};
use std::net::TcpStream;
use std::os::windows::io::FromRawSocket;
use std::sync::{Mutex, MutexGuard, Once};
use std::time::Duration;
use windows_sys::core::GUID;
use windows_sys::Win32::Devices::Bluetooth::{
    BluetoothFindFirstRadio, BluetoothFindRadioClose, AF_BTH, BLUETOOTH_FIND_RADIO_PARAMS, BTHPROTO_RFCOMM, NS_BTH, SOCKADDR_BTH,
};
use windows_sys::Win32::Foundation::CloseHandle;
use windows_sys::Win32::Networking::WinSock::{
    accept, bind, closesocket, getsockname, ioctlsocket, listen as listen_on, socket, WSAGetLastError, WSASetServiceW, WSAStartup, CSADDR_INFO,
    FIONBIO, INVALID_SOCKET, RNRSERVICE_DELETE, RNRSERVICE_REGISTER, SOCKADDR, SOCKET, SOCKET_ADDRESS, SOCK_STREAM, WSADATA, WSAEWOULDBLOCK,
    WSAQUERYSETW,
};

const SERVICE: &str = "7f3c2a10-5b8e-4d6a-9c1f-2e4b6d8a0c13";
type Handler = Box<dyn Fn(TcpStream) + Send>;
/// Qui reçoit les connexions en ce moment. Le service, lui, reste annoncé jusqu'à la fermeture de ReBoy.
static HANDLER: Mutex<Option<Handler>> = Mutex::new(None);
/// Pourquoi le téléphone ne peut pas passer par le Bluetooth en ce moment ; `None` = il peut.
static PROBLEM: Mutex<Option<String>> = Mutex::new(None);
static STARTED: Once = Once::new();

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

pub fn problem() -> Option<String> {
    lock(&PROBLEM).clone()
}

pub fn listen(accepted: Handler) {
    *lock(&HANDLER) = Some(accepted);
    STARTED.call_once(|| {
        let run = || unsafe {
            let mut data: WSADATA = zeroed();
            WSAStartup(0x0202, &mut data);
            loop {
                let e = if radio_on() {
                    match Service::open() {
                        Ok(s) => {
                            *lock(&PROBLEM) = None;
                            s.serve();
                            continue;
                        }
                        Err(e) => e,
                    }
                } else {
                    "Bluetooth éteint ou absent sur ce PC : allume-le pour diffuser sans Wi-Fi.".into()
                };
                *lock(&PROBLEM) = Some(e);
                std::thread::sleep(Duration::from_secs(2));
            }
        };
        let _ = std::thread::Builder::new().name("bluetooth".into()).spawn(run);
    });
}

const BT_PORT_ANY: u32 = 0xFFFF_FFFF;

fn guid(uuid: &str) -> GUID {
    let hex: String = uuid.chars().filter(|c| c.is_ascii_hexdigit()).collect();
    let v = u128::from_str_radix(&hex, 16).unwrap_or(0);
    GUID::from_u128(v)
}

fn radio_on() -> bool {
    unsafe {
        let params = BLUETOOTH_FIND_RADIO_PARAMS { dwSize: size_of::<BLUETOOTH_FIND_RADIO_PARAMS>() as u32 };
        let mut radio = zeroed();
        let found = BluetoothFindFirstRadio(&params, &mut radio);
        if found.is_null() {
            return false;
        }
        BluetoothFindRadioClose(found);
        CloseHandle(radio);
        true
    }
}

/// La socket qui attend le téléphone, et son annonce.
struct Service {
    socket: SOCKET,
    address: SOCKADDR_BTH,
}

impl Service {
    unsafe fn open() -> Result<Service, String> {
        let socket = socket(AF_BTH as i32, SOCK_STREAM, BTHPROTO_RFCOMM as i32);
        let failed = |what: &str| format!("Bluetooth indisponible sur ce PC ({what} {})", WSAGetLastError());
        if socket == INVALID_SOCKET {
            return Err(failed("socket"));
        }
        // Dès maintenant dans Service : fermée si la suite échoue
        let mut s = Service { socket, address: zeroed() };
        s.address.addressFamily = AF_BTH;
        s.address.port = BT_PORT_ANY;
        let mut len = size_of::<SOCKADDR_BTH>() as i32;
        if bind(socket, &s.address as *const _ as *const SOCKADDR, len) != 0 {
            return Err(failed("bind"));
        }
        if listen_on(socket, 2) != 0 {
            return Err(failed("listen"));
        }
        if getsockname(socket, &mut s.address as *mut _ as *mut SOCKADDR, &mut len) != 0 {
            return Err(failed("getsockname"));
        }
        let mut on = 1;
        if ioctlsocket(socket, FIONBIO, &mut on) != 0 {
            return Err(failed("ioctlsocket"));
        }
        if s.announce(RNRSERVICE_REGISTER) != 0 {
            return Err(failed("annonce"));
        }
        Ok(s)
    }

    /// Annonce (SDP) pour que le téléphone trouve le service par son UUID, ou la retire.
    unsafe fn announce(&mut self, operation: i32) -> i32 {
        let mut addresses = CSADDR_INFO {
            LocalAddr: SOCKET_ADDRESS { lpSockaddr: &mut self.address as *mut _ as *mut SOCKADDR, iSockaddrLength: size_of::<SOCKADDR_BTH>() as i32 },
            RemoteAddr: SOCKET_ADDRESS { lpSockaddr: std::ptr::null_mut(), iSockaddrLength: 0 },
            iSocketType: SOCK_STREAM,
            iProtocol: BTHPROTO_RFCOMM as i32,
        };
        let mut class = guid(SERVICE);
        let mut name: Vec<u16> = "ReBoy Remote\0".encode_utf16().collect();
        let mut query: WSAQUERYSETW = zeroed();
        query.dwSize = size_of::<WSAQUERYSETW>() as u32;
        query.lpszServiceInstanceName = name.as_mut_ptr();
        query.lpServiceClassId = &mut class;
        query.dwNameSpace = NS_BTH;
        query.dwNumberOfCsAddrs = 1;
        query.lpcsaBuffer = &mut addresses;
        WSASetServiceW(&query, operation, 0)
    }

    /// Accueille les téléphones, jusqu'à ce que le Bluetooth soit coupé.
    unsafe fn serve(&self) {
        // accept ne signale pas toujours la coupure : la radio est vérifiée chaque seconde
        for turn in 1u32.. {
            let c = accept(self.socket, std::ptr::null_mut(), std::ptr::null_mut());
            if c != INVALID_SOCKET {
                let stream = TcpStream::from_raw_socket(c as u64);
                if let (Ok(()), Some(accepted)) = (stream.set_nonblocking(false), &*lock(&HANDLER)) {
                    accepted(stream);
                }
                continue;
            }
            if WSAGetLastError() != WSAEWOULDBLOCK || turn % 5 == 0 && !radio_on() {
                return;
            }
            std::thread::sleep(Duration::from_millis(200));
        }
    }
}

impl Drop for Service {
    fn drop(&mut self) {
        unsafe {
            self.announce(RNRSERVICE_DELETE);
            closesocket(self.socket);
        }
    }
}
