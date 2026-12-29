use serde::{Deserialize, Serialize};
use std::fs;
use std::path::Path;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ProxyBackup {
    proxy_enable: Option<u32>,
    proxy_server: Option<String>,
    proxy_override: Option<String>,
}

#[cfg(windows)]
const INTERNET_SETTINGS_KEY: &str =
    r"Software\Microsoft\Windows\CurrentVersion\Internet Settings";

#[cfg(windows)]
const BYPASS_LIST: &str =
    "localhost;127.*;10.*;172.16.*;172.17.*;172.18.*;172.19.*;172.20.*;172.21.*;172.22.*;172.23.*;172.24.*;172.25.*;172.26.*;172.27.*;172.28.*;172.29.*;172.30.*;172.31.*;192.168.*;<local>";

#[cfg(windows)]
#[link(name = "wininet")]
extern "system" {
    fn InternetSetOptionW(
        h_internet: *mut std::ffi::c_void,
        dw_option: u32,
        lp_buffer: *mut std::ffi::c_void,
        dw_buffer_length: u32,
    ) -> i32;
}

#[cfg(windows)]
fn notify_wininet_proxy_changed() {
    const INTERNET_OPTION_REFRESH: u32 = 37;
    const INTERNET_OPTION_SETTINGS_CHANGED: u32 = 39;
    unsafe {
        let _ = InternetSetOptionW(std::ptr::null_mut(), INTERNET_OPTION_SETTINGS_CHANGED, std::ptr::null_mut(), 0);
        let _ = InternetSetOptionW(std::ptr::null_mut(), INTERNET_OPTION_REFRESH, std::ptr::null_mut(), 0);
    }
}

#[cfg(windows)]
pub fn enable_windows_system_proxy(backup_path: &Path, http_port: u16) -> Result<bool, String> {
    use winreg::enums::*;
    use winreg::RegKey;

    let hkcu = RegKey::predef(HKEY_CURRENT_USER);
    let (key, _) = hkcu
        .create_subkey(INTERNET_SETTINGS_KEY)
        .map_err(|e| format!("Failed opening Internet Settings registry key: {e}"))?;

    // Save original user settings once before overwriting
    if !backup_path.exists() {
        let backup = ProxyBackup {
            proxy_enable: key.get_value::<u32, _>("ProxyEnable").ok(),
            proxy_server: key.get_value::<String, _>("ProxyServer").ok(),
            proxy_override: key.get_value::<String, _>("ProxyOverride").ok(),
        };
        if let Some(parent) = backup_path.parent() {
            let _ = fs::create_dir_all(parent);
        }
        let json = serde_json::to_string_pretty(&backup)
            .map_err(|e| format!("Failed serializing proxy backup: {e}"))?;
        fs::write(backup_path, json).map_err(|e| format!("Failed writing proxy backup: {e}"))?;
    }

    let server_val = format!("127.0.0.1:{http_port}");
    key.set_value("ProxyEnable", &1u32)
        .map_err(|e| format!("Failed setting ProxyEnable: {e}"))?;
    key.set_value("ProxyServer", &server_val)
        .map_err(|e| format!("Failed setting ProxyServer: {e}"))?;
    key.set_value("ProxyOverride", &BYPASS_LIST)
        .map_err(|e| format!("Failed setting ProxyOverride: {e}"))?;

    notify_wininet_proxy_changed();
    Ok(true)
}

#[cfg(windows)]
pub fn restore_windows_system_proxy(backup_path: &Path) -> Result<bool, String> {
    use winreg::enums::*;
    use winreg::RegKey;

    if !backup_path.exists() {
        return Ok(false);
    }

    let raw = fs::read_to_string(backup_path)
        .map_err(|e| format!("Failed reading proxy backup: {e}"))?;
    let backup: ProxyBackup = serde_json::from_str(&raw)
        .map_err(|e| format!("Failed parsing proxy backup: {e}"))?;

    let hkcu = RegKey::predef(HKEY_CURRENT_USER);
    let (key, _) = hkcu
        .create_subkey(INTERNET_SETTINGS_KEY)
        .map_err(|e| format!("Failed opening Internet Settings registry key: {e}"))?;

    match backup.proxy_enable {
        Some(v) => {
            key.set_value("ProxyEnable", &v)
                .map_err(|e| format!("Failed restoring ProxyEnable: {e}"))?;
        }
        None => {
            let _ = key.set_value("ProxyEnable", &0u32);
        }
    }

    match backup.proxy_server {
        Some(ref v) => {
            key.set_value("ProxyServer", v)
                .map_err(|e| format!("Failed restoring ProxyServer: {e}"))?;
        }
        None => {
            let _ = key.delete_value("ProxyServer");
        }
    }

    match backup.proxy_override {
        Some(ref v) => {
            key.set_value("ProxyOverride", v)
                .map_err(|e| format!("Failed restoring ProxyOverride: {e}"))?;
        }
        None => {
            let _ = key.delete_value("ProxyOverride");
        }
    }

    let _ = fs::remove_file(backup_path);
    notify_wininet_proxy_changed();
    Ok(true)
}

#[cfg(not(windows))]
pub fn enable_windows_system_proxy(_backup_path: &Path, _http_port: u16) -> Result<bool, String> {
    Ok(false)
}

#[cfg(not(windows))]
pub fn restore_windows_system_proxy(backup_path: &Path) -> Result<bool, String> {
    if backup_path.exists() {
        let _ = fs::remove_file(backup_path);
        return Ok(true);
    }
    Ok(false)
}