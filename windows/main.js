'use strict';

const {
  app,
  BrowserWindow,
  ipcMain,
  Tray,
  Menu,
  nativeImage,
  nativeTheme,
  dialog,
  shell,
  screen,
  powerMonitor,
} = require('electron');
const path = require('path');
const fs = require('fs');
const os = require('os');
const net = require('net');
const https = require('https');
const { execFile, execFileSync } = require('child_process');

const configsCore = require('./core/configs');
const xrayCore = require('./core/xray');
const scannerCore = require('./core/scanner');

const GITHUB_OWNER = 'ArminDevA';
const GITHUB_REPO = 'ArminNG';
const REG_INTERNET_SETTINGS = 'HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings';
const PROXY_BYPASS_LIST =
  'localhost;127.*;10.*;172.16.*;172.17.*;172.18.*;172.19.*;172.20.*;172.21.*;' +
  '172.22.*;172.23.*;172.24.*;172.25.*;172.26.*;172.27.*;172.28.*;172.29.*;' +
  '172.30.*;172.31.*;192.168.*;<local>';

const MAX_LOG_ENTRIES = 600;
const MAX_IMPORT_BYTES = 10 * 1024 * 1024;
const VIRTUAL_IFACE_RE = /(wsl|hyper-v|vethernet|docker|vmware|virtualbox|vbox|tap-windows|tailscale|zerotier|loopback|npcap|bluetooth|wintun|sing-tun|teredo|isatap)/i;

// Support true USB portability when running electron-builder portable .exe
if (process.env.PORTABLE_EXECUTABLE_DIR) {
  try {
    const portableDir = path.join(process.env.PORTABLE_EXECUTABLE_DIR, 'ArminNg-Data');
    fs.mkdirSync(portableDir, { recursive: true });
    const probeFile = path.join(portableDir, '.write-test');
    fs.writeFileSync(probeFile, 'ok', 'utf8');
    fs.unlinkSync(probeFile);
    app.setPath('userData', portableDir);
  } catch (_) {
    // Directory is read-only; fall back cleanly to default %APPDATA%
  }
}

let mainWindow = null;
let tray = null;
let isQuitting = false;
let statePath = '';
let proxyBackupPath = '';

const logs = [];

const DEFAULT_SETTINGS = {
  theme: 'obsidian', // 'obsidian' | 'paper' | 'system'
  accent: 'materialYou', // 'materialYou' | 'blue' | 'emerald' | 'violet' | 'rose'
  language: 'en', // 'en' | 'fa'
  systemProxy: true,
  minimizeToTray: true,
  allowLan: false,
  bypassLan: true,
  socksPort: 10808,
  httpPort: 10809,
  dnsServer: '1.1.1.1',
  scanMethod: 'https', // 'https' | 'tcp'
  scanMode: 'warm', // 'warm' | 'cold'
  scanConcurrency: 8,
  scanTimeoutMs: 5000,
  scanTestUrl: 'https://www.gstatic.com/generate_204',
};

let appState = {
  settings: { ...DEFAULT_SETTINGS },
  sources: [],
  configs: [],
  pinnedCountries: [],
  selectedConfigId: null,
};

let vpnStatus = {
  state: 'disconnected', // 'disconnected' | 'connecting' | 'connected' | 'error'
  configId: null,
  activeConfigSnapshot: null,
  pingMs: null,
  error: null,
  systemProxyActive: false,
  connectedAt: null,
};

let activeSocksPort = DEFAULT_SETTINGS.socksPort;
let activeHttpPort = DEFAULT_SETTINGS.httpPort;

let scanState = {
  running: false,
  completed: 0,
  total: 0,
  verified: 0,
  currentId: null,
};

let connectAttemptId = 0;
let activeConnectController = null;
let activeScanController = null;
const activeSingleScanControllers = new Map();
let xrayManager = null;

// Debounced async persistence state
let saveTimer = null;
let saveInFlight = false;
let savePending = false;

// ============================================================================
// LOGGING
// ============================================================================
function addLog(source, level, message) {
  const entry = {
    ts: Date.now(),
    source: source || 'app',
    level: level || 'info',
    message: String(message || '').trim(),
  };
  if (!entry.message) return;
  logs.push(entry);
  if (logs.length > MAX_LOG_ENTRIES) {
    logs.splice(0, logs.length - MAX_LOG_ENTRIES);
  }
  sendToRenderer('event:log', entry);
}

function sendToRenderer(channel, payload) {
  if (mainWindow && !mainWindow.isDestroyed() && mainWindow.webContents) {
    try {
      mainWindow.webContents.send(channel, payload);
    } catch (_) {
      // Ignore during teardown
    }
  }
}

// ============================================================================
// PERSISTENCE (DEBOUNCED ASYNC WITH WINDOWS RETRY + SYNC FLUSH ON EXIT)
// ============================================================================
function loadState() {
  try {
    if (fs.existsSync(statePath)) {
      const raw = fs.readFileSync(statePath, 'utf8');
      const parsed = JSON.parse(raw);
      appState = {
        settings: { ...DEFAULT_SETTINGS, ...(parsed.settings || {}) },
        sources: Array.isArray(parsed.sources) ? parsed.sources : [],
        configs: Array.isArray(parsed.configs) ? parsed.configs : [],
        pinnedCountries: Array.isArray(parsed.pinnedCountries) ? parsed.pinnedCountries : [],
        selectedConfigId: typeof parsed.selectedConfigId === 'string' ? parsed.selectedConfigId : null,
      };
      appState.settings.scanConcurrency = clampInt(appState.settings.scanConcurrency, 1, 32, 8);
      appState.settings.scanTimeoutMs = clampInt(appState.settings.scanTimeoutMs, 1500, 15000, 5000);
      appState.settings.socksPort = clampInt(appState.settings.socksPort, 1024, 65530, 10808);
      appState.settings.httpPort = clampInt(appState.settings.httpPort, 1024, 65530, 10809);
      if (appState.settings.socksPort === appState.settings.httpPort) {
        appState.settings.httpPort = appState.settings.socksPort < 65530
          ? appState.settings.socksPort + 1
          : appState.settings.socksPort - 1;
      }
      if (!isValidDnsServer(appState.settings.dnsServer)) {
        appState.settings.dnsServer = DEFAULT_SETTINGS.dnsServer;
      }
    }
  } catch (err) {
    addLog('app', 'warn', `Failed to load saved state, using defaults: ${err.message}`);
  }
}

async function writeStateAsync() {
  if (!statePath) return;
  if (saveInFlight) {
    savePending = true;
    return;
  }
  saveInFlight = true;
  savePending = false;
  const payload = JSON.stringify(appState);
  const tmp = `${statePath}.tmp`;

  try {
    await fs.promises.writeFile(tmp, payload, 'utf8');
    for (let i = 0; i < 4; i++) {
      try {
        await fs.promises.rename(tmp, statePath);
        break;
      } catch (err) {
        if (i === 3) {
          await fs.promises.writeFile(statePath, payload, 'utf8');
          await fs.promises.unlink(tmp).catch(() => {});
        } else {
          await new Promise((r) => setTimeout(r, 80 * (i + 1)));
        }
      }
    }
  } catch (err) {
    addLog('app', 'error', `Failed to save state: ${err.message}`);
  } finally {
    saveInFlight = false;
    if (savePending) {
      savePending = false;
      writeStateAsync();
    }
  }
}

function scheduleSaveState() {
  if (saveTimer) clearTimeout(saveTimer);
  saveTimer = setTimeout(() => {
    saveTimer = null;
    writeStateAsync();
  }, 160);
}

function flushStateSync() {
  if (saveTimer) {
    clearTimeout(saveTimer);
    saveTimer = null;
  }
  if (!statePath) return;
  try {
    const payload = JSON.stringify(appState);
    const tmp = `${statePath}.tmp`;
    fs.writeFileSync(tmp, payload, 'utf8');
    try {
      fs.renameSync(tmp, statePath);
    } catch (_) {
      fs.writeFileSync(statePath, payload, 'utf8');
      try {
        fs.unlinkSync(tmp);
      } catch (_) {}
    }
  } catch (_) {
    // Best-effort sync flush during teardown
  }
}

function emitState() {
  scheduleSaveState();
  sendToRenderer('event:stateUpdated', getPublicState());
}

function getPublicState() {
  return {
    settings: appState.settings,
    sources: appState.sources,
    configs: appState.configs,
    pinnedCountries: appState.pinnedCountries,
    selectedConfigId: appState.selectedConfigId,
    vpnStatus,
    scanState,
    hasProxyBackup: Boolean(proxyBackupPath && fs.existsSync(proxyBackupPath)),
    systemDark: nativeTheme.shouldUseDarkColors,
    isMaximized: Boolean(mainWindow && !mainWindow.isDestroyed() && mainWindow.isMaximized()),
  };
}

function clampInt(val, min, max, fallback) {
  const n = Number.parseInt(val, 10);
  if (!Number.isFinite(n)) return fallback;
  return Math.max(min, Math.min(max, n));
}

function isValidDnsServer(raw) {
  const s = String(raw || '').trim();
  if (!s) return false;
  if (s === 'localhost') return true;
  if (net.isIP(s)) return true;
  if (/^(https|tls|quic):\/\/[a-z0-9.-]+(?::\d{1,5})?(?:\/[^\s]*)?$/i.test(s)) return true;
  if (/^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+$/i.test(s)) return true;
  return false;
}

function getActiveProxyPort() {
  if (vpnStatus.state === 'connected' && xrayManager && xrayManager.isRunning()) {
    return activeHttpPort;
  }
  return null;
}

// ============================================================================
// APP & TRAY ICON (PREMULTIPLIED BGRA ALPHA + STATE DOT + ASSET SUPPORT)
// ============================================================================
function createArminIcon(size = 64, statusBadge = null) {
  const buf = Buffer.alloc(size * size * 4);
  const cx = (size - 1) / 2;
  const cy = (size - 1) / 2;
  const rCorner = size * 0.22;
  const ringR = size * 0.215;
  const ringHalf = Math.max(1.5, size * 0.036);
  const dotR = size * 0.084;
  const tickThick = Math.max(1.6, size * 0.042);
  const tickInner = size * 0.255;
  const tickOuter = size * 0.415;

  const badgeColors = {
    connected: [45, 212, 126],
    connecting: [245, 197, 24],
    error: [248, 113, 113],
  };
  const badgeRgb = statusBadge ? badgeColors[statusBadge] : null;
  const badgeR = size * 0.19;
  const badgeCx = size - badgeR - 1;
  const badgeCy = size - badgeR - 1;

  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      const idx = (y * size + x) * 4;
      const dx = Math.abs(x - cx);
      const dy = Math.abs(y - cy);
      const half = size / 2;

      const qx = dx - (half - rCorner);
      const qy = dy - (half - rCorner);
      const distRect =
        Math.hypot(Math.max(qx, 0), Math.max(qy, 0)) +
        Math.min(Math.max(qx, qy), 0) -
        rCorner;

      let r = 0;
      let g = 0;
      let b = 0;
      let a = 0;

      if (distRect <= 0.75) {
        r = 11;
        g = 12;
        b = 14;
        a = distRect > -0.75 ? Math.round(255 * Math.max(0, Math.min(1, 0.5 - distRect))) : 255;

        const distCenter = Math.hypot(x - cx, y - cy);

        if (distRect > -1.8) {
          r = 46;
          g = 48;
          b = 58;
        }

        const inVertTick = dx <= tickThick && dy >= tickInner && dy <= tickOuter;
        const inHorizTick = dy <= tickThick && dx >= tickInner && dx <= tickOuter;
        if (inVertTick || inHorizTick) {
          r = 245;
          g = 197;
          b = 24;
        }

        if (Math.abs(distCenter - ringR) <= ringHalf || distCenter <= dotR) {
          r = 244;
          g = 241;
          b = 232;
        }
      }

      if (badgeRgb) {
        const db = Math.hypot(x - badgeCx, y - badgeCy);
        if (db <= badgeR + 1.4) {
          if (db <= badgeR - 0.6) {
            r = badgeRgb[0];
            g = badgeRgb[1];
            b = badgeRgb[2];
            a = 255;
          } else {
            r = 11;
            g = 12;
            b = 14;
            a = 255;
          }
        }
      }

      // Electron createFromBitmap uses premultiplied BGRA on Windows
      if (process.platform === 'win32') {
        const af = a / 255;
        buf[idx] = Math.round(b * af);
        buf[idx + 1] = Math.round(g * af);
        buf[idx + 2] = Math.round(r * af);
        buf[idx + 3] = a;
      } else {
        buf[idx] = r;
        buf[idx + 1] = g;
        buf[idx + 2] = b;
        buf[idx + 3] = a;
      }
    }
  }

  return nativeImage.createFromBitmap(buf, { width: size, height: size });
}

function loadAppWindowIcon() {
  const assetIcon = path.join(__dirname, 'assets', 'icon.png');
  try {
    if (fs.existsSync(assetIcon)) {
      const img = nativeImage.createFromPath(assetIcon);
      if (!img.isEmpty()) return img.resize({ width: 64, height: 64 });
    }
  } catch (_) {}
  return createArminIcon(64, null);
}

// ============================================================================
// WINDOWS SYSTEM PROXY MANAGEMENT (REGISTRY + PAC + WININET + CRASH RESTORE)
// ============================================================================
function runReg(args) {
  return new Promise((resolve, reject) => {
    execFile('reg.exe', args, { windowsHide: true }, (err, stdout, stderr) => {
      if (err) {
        reject(new Error((stderr || err.message || 'reg.exe failed').trim()));
      } else {
        resolve(stdout || '');
      }
    });
  });
}

function runRegSync(args) {
  return execFileSync('reg.exe', args, { windowsHide: true, encoding: 'utf8' });
}

function parseRegValue(output, valueName) {
  const regex = new RegExp(`^\\s*${valueName}\\s+REG_\\w+\\s+(.*)$`, 'im');
  const m = output.match(regex);
  if (!m) return null;
  return m[1].trim();
}

async function queryWindowsProxySettings() {
  if (process.platform !== 'win32') {
    return { ProxyEnable: 0, ProxyServer: null, ProxyOverride: null, AutoConfigURL: null };
  }
  const result = { ProxyEnable: 0, ProxyServer: null, ProxyOverride: null, AutoConfigURL: null };
  try {
    const out = await runReg(['query', REG_INTERNET_SETTINGS]);
    const en = parseRegValue(out, 'ProxyEnable');
    if (en !== null) {
      result.ProxyEnable = en.startsWith('0x') ? parseInt(en, 16) : parseInt(en, 10) || 0;
    }
    const srv = parseRegValue(out, 'ProxyServer');
    if (srv !== null && srv !== '') result.ProxyServer = srv;
    const ovr = parseRegValue(out, 'ProxyOverride');
    if (ovr !== null && ovr !== '') result.ProxyOverride = ovr;
    const pac = parseRegValue(out, 'AutoConfigURL');
    if (pac !== null && pac !== '') result.AutoConfigURL = pac;
  } catch (err) {
    addLog('app', 'warn', `Could not read current Windows proxy settings: ${err.message}`);
  }
  return result;
}

function isSelfProxyServer(proxyServer, httpPort) {
  const s = String(proxyServer || '').trim().toLowerCase();
  if (!s) return false;
  const ports = new Set([Number(httpPort), Number(activeHttpPort), Number(appState.settings.httpPort), DEFAULT_SETTINGS.httpPort]);
  for (const p of ports) {
    if (s === `127.0.0.1:${p}` || s === `http=127.0.0.1:${p};https=127.0.0.1:${p}`) return true;
  }
  return false;
}

const WININET_PS_SCRIPT =
  'try { ' +
  'Add-Type -TypeDefinition "using System; using System.Runtime.InteropServices; ' +
  'public class ArminWinInet { [DllImport(\\"wininet.dll\\", SetLastError=true)] ' +
  'public static extern bool InternetSetOption(IntPtr hInternet, int dwOption, IntPtr lpBuffer, int lpdwBufferLength); }"; ' +
  '[ArminWinInet]::InternetSetOption([IntPtr]::Zero, 39, [IntPtr]::Zero, 0) | Out-Null; ' +
  '[ArminWinInet]::InternetSetOption([IntPtr]::Zero, 37, [IntPtr]::Zero, 0) | Out-Null ' +
  '} catch {}';

function notifyWinINetRefresh() {
  if (process.platform !== 'win32') return;
  execFile(
    'powershell.exe',
    ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-Command', WININET_PS_SCRIPT],
    { windowsHide: true, timeout: 6000 },
    () => {}
  );
}

function notifyWinINetRefreshSync() {
  if (process.platform !== 'win32') return;
  try {
    execFileSync(
      'powershell.exe',
      ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-Command', WININET_PS_SCRIPT],
      { windowsHide: true, timeout: 3500 }
    );
  } catch (_) {
    // Best-effort sync WinINet flush
  }
}

async function enableWindowsSystemProxy(httpPort) {
  if (process.platform !== 'win32') {
    addLog('app', 'info', `Non-Windows platform: system proxy skipped (HTTP 127.0.0.1:${httpPort} ready)`);
    return false;
  }

  // Only save backup if none exists yet, and never back up ArminNg's own stale proxy
  if (!fs.existsSync(proxyBackupPath)) {
    const prev = await queryWindowsProxySettings();
    const isStaleSelf = prev.ProxyEnable === 1 && isSelfProxyServer(prev.ProxyServer, httpPort);
    const backup = {
      savedAt: Date.now(),
      ProxyEnable: isStaleSelf ? 0 : prev.ProxyEnable,
      ProxyServer: isStaleSelf ? null : prev.ProxyServer,
      ProxyOverride: isStaleSelf ? null : prev.ProxyOverride,
      AutoConfigURL: prev.AutoConfigURL,
    };
    fs.writeFileSync(proxyBackupPath, JSON.stringify(backup, null, 2), 'utf8');
  }

  const proxyServer = `127.0.0.1:${httpPort}`;
  await runReg(['add', REG_INTERNET_SETTINGS, '/v', 'ProxyEnable', '/t', 'REG_DWORD', '/d', '1', '/f']);
  await runReg(['add', REG_INTERNET_SETTINGS, '/v', 'ProxyServer', '/t', 'REG_SZ', '/d', proxyServer, '/f']);
  await runReg(['add', REG_INTERNET_SETTINGS, '/v', 'ProxyOverride', '/t', 'REG_SZ', '/d', PROXY_BYPASS_LIST, '/f']);
  // Temporarily clear PAC script if present (already saved in backup) so it does not override ProxyServer
  await runReg(['delete', REG_INTERNET_SETTINGS, '/v', 'AutoConfigURL', '/f']).catch(() => {});
  notifyWinINetRefresh();
  addLog('app', 'info', `Windows system proxy enabled -> ${proxyServer}`);
  return true;
}

async function restoreWindowsSystemProxy(reason = 'disconnect', { forceClearSelfProxy = false } = {}) {
  if (process.platform !== 'win32') {
    vpnStatus.systemProxyActive = false;
    return false;
  }

  if (!fs.existsSync(proxyBackupPath)) {
    vpnStatus.systemProxyActive = false;
    if (forceClearSelfProxy) {
      const current = await queryWindowsProxySettings();
      if (current.ProxyEnable === 1 && isSelfProxyServer(current.ProxyServer, appState.settings.httpPort)) {
        await runReg(['add', REG_INTERNET_SETTINGS, '/v', 'ProxyEnable', '/t', 'REG_DWORD', '/d', '0', '/f']);
        await runReg(['delete', REG_INTERNET_SETTINGS, '/v', 'ProxyServer', '/f']).catch(() => {});
        await runReg(['delete', REG_INTERNET_SETTINGS, '/v', 'ProxyOverride', '/f']).catch(() => {});
        notifyWinINetRefresh();
        addLog('app', 'info', `Cleared stale ArminNg Windows system proxy (${reason})`);
        return true;
      }
    }
    return false;
  }

  try {
    const backup = JSON.parse(fs.readFileSync(proxyBackupPath, 'utf8'));
    const enableVal = backup.ProxyEnable ? '1' : '0';
    await runReg(['add', REG_INTERNET_SETTINGS, '/v', 'ProxyEnable', '/t', 'REG_DWORD', '/d', enableVal, '/f']);

    if (backup.ProxyServer) {
      await runReg(['add', REG_INTERNET_SETTINGS, '/v', 'ProxyServer', '/t', 'REG_SZ', '/d', String(backup.ProxyServer), '/f']);
    } else {
      await runReg(['delete', REG_INTERNET_SETTINGS, '/v', 'ProxyServer', '/f']).catch(() => {});
    }

    if (backup.ProxyOverride) {
      await runReg(['add', REG_INTERNET_SETTINGS, '/v', 'ProxyOverride', '/t', 'REG_SZ', '/d', String(backup.ProxyOverride), '/f']);
    } else {
      await runReg(['delete', REG_INTERNET_SETTINGS, '/v', 'ProxyOverride', '/f']).catch(() => {});
    }

    if (backup.AutoConfigURL) {
      await runReg(['add', REG_INTERNET_SETTINGS, '/v', 'AutoConfigURL', '/t', 'REG_SZ', '/d', String(backup.AutoConfigURL), '/f']);
    } else {
      await runReg(['delete', REG_INTERNET_SETTINGS, '/v', 'AutoConfigURL', '/f']).catch(() => {});
    }

    fs.unlinkSync(proxyBackupPath);
    notifyWinINetRefresh();
    vpnStatus.systemProxyActive = false;
    addLog('app', 'info', `Restored previous Windows system proxy (${reason})`);
    return true;
  } catch (err) {
    addLog('app', 'error', `Failed to restore Windows system proxy: ${err.message}`);
    return false;
  }
}

function restoreWindowsSystemProxySync(reason = 'exit') {
  if (process.platform !== 'win32') return;
  if (!proxyBackupPath || !fs.existsSync(proxyBackupPath)) return;
  try {
    const backup = JSON.parse(fs.readFileSync(proxyBackupPath, 'utf8'));
    const enableVal = backup.ProxyEnable ? '1' : '0';
    runRegSync(['add', REG_INTERNET_SETTINGS, '/v', 'ProxyEnable', '/t', 'REG_DWORD', '/d', enableVal, '/f']);

    if (backup.ProxyServer) {
      runRegSync(['add', REG_INTERNET_SETTINGS, '/v', 'ProxyServer', '/t', 'REG_SZ', '/d', String(backup.ProxyServer), '/f']);
    } else {
      try {
        runRegSync(['delete', REG_INTERNET_SETTINGS, '/v', 'ProxyServer', '/f']);
      } catch (_) {}
    }

    if (backup.ProxyOverride) {
      runRegSync(['add', REG_INTERNET_SETTINGS, '/v', 'ProxyOverride', '/t', 'REG_SZ', '/d', String(backup.ProxyOverride), '/f']);
    } else {
      try {
        runRegSync(['delete', REG_INTERNET_SETTINGS, '/v', 'ProxyOverride', '/f']);
      } catch (_) {}
    }

    if (backup.AutoConfigURL) {
      runRegSync(['add', REG_INTERNET_SETTINGS, '/v', 'AutoConfigURL', '/t', 'REG_SZ', '/d', String(backup.AutoConfigURL), '/f']);
    } else {
      try {
        runRegSync(['delete', REG_INTERNET_SETTINGS, '/v', 'AutoConfigURL', '/f']);
      } catch (_) {}
    }

    fs.unlinkSync(proxyBackupPath);
    notifyWinINetRefreshSync();
  } catch (_) {
    // Best-effort sync restore on crash/exit/shutdown
  }
}

// ============================================================================
// NETWORK & GITHUB UPDATES (ArminDevA, REDIRECTS, windows-v* TAG PARSING)
// ============================================================================
function getLocalNetworkInfo() {
  const ifaces = os.networkInterfaces();
  let preferred = null;
  let fallback = null;

  for (const [name, addrs] of Object.entries(ifaces)) {
    if (!addrs) continue;
    for (const addr of addrs) {
      if (addr.family !== 'IPv4' || addr.internal) continue;
      if (addr.address.startsWith('169.254.')) continue;
      if (!fallback) fallback = { localIp: addr.address, ifaceName: name };
      if (!VIRTUAL_IFACE_RE.test(name)) {
        preferred = { localIp: addr.address, ifaceName: name };
        break;
      }
    }
    if (preferred) break;
  }

  const chosen = preferred || fallback || { localIp: '127.0.0.1', ifaceName: 'LAN' };
  return {
    localIp: chosen.localIp,
    ifaceName: chosen.ifaceName,
    dns: appState.settings.dnsServer || '1.1.1.1',
    socksPort: appState.settings.socksPort,
    httpPort: appState.settings.httpPort,
  };
}

function compareSemver(a, b) {
  const pa = String(a || '0.0.0')
    .replace(/^(?:windows-)?v/i, '')
    .split('-')[0]
    .split('.')
    .map((n) => parseInt(n, 10) || 0);
  const pb = String(b || '0.0.0')
    .replace(/^(?:windows-)?v/i, '')
    .split('-')[0]
    .split('.')
    .map((n) => parseInt(n, 10) || 0);
  for (let i = 0; i < 3; i++) {
    if ((pa[i] || 0) > (pb[i] || 0)) return 1;
    if ((pa[i] || 0) < (pb[i] || 0)) return -1;
  }
  return 0;
}

function extractWindowsReleaseVersion(tagName) {
  const m = String(tagName || '').trim().match(/^windows-v(\d+(?:\.\d+){1,2}(?:-[0-9A-Za-z.-]+)?)$/i);
  return m ? m[1] : null;
}

function httpsGetJsonWithRedirects(urlStr, { proxyPort = null, headers = {}, timeoutMs = 12000 } = {}, redirects = 0) {
  return new Promise((resolve, reject) => {
    const agent = proxyPort ? xrayCore.createProxiedHttpsAgent(proxyPort, timeoutMs) : undefined;
    const req = https.get(
      urlStr,
      { agent, headers, timeout: timeoutMs },
      (res) => {
        if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
          res.resume();
          if (redirects >= 5) {
            reject(new Error('Too many redirects from GitHub API'));
            return;
          }
          const next = new URL(res.headers.location, urlStr).toString();
          httpsGetJsonWithRedirects(next, { proxyPort, headers, timeoutMs }, redirects + 1).then(resolve, reject);
          return;
        }
        let body = '';
        res.setEncoding('utf8');
        res.on('data', (chunk) => {
          if (body.length < 1024 * 1024) body += chunk;
        });
        res.on('end', () => {
          if (res.statusCode !== 200) {
            reject(new Error(`GitHub API returned HTTP ${res.statusCode}`));
            return;
          }
          try {
            resolve(JSON.parse(body));
          } catch (err) {
            reject(new Error(`Failed to parse release metadata: ${err.message}`));
          }
        });
        res.on('error', reject);
      }
    );
    req.on('timeout', () => req.destroy(new Error('Update check timed out')));
    req.on('error', reject);
  });
}

async function checkGitHubUpdates() {
  const installedVersion = app.getVersion();
  const releasesUrl = `https://github.com/${GITHUB_OWNER}/${GITHUB_REPO}/releases`;
  const apiUrl = `https://api.github.com/repos/${GITHUB_OWNER}/${GITHUB_REPO}/releases?per_page=30`;
  const headers = {
    'User-Agent': `ArminNg-Windows/${installedVersion}`,
    Accept: 'application/vnd.github+json',
  };
  const proxyPort = getActiveProxyPort();

  try {
    let releases;
    try {
      releases = await httpsGetJsonWithRedirects(apiUrl, { proxyPort, headers, timeoutMs: 12000 });
    } catch (err) {
      if (proxyPort) {
        releases = await httpsGetJsonWithRedirects(apiUrl, { proxyPort: null, headers, timeoutMs: 12000 });
      } else {
        throw err;
      }
    }

    if (!Array.isArray(releases)) {
      return { ok: false, installedVersion, error: 'Unexpected GitHub releases response', releasesUrl };
    }

    // Match official Windows releases tagged `windows-v*` (ignoring drafts, prereleases, and Android tags)
    const winReleases = releases
      .filter((r) => r && !r.draft && !r.prerelease)
      .map((r) => ({ rel: r, version: extractWindowsReleaseVersion(r.tag_name) }))
      .filter((item) => Boolean(item.version));

    if (winReleases.length === 0) {
      return {
        ok: true,
        installedVersion,
        latestVersion: installedVersion,
        latestTag: `windows-v${installedVersion}`,
        hasUpdate: false,
        releaseUrl: releasesUrl,
        downloadUrl: releasesUrl,
        publishedAt: null,
        notes: '',
      };
    }

    winReleases.sort((a, b) => compareSemver(b.version, a.version));
    const best = winReleases[0];
    const rel = best.rel;
    const latestVersion = best.version;
    const hasUpdate = compareSemver(latestVersion, installedVersion) > 0;
    const assets = Array.isArray(rel.assets) ? rel.assets : [];
    const winAsset =
      assets.find((a) => /setup\.exe$/i.test(a.name || '')) ||
      assets.find((a) => /\.exe$/i.test(a.name || '')) ||
      null;

    return {
      ok: true,
      installedVersion,
      latestVersion,
      latestTag: String(rel.tag_name || `windows-v${latestVersion}`),
      hasUpdate,
      releaseUrl: rel.html_url || releasesUrl,
      downloadUrl: winAsset ? winAsset.browser_download_url : (rel.html_url || releasesUrl),
      publishedAt: rel.published_at || null,
      notes: (rel.body || '').slice(0, 600),
    };
  } catch (err) {
    return {
      ok: false,
      installedVersion,
      error: err && err.message ? err.message : String(err),
      releasesUrl,
    };
  }
}

// ============================================================================
// VPN CONNECT / DISCONNECT (CANCELLATION-SAFE + HONEST IN-TUNNEL VERIFICATION)
// ============================================================================
function pickTargetConfig(requestedId) {
  if (requestedId) {
    const found = appState.configs.find((c) => c.id === requestedId);
    if (found) return found;
  }
  if (appState.selectedConfigId) {
    const sel = appState.configs.find((c) => c.id === appState.selectedConfigId);
    if (sel) return sel;
  }
  const verified = appState.configs
    .filter((c) => c.verified && typeof c.pingMs === 'number' && c.pingMs > 0)
    .sort((a, b) => a.pingMs - b.pingMs);
  if (verified.length > 0) return verified[0];
  return appState.configs[0] || null;
}

function makeConfigSnapshot(cfg) {
  if (!cfg) return null;
  return {
    id: cfg.id,
    name: cfg.name,
    countryCode: cfg.countryCode,
    countryName: cfg.countryName,
    protocol: cfg.protocol,
    transport: cfg.transport,
    host: cfg.host,
    port: cfg.port,
  };
}

function updateVpnStatus(patch) {
  vpnStatus = { ...vpnStatus, ...patch };
  sendToRenderer('event:vpnStatus', vpnStatus);
  updateTrayMenu();
}

async function connectVpn(requestedConfigId) {
  if (vpnStatus.state === 'connecting') {
    return { ok: false, error: 'Connection attempt already in progress.' };
  }

  const target = pickTargetConfig(requestedConfigId);
  if (!target) {
    const msg = 'No server configs available. Add a subscription or paste a config link first.';
    updateVpnStatus({
      state: 'error',
      error: msg,
      configId: null,
      activeConfigSnapshot: null,
      pingMs: null,
      systemProxyActive: false,
    });
    addLog('app', 'warn', msg);
    return { ok: false, error: msg };
  }

  appState.selectedConfigId = target.id;
  emitState();

  // Cleanly stop any existing session first
  if (xrayManager.isRunning()) {
    await disconnectVpn(true);
  }

  const myAttempt = ++connectAttemptId;
  const controller = new AbortController();
  activeConnectController = controller;
  const isStale = () => myAttempt !== connectAttemptId || controller.signal.aborted;

  const snapshot = makeConfigSnapshot(target);
  const runSocksPort = appState.settings.socksPort;
  const runHttpPort = appState.settings.httpPort;

  updateVpnStatus({
    state: 'connecting',
    configId: target.id,
    activeConfigSnapshot: snapshot,
    pingMs: null,
    error: null,
    systemProxyActive: false,
    connectedAt: null,
  });
  addLog('app', 'info', `Connecting to ${target.name} (${target.protocol.toUpperCase()} · ${target.host}:${target.port})...`);

  try {
    // 1. Ensure Xray binary exists
    const xrayPath = await xrayManager.ensureBinary(
      (progress) => sendToRenderer('event:xrayDownload', progress),
      false,
      { signal: controller.signal }
    );
    sendToRenderer('event:xrayDownload', { stage: 'ready', percent: 100 });

    if (isStale()) return { ok: false, canceled: true };

    // 2. Build config & spawn Xray
    const cfgObj = xrayCore.buildXrayConfig(target, {
      socksPort: runSocksPort,
      httpPort: runHttpPort,
      allowLan: appState.settings.allowLan,
      bypassLan: appState.settings.bypassLan,
      dnsServer: appState.settings.dnsServer,
    });

    await xrayManager.start(cfgObj, runSocksPort, controller.signal);

    if (isStale()) {
      await xrayManager.stop().catch(() => {});
      return { ok: false, canceled: true };
    }

    // 3. Honest in-tunnel HTTPS probe through SOCKS5 proxy before claiming Connected
    const probeUrl = appState.settings.scanTestUrl || 'https://www.gstatic.com/generate_204';
    addLog('app', 'info', `Verifying live tunnel via SOCKS5 127.0.0.1:${runSocksPort} -> ${probeUrl}`);

    const probeResult = await scannerCore.probeThroughSocks5({
      socksHost: '127.0.0.1',
      socksPort: runSocksPort,
      testUrl: probeUrl,
      timeoutMs: Math.max(appState.settings.scanTimeoutMs || 5000, 7000),
      signal: controller.signal,
    });

    if (isStale()) {
      await xrayManager.stop().catch(() => {});
      return { ok: false, canceled: true };
    }

    if (!probeResult.ok) {
      throw new Error(`Tunnel verification failed: ${probeResult.error}`);
    }

    if (!xrayManager.isRunning()) {
      throw new Error('Xray process exited right after startup.');
    }

    activeSocksPort = runSocksPort;
    activeHttpPort = runHttpPort;

    // 4. Enable Windows System Proxy if enabled
    let proxyActive = false;
    if (appState.settings.systemProxy) {
      proxyActive = await enableWindowsSystemProxy(runHttpPort);
    }

    if (isStale()) {
      await xrayManager.stop().catch(() => {});
      await restoreWindowsSystemProxy('connect-cancelled').catch(() => {});
      return { ok: false, canceled: true };
    }

    // 5. Update node's verified ping & emit honest Connected state
    target.pingMs = probeResult.latencyMs;
    target.verified = true;
    target.lastTestedAt = Date.now();
    emitState();

    updateVpnStatus({
      state: 'connected',
      configId: target.id,
      activeConfigSnapshot: snapshot,
      pingMs: probeResult.latencyMs,
      error: null,
      systemProxyActive: proxyActive,
      connectedAt: Date.now(),
    });
    addLog('app', 'info', `Connected! In-tunnel HTTPS probe succeeded in ${probeResult.latencyMs}ms (HTTP ${probeResult.statusCode}).`);
    return { ok: true, configId: target.id, pingMs: probeResult.latencyMs, xrayPath };
  } catch (err) {
    if (isStale()) {
      await xrayManager.stop().catch(() => {});
      await restoreWindowsSystemProxy('connect-cancelled').catch(() => {});
      return { ok: false, canceled: true };
    }

    const message = err && err.message ? err.message : String(err);
    addLog('app', 'error', `Connect failed: ${message}`);
    await xrayManager.stop().catch(() => {});
    await restoreWindowsSystemProxy('connect-failed').catch(() => {});
    updateVpnStatus({
      state: 'error',
      configId: target.id,
      activeConfigSnapshot: snapshot,
      pingMs: null,
      error: message,
      systemProxyActive: false,
      connectedAt: null,
    });
    return { ok: false, error: message };
  } finally {
    if (activeConnectController === controller) {
      activeConnectController = null;
    }
  }
}

async function disconnectVpn(silent = false) {
  connectAttemptId++;
  if (activeConnectController) {
    activeConnectController.abort();
    activeConnectController = null;
  }

  try {
    await xrayManager.stop();
  } catch (err) {
    addLog('app', 'warn', `Error stopping Xray: ${err.message}`);
  }
  await restoreWindowsSystemProxy('disconnect');
  updateVpnStatus({
    state: 'disconnected',
    activeConfigSnapshot: null,
    pingMs: null,
    error: null,
    systemProxyActive: false,
    connectedAt: null,
  });
  if (!silent) {
    addLog('app', 'info', 'Disconnected.');
  }
  emitState();
  return { ok: true };
}

// ============================================================================
// WINDOW & TRAY (DISPLAY-SAFE CLAMPING + LOCALIZED TRAY + STATE BADGE)
// ============================================================================
function createMainWindow() {
  const workArea = screen.getPrimaryDisplay().workAreaSize;
  const initWidth = Math.min(420, Math.max(360, workArea.width - 24));
  const initHeight = Math.min(860, Math.max(580, workArea.height - 28));
  const minHeight = Math.min(620, Math.max(520, workArea.height - 40));

  mainWindow = new BrowserWindow({
    width: initWidth,
    height: initHeight,
    minWidth: 360,
    minHeight,
    frame: false,
    titleBarStyle: 'hidden',
    backgroundColor: '#050507',
    icon: loadAppWindowIcon(),
    show: false,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webSecurity: true,
      allowRunningInsecureContent: false,
      devTools: !app.isPackaged,
    },
  });

  mainWindow.loadFile(path.join(__dirname, 'renderer', 'index.html'));

  mainWindow.once('ready-to-show', () => {
    mainWindow.show();
    sendToRenderer('event:windowState', { maximized: mainWindow.isMaximized() });
  });

  mainWindow.on('maximize', () => {
    sendToRenderer('event:windowState', { maximized: true });
  });

  mainWindow.on('unmaximize', () => {
    sendToRenderer('event:windowState', { maximized: false });
  });

  // Windows shutdown/logoff hook (SIGINT/SIGTERM do not fire on Windows reboot)
  mainWindow.on('session-end', () => {
    isQuitting = true;
    abortAllScans();
    if (xrayManager) xrayManager.stopSync();
    restoreWindowsSystemProxySync('session-end');
    flushStateSync();
  });

  mainWindow.on('close', (event) => {
    if (!isQuitting && appState.settings.minimizeToTray) {
      event.preventDefault();
      mainWindow.hide();
      return;
    }
  });

  mainWindow.on('closed', () => {
    mainWindow = null;
  });

  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https?:\/\//i.test(url)) {
      shell.openExternal(url);
    }
    return { action: 'deny' };
  });
}

function getTrayStrings() {
  if (appState.settings.language === 'fa') {
    return {
      connected: 'متصل',
      connecting: 'در حال اتصال…',
      disconnected: 'متصل نیست',
      error: 'اتصال ناموفق',
      active: 'فعال',
      open: 'باز کردن ArminNg',
      connect: 'اتصال',
      disconnect: 'قطع اتصال',
      quit: 'خروج از ArminNg',
    };
  }
  return {
    connected: 'Connected',
    connecting: 'Connecting…',
    disconnected: 'Not connected',
    error: 'Connection failed',
    active: 'Active',
    open: 'Open ArminNg',
    connect: 'Connect',
    disconnect: 'Disconnect',
    quit: 'Quit ArminNg',
  };
}

function createTray() {
  tray = new Tray(createArminIcon(32, null));
  tray.setToolTip('ArminNg for Windows');
  tray.on('click', () => {
    if (!mainWindow) {
      createMainWindow();
    } else if (mainWindow.isVisible()) {
      mainWindow.focus();
    } else {
      mainWindow.show();
      mainWindow.focus();
    }
  });
  updateTrayMenu();
}

function updateTrayMenu() {
  if (!tray || tray.isDestroyed()) return;
  const s = getTrayStrings();
  const connected = vpnStatus.state === 'connected';
  const connecting = vpnStatus.state === 'connecting';
  const errored = vpnStatus.state === 'error';

  const target =
    appState.configs.find((c) => c.id === vpnStatus.configId) ||
    vpnStatus.activeConfigSnapshot;

  const statusLine = connected
    ? `${s.connected}: ${target ? target.name : s.active} (${vpnStatus.pingMs || '--'}ms)`
    : connecting
      ? s.connecting
      : errored
        ? s.error
        : s.disconnected;

  const badge = connected ? 'connected' : connecting ? 'connecting' : errored ? 'error' : null;
  try {
    tray.setImage(createArminIcon(32, badge));
  } catch (_) {}

  const menu = Menu.buildFromTemplate([
    { label: statusLine, enabled: false },
    { type: 'separator' },
    {
      label: s.open,
      click: () => {
        if (!mainWindow) createMainWindow();
        else {
          mainWindow.show();
          mainWindow.focus();
        }
      },
    },
    {
      label: connected || connecting ? s.disconnect : s.connect,
      click: () => {
        if (connected || connecting) {
          disconnectVpn();
        } else {
          connectVpn();
        }
      },
    },
    { type: 'separator' },
    {
      label: s.quit,
      click: async () => {
        isQuitting = true;
        await disconnectVpn(true);
        app.quit();
      },
    },
  ]);

  tray.setContextMenu(menu);
  tray.setToolTip(`ArminNg — ${statusLine}`);
}

function abortAllScans() {
  if (activeScanController) {
    activeScanController.abort();
    activeScanController = null;
  }
  for (const ctrl of activeSingleScanControllers.values()) {
    try {
      ctrl.abort();
    } catch (_) {}
  }
  activeSingleScanControllers.clear();
}

// ============================================================================
// IPC HANDLERS
// ============================================================================
function registerIpc() {
  ipcMain.handle('win:minimize', () => {
    if (mainWindow) mainWindow.minimize();
  });

  ipcMain.handle('win:maximize', () => {
    if (!mainWindow) return false;
    if (mainWindow.isMaximized()) {
      mainWindow.unmaximize();
      return false;
    }
    mainWindow.maximize();
    return true;
  });

  ipcMain.handle('win:close', () => {
    if (!mainWindow) return;
    if (appState.settings.minimizeToTray) {
      mainWindow.hide();
    } else {
      isQuitting = true;
      app.quit();
    }
  });

  ipcMain.handle('app:openExternal', async (_e, url) => {
    if (typeof url === 'string' && /^https?:\/\//i.test(url)) {
      await shell.openExternal(url);
      return true;
    }
    return false;
  });

  ipcMain.handle('app:openDataDir', async () => {
    await shell.openPath(app.getPath('userData'));
    return true;
  });

  ipcMain.handle('state:get', () => getPublicState());

  ipcMain.handle('net:info', () => getLocalNetworkInfo());

  ipcMain.handle('app:info', () => ({
    version: app.getVersion(),
    electron: process.versions.electron,
    node: process.versions.node,
    platform: process.platform,
    arch: process.arch,
    xrayInstalled: xrayManager.hasBinary(),
    xrayPath: xrayManager.getBinaryPath(),
    userData: app.getPath('userData'),
  }));

  ipcMain.handle('settings:update', async (_e, patch) => {
    if (!patch || typeof patch !== 'object') {
      return { ok: true, settings: appState.settings };
    }
    const prev = { ...appState.settings };
    const next = { ...appState.settings };

    if (['obsidian', 'paper', 'system'].includes(patch.theme)) next.theme = patch.theme;
    if (['materialYou', 'blue', 'emerald', 'violet', 'rose'].includes(patch.accent)) next.accent = patch.accent;
    if (['en', 'fa'].includes(patch.language)) next.language = patch.language;
    if (typeof patch.systemProxy === 'boolean') next.systemProxy = patch.systemProxy;
    if (typeof patch.minimizeToTray === 'boolean') next.minimizeToTray = patch.minimizeToTray;
    if (typeof patch.allowLan === 'boolean') next.allowLan = patch.allowLan;
    if (typeof patch.bypassLan === 'boolean') next.bypassLan = patch.bypassLan;

    if (patch.socksPort !== undefined) next.socksPort = clampInt(patch.socksPort, 1024, 65530, next.socksPort);
    if (patch.httpPort !== undefined) next.httpPort = clampInt(patch.httpPort, 1024, 65530, next.httpPort);
    if (next.socksPort === next.httpPort) {
      return { ok: false, error: 'SOCKS5 port and HTTP port must be different.', settings: appState.settings };
    }

    if (patch.dnsServer !== undefined) {
      const trimmedDns = String(patch.dnsServer || '').trim();
      if (!isValidDnsServer(trimmedDns)) {
        return { ok: false, error: 'Invalid DNS server address.', settings: appState.settings };
      }
      next.dnsServer = trimmedDns;
    }

    if (['https', 'tcp'].includes(patch.scanMethod)) next.scanMethod = patch.scanMethod;
    if (['warm', 'cold'].includes(patch.scanMode)) next.scanMode = patch.scanMode;
    if (patch.scanConcurrency !== undefined) {
      next.scanConcurrency = clampInt(patch.scanConcurrency, 1, 32, next.scanConcurrency);
    }
    if (patch.scanTimeoutMs !== undefined) {
      next.scanTimeoutMs = clampInt(patch.scanTimeoutMs, 1500, 15000, next.scanTimeoutMs);
    }
    if (patch.scanTestUrl !== undefined) {
      const urlTrim = String(patch.scanTestUrl || '').trim();
      if (!/^https:\/\/[^\s]+$/i.test(urlTrim)) {
        return { ok: false, error: 'Probe URL must start with https://', settings: appState.settings };
      }
      next.scanTestUrl = urlTrim;
    }

    appState.settings = next;

    const xrayConfigChanged =
      prev.socksPort !== next.socksPort ||
      prev.httpPort !== next.httpPort ||
      prev.allowLan !== next.allowLan ||
      prev.bypassLan !== next.bypassLan ||
      prev.dnsServer !== next.dnsServer;

    let warning = null;

    if (vpnStatus.state === 'connected') {
      if (xrayConfigChanged) {
        // Reconnect cleanly so Xray ports/routing and Windows System Proxy never desync
        addLog('app', 'info', 'Xray network settings changed while connected — reconnecting to apply...');
        const reconnectId = vpnStatus.configId;
        emitState();
        updateTrayMenu();
        const reconRes = await connectVpn(reconnectId);
        return { ok: reconRes.ok, settings: appState.settings, reconnected: true, error: reconRes.error || null };
      }

      if (prev.systemProxy !== next.systemProxy) {
        try {
          if (next.systemProxy) {
            const ok = await enableWindowsSystemProxy(activeHttpPort);
            updateVpnStatus({ systemProxyActive: ok });
          } else {
            await restoreWindowsSystemProxy('toggle-off');
            updateVpnStatus({ systemProxyActive: false });
          }
        } catch (err) {
          // Roll back desired state if registry update failed
          appState.settings.systemProxy = prev.systemProxy;
          warning = err && err.message ? err.message : 'Could not change Windows system proxy';
          addLog('app', 'error', `Live system proxy toggle failed: ${warning}`);
        }
      }
    }

    if (prev.language !== next.language) {
      updateTrayMenu();
    }

    emitState();
    return { ok: !warning, settings: appState.settings, error: warning };
  });

  ipcMain.handle('vpn:connect', async (_e, configId) => connectVpn(configId || null));
  ipcMain.handle('vpn:disconnect', async () => disconnectVpn(false));

  ipcMain.handle('config:select', (_e, configId) => {
    appState.selectedConfigId = configId || null;
    emitState();
    return { ok: true };
  });

  ipcMain.handle('proxy:restore', async () => {
    const restored = await restoreWindowsSystemProxy('manual-restore', { forceClearSelfProxy: true });
    emitState();
    return { ok: true, restored };
  });

  ipcMain.handle('xray:ensure', async (_e, forceRedownload) => {
    const force = Boolean(forceRedownload);
    const wasConnected = vpnStatus.state === 'connected';
    const prevConfigId = vpnStatus.configId;

    try {
      if (force) {
        abortAllScans();
        if (xrayManager.isRunning()) {
          addLog('app', 'info', 'Stopping active Xray session before updating Xray-core binary...');
          await disconnectVpn(true);
        }
      }

      const bin = await xrayManager.ensureBinary(
        (progress) => sendToRenderer('event:xrayDownload', progress),
        force,
        { proxyPort: getActiveProxyPort() }
      );
      sendToRenderer('event:xrayDownload', { stage: 'ready', percent: 100 });

      if (force && wasConnected && prevConfigId) {
        addLog('app', 'info', 'Reconnecting after Xray-core update...');
        await connectVpn(prevConfigId);
      }

      return { ok: true, path: bin };
    } catch (err) {
      const msg = err && err.message ? err.message : String(err);
      sendToRenderer('event:xrayDownload', { stage: 'error', percent: 0, message: msg });
      addLog('app', 'error', `Xray download failed: ${msg}`);
      return { ok: false, error: msg };
    }
  });

  // Sources & Configs
  ipcMain.handle('source:addSub', async (_e, { name, url }) => {
    try {
      const cleanUrl = configsCore.validateSubscriptionUrl(url);
      const duplicate = appState.sources.find((s) => s.type === 'sub' && s.url === cleanUrl);
      if (duplicate) {
        return { ok: false, error: `Subscription already exists ("${duplicate.name}").` };
      }

      const sourceName = (name || '').trim() || configsCore.inferSourceName(cleanUrl);
      addLog('app', 'info', `Fetching subscription "${sourceName}" from ${cleanUrl}...`);

      const body = await configsCore.fetchSubscription(cleanUrl, { proxyPort: getActiveProxyPort() });
      const sourceId = configsCore.makeId('src');
      const parsedNodes = configsCore.parseSubscriptionContent(body, sourceId);

      if (parsedNodes.length === 0) {
        return { ok: false, error: 'Subscription downloaded, but no supported vmess/vless/trojan/ss/hysteria2 configs were found.' };
      }

      const source = {
        id: sourceId,
        name: sourceName,
        type: 'sub',
        url: cleanUrl,
        updatedAt: Date.now(),
        lastError: null,
      };
      appState.sources.unshift(source);
      appState.configs.push(...parsedNodes);
      if (!appState.selectedConfigId && parsedNodes[0]) {
        appState.selectedConfigId = parsedNodes[0].id;
      }
      emitState();
      addLog('app', 'info', `Added subscription "${sourceName}" with ${parsedNodes.length} configs.`);
      return { ok: true, source, count: parsedNodes.length };
    } catch (err) {
      const msg = err && err.message ? err.message : String(err);
      addLog('app', 'error', `Add subscription failed: ${msg}`);
      return { ok: false, error: msg };
    }
  });

  ipcMain.handle('source:importFile', async () => {
    try {
      const res = await dialog.showOpenDialog(mainWindow, {
        title: 'Import Configs (.txt, .json, .yaml, .yml)',
        properties: ['openFile'],
        filters: [
          { name: 'Config Files', extensions: ['txt', 'json', 'yaml', 'yml', 'conf'] },
          { name: 'All Files', extensions: ['*'] },
        ],
      });
      if (res.canceled || !res.filePaths || !res.filePaths[0]) {
        return { ok: false, canceled: true };
      }
      const filePath = res.filePaths[0];
      const stat = fs.statSync(filePath);
      if (stat.size > MAX_IMPORT_BYTES) {
        return { ok: false, error: `File exceeds 10 MB safety limit (${Math.round(stat.size / 1024 / 1024)} MB).` };
      }
      const content = fs.readFileSync(filePath, 'utf8');
      const sourceId = configsCore.makeId('src');
      const parsedNodes = configsCore.parseSubscriptionContent(content, sourceId);
      if (parsedNodes.length === 0) {
        return { ok: false, error: 'No supported proxy configs found in that file.' };
      }
      const baseName = path.basename(filePath, path.extname(filePath));
      const ext = path.extname(filePath).replace('.', '').toUpperCase() || 'FILE';
      const source = {
        id: sourceId,
        name: baseName,
        type: 'file',
        badge: ext,
        url: filePath,
        updatedAt: Date.now(),
        lastError: null,
      };
      appState.sources.unshift(source);
      appState.configs.push(...parsedNodes);
      if (!appState.selectedConfigId && parsedNodes[0]) {
        appState.selectedConfigId = parsedNodes[0].id;
      }
      emitState();
      addLog('app', 'info', `Imported ${parsedNodes.length} configs from ${path.basename(filePath)}.`);
      return { ok: true, source, count: parsedNodes.length };
    } catch (err) {
      const msg = err && err.message ? err.message : String(err);
      addLog('app', 'error', `File import failed: ${msg}`);
      return { ok: false, error: msg };
    }
  });

  ipcMain.handle('source:addManual', async (_e, rawText) => {
    try {
      const text = String(rawText || '').trim();
      if (!text) return { ok: false, error: 'Paste at least one config link.' };
      let manualSource = appState.sources.find((s) => s.type === 'manual');
      if (!manualSource) {
        manualSource = {
          id: configsCore.makeId('src'),
          name: 'Manual',
          type: 'manual',
          badge: 'URI',
          url: '',
          updatedAt: Date.now(),
          lastError: null,
        };
        appState.sources.unshift(manualSource);
      }

      const parsedNodes = configsCore.parseSubscriptionContent(text, manualSource.id);
      if (parsedNodes.length === 0) {
        return { ok: false, error: 'Could not parse any valid vmess://, vless://, trojan://, ss://, or hy2:// link.' };
      }
      manualSource.updatedAt = Date.now();
      appState.configs.unshift(...parsedNodes);
      if (!appState.selectedConfigId && parsedNodes[0]) {
        appState.selectedConfigId = parsedNodes[0].id;
      }
      emitState();
      addLog('app', 'info', `Added ${parsedNodes.length} manual config(s).`);
      return { ok: true, count: parsedNodes.length, firstId: parsedNodes[0].id };
    } catch (err) {
      return { ok: false, error: err.message };
    }
  });

  ipcMain.handle('source:rename', (_e, { sourceId, name }) => {
    const clean = String(name || '').trim();
    if (!clean) return { ok: false, error: 'Name cannot be empty.' };
    const src = appState.sources.find((s) => s.id === sourceId);
    if (!src) return { ok: false, error: 'Source not found.' };
    src.name = clean.slice(0, 60);
    emitState();
    return { ok: true };
  });

  ipcMain.handle('source:refresh', async (_e, sourceId) => {
    const src = appState.sources.find((s) => s.id === sourceId);
    if (!src) return { ok: false, error: 'Source not found.' };
    if (src.type !== 'sub' || !src.url) {
      return { ok: false, error: 'Only URL subscriptions can be refreshed.' };
    }
    return refreshSingleSource(src);
  });

  ipcMain.handle('source:refreshAll', async () => {
    const subs = appState.sources.filter((s) => s.type === 'sub' && s.url);
    if (subs.length === 0) {
      return { ok: true, refreshed: 0, errors: [] };
    }
    let refreshed = 0;
    const errors = [];
    for (const sub of subs) {
      const r = await refreshSingleSource(sub);
      if (r.ok) refreshed++;
      else errors.push(`${sub.name}: ${r.error}`);
    }
    return { ok: errors.length === 0, refreshed, errors };
  });

  ipcMain.handle('source:delete', async (_e, sourceId) => {
    const removedIds = new Set(appState.configs.filter((c) => c.sourceId === sourceId).map((c) => c.id));
    appState.sources = appState.sources.filter((s) => s.id !== sourceId);
    appState.configs = appState.configs.filter((c) => c.sourceId !== sourceId);
    if (removedIds.has(appState.selectedConfigId)) {
      appState.selectedConfigId = appState.configs[0] ? appState.configs[0].id : null;
    }
    if (removedIds.has(vpnStatus.configId) && vpnStatus.state !== 'disconnected') {
      await disconnectVpn(false);
    }
    emitState();
    addLog('app', 'info', `Deleted source and ${removedIds.size} configs.`);
    return { ok: true };
  });

  ipcMain.handle('config:delete', async (_e, configId) => {
    appState.configs = appState.configs.filter((c) => c.id !== configId);
    if (appState.selectedConfigId === configId) {
      appState.selectedConfigId = appState.configs[0] ? appState.configs[0].id : null;
    }
    if (vpnStatus.configId === configId && vpnStatus.state !== 'disconnected') {
      await disconnectVpn(false);
    }
    emitState();
    return { ok: true };
  });

  ipcMain.handle('country:togglePin', (_e, countryCode) => {
    const cc = String(countryCode || '').toUpperCase();
    if (!cc) return { ok: false };
    const idx = appState.pinnedCountries.indexOf(cc);
    if (idx >= 0) appState.pinnedCountries.splice(idx, 1);
    else appState.pinnedCountries.push(cc);
    emitState();
    return { ok: true, pinnedCountries: appState.pinnedCountries };
  });

  // Scanner
  ipcMain.handle('scan:start', async (_e, filter) => {
    if (scanState.running) {
      return { ok: false, error: 'A scan is already running.' };
    }

    let targets = appState.configs;
    if (filter && filter.sourceId) {
      targets = targets.filter((c) => c.sourceId === filter.sourceId);
    }
    if (filter && filter.countryCode) {
      targets = targets.filter((c) => c.countryCode === filter.countryCode);
    }
    if (targets.length === 0) {
      return { ok: false, error: 'No configs to scan.' };
    }

    let xrayBinPath = null;
    if (appState.settings.scanMethod === 'https') {
      try {
        xrayBinPath = await xrayManager.ensureBinary(
          (progress) => sendToRenderer('event:xrayDownload', progress),
          false,
          { proxyPort: getActiveProxyPort() }
        );
        sendToRenderer('event:xrayDownload', { stage: 'ready', percent: 100 });
      } catch (err) {
        const msg = `Cannot run HTTPS scan without Xray-core: ${err.message}`;
        addLog('app', 'error', msg);
        return { ok: false, error: msg };
      }
    }

    activeScanController = new AbortController();
    scanState = {
      running: true,
      completed: 0,
      total: targets.length,
      verified: 0,
      currentId: null,
    };
    sendToRenderer('event:scanProgress', { ...scanState });
    addLog(
      'app',
      'info',
      `Starting ${appState.settings.scanMethod.toUpperCase()} (${appState.settings.scanMode}) scan of ${targets.length} configs (concurrency ${appState.settings.scanConcurrency})...`
    );

    const byId = new Map(appState.configs.map((c) => [c.id, c]));
    let lastPushAt = 0;

    try {
      await scannerCore.scanConfigs(targets, {
        method: appState.settings.scanMethod,
        mode: appState.settings.scanMode,
        concurrency: appState.settings.scanConcurrency,
        timeoutMs: appState.settings.scanTimeoutMs,
        testUrl: appState.settings.scanTestUrl,
        xrayBinPath,
        tempDir: path.join(app.getPath('userData'), 'scan-tmp'),
        signal: activeScanController.signal,
        onResult: (res) => {
          const cfg = byId.get(res.configId);
          if (cfg) {
            cfg.verified = Boolean(res.ok);
            cfg.pingMs = res.ok ? res.latencyMs : null;
            cfg.lastTestedAt = Date.now();
          }
          scanState.completed++;
          if (res.ok) scanState.verified++;
          scanState.currentId = res.configId;
          sendToRenderer('event:scanProgress', { ...scanState });

          const now = Date.now();
          if (now - lastPushAt >= 650 || scanState.completed === scanState.total) {
            lastPushAt = now;
            sendToRenderer('event:stateUpdated', getPublicState());
          }
        },
        onLog: (lvl, msg) => addLog('app', lvl, msg),
      });
    } finally {
      scanState.running = false;
      scanState.currentId = null;
      activeScanController = null;
      emitState();
      sendToRenderer('event:scanProgress', { ...scanState });
      addLog('app', 'info', `Scan finished: ${scanState.verified}/${scanState.total} verified.`);
    }

    return { ok: true, verified: scanState.verified, total: scanState.total };
  });

  ipcMain.handle('scan:single', async (_e, configId) => {
    if (scanState.running) {
      return { ok: false, error: 'A batch scan is currently running.' };
    }
    if (activeSingleScanControllers.has(configId)) {
      return { ok: false, error: 'Already testing this node.' };
    }

    const cfg = appState.configs.find((c) => c.id === configId);
    if (!cfg) return { ok: false, error: 'Config not found.' };

    let xrayBinPath = null;
    if (appState.settings.scanMethod === 'https') {
      try {
        xrayBinPath = await xrayManager.ensureBinary(
          (progress) => sendToRenderer('event:xrayDownload', progress),
          false,
          { proxyPort: getActiveProxyPort() }
        );
        sendToRenderer('event:xrayDownload', { stage: 'ready', percent: 100 });
      } catch (err) {
        return { ok: false, error: err.message };
      }
    }

    const controller = new AbortController();
    activeSingleScanControllers.set(configId, controller);

    let result = { ok: false, latencyMs: null, error: 'No result' };
    try {
      await scannerCore.scanConfigs([cfg], {
        method: appState.settings.scanMethod,
        mode: appState.settings.scanMode,
        concurrency: 1,
        timeoutMs: appState.settings.scanTimeoutMs,
        testUrl: appState.settings.scanTestUrl,
        xrayBinPath,
        tempDir: path.join(app.getPath('userData'), 'scan-tmp'),
        signal: controller.signal,
        onResult: (r) => {
          result = r;
          cfg.verified = Boolean(r.ok);
          cfg.pingMs = r.ok ? r.latencyMs : null;
          cfg.lastTestedAt = Date.now();
        },
        onLog: (lvl, msg) => addLog('app', lvl, msg),
      });
    } finally {
      activeSingleScanControllers.delete(configId);
    }

    emitState();
    return result;
  });

  ipcMain.handle('scan:stop', () => {
    if (activeScanController) {
      activeScanController.abort();
      addLog('app', 'info', 'Scan cancelled by user.');
    }
    return { ok: true };
  });

  // Logs & Updates
  ipcMain.handle('logs:get', () => logs);
  ipcMain.handle('logs:clear', () => {
    logs.length = 0;
    return { ok: true };
  });

  ipcMain.handle('app:checkUpdates', async () => {
    addLog('app', 'info', 'Checking GitHub Releases for Windows updates...');
    const res = await checkGitHubUpdates();
    if (res.ok) {
      addLog('app', 'info', `Latest Windows release: v${res.latestVersion} (installed: v${res.installedVersion})`);
    } else {
      addLog('app', 'warn', `Update check failed: ${res.error}`);
    }
    return res;
  });
}

async function refreshSingleSource(src) {
  try {
    const cleanUrl = configsCore.validateSubscriptionUrl(src.url);
    const body = await configsCore.fetchSubscription(cleanUrl, { proxyPort: getActiveProxyPort() });
    const newNodes = configsCore.parseSubscriptionContent(body, src.id);
    if (newNodes.length === 0) {
      src.lastError = 'No valid configs in response';
      emitState();
      return { ok: false, error: src.lastError };
    }

    // Preserve previous ping metrics for matching raw URIs
    const oldByRaw = new Map(
      appState.configs.filter((c) => c.sourceId === src.id).map((c) => [c.raw, c])
    );
    for (const node of newNodes) {
      const prev = oldByRaw.get(node.raw);
      if (prev) {
        node.id = prev.id;
        node.pingMs = prev.pingMs;
        node.verified = prev.verified;
        node.lastTestedAt = prev.lastTestedAt;
      }
    }

    appState.configs = appState.configs.filter((c) => c.sourceId !== src.id).concat(newNodes);

    // Reconcile selectedConfigId if its node was removed by the refresh
    if (appState.selectedConfigId && !appState.configs.some((c) => c.id === appState.selectedConfigId)) {
      appState.selectedConfigId = appState.configs[0] ? appState.configs[0].id : null;
    }

    src.updatedAt = Date.now();
    src.lastError = null;
    emitState();
    updateTrayMenu();
    addLog('app', 'info', `Refreshed "${src.name}": ${newNodes.length} configs.`);
    return { ok: true, count: newNodes.length };
  } catch (err) {
    const msg = err && err.message ? err.message : String(err);
    src.lastError = msg;
    emitState();
    addLog('app', 'error', `Refresh "${src.name}" failed: ${msg}`);
    return { ok: false, error: msg };
  }
}

// ============================================================================
// APP LIFECYCLE & CRASH-SAFE PROXY RESTORE
// ============================================================================
const gotLock = app.requestSingleInstanceLock();
if (!gotLock) {
  app.quit();
} else {
  app.on('second-instance', () => {
    if (mainWindow) {
      if (mainWindow.isMinimized()) mainWindow.restore();
      mainWindow.show();
      mainWindow.focus();
    }
  });

  app.whenReady().then(async () => {
    const userData = app.getPath('userData');
    statePath = path.join(userData, 'state.json');
    proxyBackupPath = path.join(userData, 'proxy-backup.json');

    // Clean any orphaned scanner temp files from prior crashes
    scannerCore.cleanupStaleScanFiles(path.join(userData, 'scan-tmp'));

    // Crash recovery: if a proxy backup was left behind, restore Windows proxy immediately
    if (fs.existsSync(proxyBackupPath)) {
      addLog('app', 'warn', 'Detected leftover system proxy state from an unclean exit — restoring previous Windows proxy...');
      await restoreWindowsSystemProxy('crash-recovery');
    }

    loadState();
    activeSocksPort = appState.settings.socksPort;
    activeHttpPort = appState.settings.httpPort;

    xrayManager = new xrayCore.XrayManager(path.join(userData, 'xray'), {
      onLog: (level, line) => addLog('xray', level, line),
      onUnexpectedExit: async (code, signal) => {
        if (vpnStatus.state === 'connected' || vpnStatus.state === 'connecting') {
          addLog('xray', 'error', `Xray exited unexpectedly (code=${code}, signal=${signal})`);
          await restoreWindowsSystemProxy('xray-crash');
          updateVpnStatus({
            state: 'error',
            pingMs: null,
            error: `Xray core exited unexpectedly (code ${code ?? 'unknown'})`,
            systemProxyActive: false,
            connectedAt: null,
          });
        }
      },
    });

    registerIpc();
    createMainWindow();
    createTray();

    nativeTheme.on('updated', () => {
      sendToRenderer('event:systemTheme', { dark: nativeTheme.shouldUseDarkColors });
    });

    powerMonitor.on('shutdown', () => {
      isQuitting = true;
      abortAllScans();
      if (xrayManager) xrayManager.stopSync();
      restoreWindowsSystemProxySync('power-shutdown');
      flushStateSync();
    });

    addLog('app', 'info', `ArminNg v${app.getVersion()} ready on ${process.platform} (${process.arch}).`);
  });

  app.on('before-quit', () => {
    isQuitting = true;
    connectAttemptId++;
    if (activeConnectController) activeConnectController.abort();
    abortAllScans();
    if (xrayManager) xrayManager.stopSync();
    restoreWindowsSystemProxySync('before-quit');
    flushStateSync();
    if (tray && !tray.isDestroyed()) {
      tray.destroy();
      tray = null;
    }
  });

  app.on('window-all-closed', () => {
    if (!appState.settings.minimizeToTray || isQuitting) {
      app.quit();
    }
  });

  process.on('SIGINT', () => {
    isQuitting = true;
    abortAllScans();
    if (xrayManager) xrayManager.stopSync();
    restoreWindowsSystemProxySync('SIGINT');
    flushStateSync();
    if (tray && !tray.isDestroyed()) tray.destroy();
    process.exit(0);
  });

  process.on('SIGTERM', () => {
    isQuitting = true;
    abortAllScans();
    if (xrayManager) xrayManager.stopSync();
    restoreWindowsSystemProxySync('SIGTERM');
    flushStateSync();
    if (tray && !tray.isDestroyed()) tray.destroy();
    process.exit(0);
  });

  process.on('uncaughtException', (err) => {
    try {
      abortAllScans();
      if (xrayManager) xrayManager.stopSync();
      restoreWindowsSystemProxySync('uncaughtException');
      flushStateSync();
      addLog('app', 'error', `Uncaught error: ${err && err.message ? err.message : String(err)}`);
      if (vpnStatus.state !== 'disconnected') {
        updateVpnStatus({
          state: 'error',
          pingMs: null,
          error: err && err.message ? err.message : 'Unexpected internal error',
          systemProxyActive: false,
          connectedAt: null,
        });
      }
    } catch (_) {}
    console.error('[ArminNg] Uncaught exception:', err);
  });
}