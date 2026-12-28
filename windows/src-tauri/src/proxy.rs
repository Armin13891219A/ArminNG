use crate::state::now_ms;
use serde::{Deserialize, Serialize};
use std::fs;
use std::path::Path;

const PROXY_BYPASS_LIST: &str =
    "localhost;127.*;10.*;172.16.*;172.17.*;172.18.*;172.19.*;172.20.*;172.21.*;\
     172.22.*;172.23.*;172.24.*;172.25.*;172.26.*;172.27.*;172.28.*;172.29.*;\
     172.30.*;172.31.*;192.168.*;<local>";

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "PascalCase")]
pub struct ProxyBackup {
    #[serde(rename = "savedAt")]
    pub saved_at: u64,
    pub proxy_enable: u32,
    pub proxy_server: Option<String>,
    pub proxy_override: Option<String>,
}

#[cfg(windows)]
mod win_impl {
    use super::*;
    use std::ptr::null_mut;
    use windows_sys::Win32::Networking::WinInet::{
        InternetSetOptionW, INTERNET_OPTION_REFRESH, INTERNET_OPTION_SETTINGS_CHANGED,
    };
    use winreg::enums::{HKEY_CURRENT_USER, KEY_READ, KEY_WRITE};
    use winreg::RegKey;

    const SUBKEY: &str = r"Software\Microsoft\Windows\CurrentVersion\Internet Settings";

    pub fn notify_wininet_refresh() {
        unsafe {
            InternetSetOptionW(
                null_mut(),
                INTERNET_OPTION_SETTINGS_CHANGED,
                null_mut(),
                0,
            );
            InternetSetOptionW(null_mut(), INTERNET_OPTION_REFRESH, null_mut(), 0);
        }
    }

    pub fn query_current_proxy() -> Result<ProxyBackup, String> {
        let hkcu = RegKey::predef(HKEY_CURRENT_USER);
        let key = hkcu
            .open_subkey_with_flags(SUBKEY, KEY_READ)
            .map_err(|e| format!("Failed to open Internet Settings registry key: {e}"))?;

        let proxy_enable: u32 = key.get_value("ProxyEnable").unwrap_or(0);
        let proxy_server: Option<String> = key
            .get_value::<String, _>("ProxyServer")
            .ok()
            .filter(|s| !s.trim().is_empty());
        let proxy_override: Option<String> = key
            .get_value::<String, _>("ProxyOverride")
            .ok()
            .filter(|s| !s.trim().is_empty());

        Ok(ProxyBackup {
            saved_at: now_ms(),
            proxy_enable,
            proxy_server,
            proxy_override,
        })
    }

    pub fn enable_system_proxy(backup_path: &Path, http_port: u16) -> Result<bool, String> {
        if let Some(parent) = backup_path.parent() {
            let _ = fs::create_dir_all(parent);
        }

        // Only save backup if none exists yet so we never overwrite the true pre-VPN state
        if !backup_path.exists() {
            let prev = query_current_proxy().unwrap_or(ProxyBackup {
                saved_at: now_ms(),
                proxy_enable: 0,
                proxy_server: None,
                proxy_override: None,
            });
            let json = serde_json::to_string_pretty(&prev)
                .map_err(|e| format!("Failed to serialize proxy backup: {e}"))?;
            fs::write(backup_path, json)
                .map_err(|e| format!("Failed to write proxy-backup.json: {e}"))?;
        }

        let hkcu = RegKey::predef(HKEY_CURRENT_USER);
        let (key, _) = hkcu
            .create_subkey_with_flags(SUBKEY, KEY_WRITE)
            .map_err(|e| format!("Failed to open Internet Settings for writing: {e}"))?;

        let proxy_server = format!("127.0.0.1:{http_port}");
        key.set_value("ProxyEnable", &1u32)
            .map_err(|e| format!("Failed to set ProxyEnable: {e}"))?;
        key.set_value("ProxyServer", &proxy_server)
            .map_err(|e| format!("Failed to set ProxyServer: {e}"))?;
        key.set_value("ProxyOverride", &PROXY_BYPASS_LIST)
            .map_err(|e| format!("Failed to set ProxyOverride: {e}"))?;

        notify_wininet_refresh();
        Ok(true)
    }

    pub fn restore_system_proxy(backup_path: &Path) -> Result<bool, String> {
        if !backup_path.exists() {
            return Ok(false);
        }

        let raw = fs::read_to_string(backup_path)
            .map_err(|e| format!("Failed to read proxy-backup.json: {e}"))?;
        let backup: ProxyBackup = serde_json::from_str(&raw)
            .map_err(|e| format!("Failed to parse proxy-backup.json: {e}"))?;

        let hkcu = RegKey::predef(HKEY_CURRENT_USER);
        let (key, _) = hkcu
            .create_subkey_with_flags(SUBKEY, KEY_WRITE)
            .map_err(|e| format!("Failed to open Internet Settings for restore: {e}"))?;

        let enable_val: u32 = if backup.proxy_enable != 0 { 1 } else { 0 };
        key.set_value("ProxyEnable", &enable_val)
            .map_err(|e| format!("Failed to restore ProxyEnable: {e}"))?;

        match backup.proxy_server.as_deref().filter(|s| !s.is_empty()) {
            Some(srv) => {
                key.set_value("ProxyServer", &srv)
                    .map_err(|e| format!("Failed to restore ProxyServer: {e}"))?;
            }
            None => {
                let _ = key.delete_value("ProxyServer");
            }
        }

        match backup.proxy_override.as_deref().filter(|s| !s.is_empty()) {
            Some(ovr) => {
                key.set_value("ProxyOverride", &ovr)
                    .map_err(|e| format!("Failed to restore ProxyOverride: {e}"))?;
            }
            None => {
                let _ = key.delete_value("ProxyOverride");
            }
        }

        let _ = fs::remove_file(backup_path);
        notify_wininet_refresh();
        Ok(true)
    }
}

#[cfg(not(windows))]
mod win_impl {
    use super::*;

    pub fn enable_system_proxy(_backup_path: &Path, _http_port: u16) -> Result<bool, String> {
        Ok(false)
    }

    pub fn restore_system_proxy(_backup_path: &Path) -> Result<bool, String> {
        Ok(false)
    }
}

pub fn enable_windows_system_proxy(backup_path: &Path, http_port: u16) -> Result<bool, String> {
    win_impl::enable_system_proxy(backup_path, http_port)
}

pub fn restore_windows_system_proxy(backup_path: &Path) -> Result<bool, String> {
    win_impl::restore_system_proxy(backup_path)
}