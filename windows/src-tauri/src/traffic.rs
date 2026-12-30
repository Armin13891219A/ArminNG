//! Real loopback TCP byte counter & transparent proxy relay.
//!
//! Measures exact bytes transferred between local client apps and the
//! active tunnel core (both Xray and Firefox engines) so Upload, Download,
//! and the rolling live traffic sparkline reflect 100% real traffic.

use std::net::TcpListener as StdTcpListener;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::watch;

const RELAY_BUF_BYTES: usize = 16 * 1024;

#[derive(Debug, Default)]
pub struct TrafficCounters {
    up_bytes: AtomicU64,
    down_bytes: AtomicU64,
}

impl TrafficCounters {
    pub fn new() -> Arc<Self> {
        Arc::new(Self::default())
    }

    pub fn reset(&self) {
        self.up_bytes.store(0, Ordering::Relaxed);
        self.down_bytes.store(0, Ordering::Relaxed);
    }

    pub fn add_up(&self, n: u64) {
        if n > 0 {
            self.up_bytes.fetch_add(n, Ordering::Relaxed);
        }
    }

    pub fn add_down(&self, n: u64) {
        if n > 0 {
            self.down_bytes.fetch_add(n, Ordering::Relaxed);
        }
    }

    /// Returns `(upload_bytes, download_bytes)`.
    pub fn snapshot(&self) -> (u64, u64) {
        (
            self.up_bytes.load(Ordering::Relaxed),
            self.down_bytes.load(Ordering::Relaxed),
        )
    }
}

/// Picks `preferred` on 127.0.0.1 if free, else scans `preferred+1..preferred+80`,
/// else asks the OS for an ephemeral free port. Never returns a port in `avoid`.
pub fn pick_free_local_port(preferred: u16, avoid: &[u16]) -> u16 {
    if preferred >= 1024 && !avoid.contains(&preferred) {
        if StdTcpListener::bind(("127.0.0.1", preferred)).is_ok() {
            return preferred;
        }
    }
    let start = preferred.saturating_add(1).max(1024);
    let end = start.saturating_add(80).min(65530);
    for p in start..=end {
        if avoid.contains(&p) {
            continue;
        }
        if StdTcpListener::bind(("127.0.0.1", p)).is_ok() {
            return p;
        }
    }
    for _ in 0..16 {
        if let Ok(sock) = StdTcpListener::bind(("127.0.0.1", 0)) {
            if let Ok(addr) = sock.local_addr() {
                if !avoid.contains(&addr.port()) {
                    return addr.port();
                }
            }
        }
    }
    preferred
}

/// Picks a guaranteed-free ephemeral port directly from the OS (used on retry).
pub fn pick_ephemeral_local_port(avoid: &[u16]) -> u16 {
    for _ in 0..16 {
        if let Ok(sock) = StdTcpListener::bind(("127.0.0.1", 0)) {
            if let Ok(addr) = sock.local_addr() {
                if !avoid.contains(&addr.port()) {
                    return addr.port();
                }
            }
        }
    }
    pick_free_local_port(10900, avoid)
}

/// Copies bytes bidirectionally while counting every chunk live in `counters`.
/// Client -> upstream counts as `up_bytes`; upstream -> client counts as `down_bytes`.
pub async fn streaming_relay(
    mut client: TcpStream,
    mut upstream: TcpStream,
    counters: Arc<TrafficCounters>,
) -> std::io::Result<(u64, u64)> {
    let (mut cr, mut cw) = client.split();
    let (mut ur, mut uw) = upstream.split();

    let up_c = counters.clone();
    let up_fut = async move {
        let mut buf = vec![0u8; RELAY_BUF_BYTES];
        let mut total = 0u64;
        loop {
            let n = cr.read(&mut buf).await?;
            if n == 0 {
                let _ = uw.shutdown().await;
                break;
            }
            uw.write_all(&buf[..n]).await?;
            let nn = n as u64;
            total += nn;
            up_c.add_up(nn);
        }
        Ok::<u64, std::io::Error>(total)
    };

    let down_c = counters;
    let down_fut = async move {
        let mut buf = vec![0u8; RELAY_BUF_BYTES];
        let mut total = 0u64;
        loop {
            let n = ur.read(&mut buf).await?;
            if n == 0 {
                let _ = cw.shutdown().await;
                break;
            }
            cw.write_all(&buf[..n]).await?;
            let nn = n as u64;
            total += nn;
            down_c.add_down(nn);
        }
        Ok::<u64, std::io::Error>(total)
    };

    let (up_res, down_res) = tokio::join!(up_fut, down_fut);
    Ok((up_res.unwrap_or(0), down_res.unwrap_or(0)))
}

/// Loopback TCP forwarder sitting in front of Xray's internal SOCKS5 & HTTP ports
/// so every transferred byte is counted live without modifying Xray routing.
pub struct TrafficRelay {
    running: AtomicBool,
    stop_tx: Mutex<Option<watch::Sender<bool>>>,
}

impl TrafficRelay {
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            running: AtomicBool::new(false),
            stop_tx: Mutex::new(None),
        })
    }

    pub async fn start(
        &self,
        bind_ip: &str,
        socks_port: u16,
        http_port: u16,
        internal_socks_port: u16,
        internal_http_port: u16,
        counters: Arc<TrafficCounters>,
    ) -> Result<(), String> {
        self.stop();
        let socks_listener = TcpListener::bind((bind_ip, socks_port))
            .await
            .map_err(|e| format!("Failed binding local SOCKS5 port {socks_port}: {e}"))?;
        let http_listener = TcpListener::bind((bind_ip, http_port))
            .await
            .map_err(|e| format!("Failed binding local HTTP port {http_port}: {e}"))?;

        let (tx, rx) = watch::channel(false);
        if let Ok(mut slot) = self.stop_tx.lock() {
            *slot = Some(tx);
        }
        self.running.store(true, Ordering::SeqCst);

        spawn_tcp_forwarder(socks_listener, internal_socks_port, counters.clone(), rx.clone());
        spawn_tcp_forwarder(http_listener, internal_http_port, counters, rx);
        Ok(())
    }

    pub fn stop(&self) {
        self.running.store(false, Ordering::SeqCst);
        if let Ok(mut slot) = self.stop_tx.lock() {
            if let Some(tx) = slot.take() {
                let _ = tx.send(true);
            }
        }
    }
}

fn spawn_tcp_forwarder(
    listener: TcpListener,
    upstream_port: u16,
    counters: Arc<TrafficCounters>,
    mut stop_rx: watch::Receiver<bool>,
) {
    tokio::spawn(async move {
        loop {
            tokio::select! {
                _ = stop_rx.changed() => {
                    if *stop_rx.borrow() { break; }
                }
                accepted = listener.accept() => {
                    match accepted {
                        Ok((client, _)) => {
                            let _ = client.set_nodelay(true);
                            let c = counters.clone();
                            tokio::spawn(async move {
                                if let Ok(upstream) = TcpStream::connect(("127.0.0.1", upstream_port)).await {
                                    let _ = upstream.set_nodelay(true);
                                    let _ = streaming_relay(client, upstream, c).await;
                                }
                            });
                        }
                        Err(_) => break,
                    }
                }
            }
        }
    });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn streaming_relay_counts_real_bytes() {
        let echo_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let echo_port = echo_listener.local_addr().unwrap().port();
        tokio::spawn(async move {
            let (mut s, _) = echo_listener.accept().await.unwrap();
            let mut buf = vec![0u8; 4096];
            let n = s.read(&mut buf).await.unwrap();
            s.write_all(&buf[..n]).await.unwrap();
            let _ = s.shutdown().await;
        });

        let relay_listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let relay_port = relay_listener.local_addr().unwrap().port();
        let counters = TrafficCounters::new();
        let c_srv = counters.clone();
        tokio::spawn(async move {
            let (cli, _) = relay_listener.accept().await.unwrap();
            let up = TcpStream::connect(("127.0.0.1", echo_port)).await.unwrap();
            let _ = streaming_relay(cli, up, c_srv).await;
        });

        let mut client = TcpStream::connect(("127.0.0.1", relay_port)).await.unwrap();
        let payload = vec![42u8; 1024];
        client.write_all(&payload).await.unwrap();
        client.shutdown().await.unwrap();
        let mut resp = Vec::new();
        client.read_to_end(&mut resp).await.unwrap();
        assert_eq!(resp.len(), 1024);

        let (up, down) = counters.snapshot();
        assert_eq!(up, 1024);
        assert_eq!(down, 1024);
    }

    #[test]
    fn free_port_avoids_busy_and_excluded_ports() {
        let occupied = StdTcpListener::bind("127.0.0.1:0").unwrap();
        let busy = occupied.local_addr().unwrap().port();
        let picked = pick_free_local_port(busy, &[busy]);
        assert_ne!(picked, busy);
        assert!(StdTcpListener::bind(("127.0.0.1", picked)).is_ok());
    }
}
