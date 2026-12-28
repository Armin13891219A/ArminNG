'use strict';

const fs = require('fs');
const path = require('path');
const net = require('net');
const https = require('https');
const { spawn, execFile } = require('child_process');

const XRAY_REPO = 'XTLS/Xray-core';
const MAX_XRAY_ZIP_BYTES = 100 * 1024 * 1024; // 100 MB safety cap

// ============================================================================
// BUILD XRAY OUTBOUND & FULL CONFIG JSON
// ============================================================================
function buildStreamSettings(p, defaultTls = 'none') {
  const network = (p.network || 'tcp').toLowerCase();
  const security = (p.security || p.tls || defaultTls).toLowerCase();

  const stream = {
    network: network === 'h2' ? 'http' : network,
    security: security === 'tls' || security === 'reality' ? security : 'none',
  };

  if (stream.security === 'tls') {
    stream.tlsSettings = {
      serverName: p.sni || p.host || undefined,
      allowInsecure: Boolean(p.allowInsecure),
      alpn: Array.isArray(p.alpn) && p.alpn.length > 0 ? p.alpn : undefined,
      fingerprint: p.fingerprint || 'chrome',
    };
  } else if (stream.security === 'reality') {
    stream.realitySettings = {
      serverName: p.sni || p.host || '',
      fingerprint: p.fingerprint || 'chrome',
      publicKey: p.pbk || '',
      shortId: p.sid || '',
      spiderX: p.spx || '/',
    };
  }

  if (network === 'ws') {
    stream.wsSettings = {
      path: p.path || '/',
      headers: p.host ? { Host: p.host } : undefined,
    };
  } else if (network === 'grpc') {
    stream.grpcSettings = {
      serviceName: p.serviceName || p.path || '',
      multiMode: p.mode === 'multi',
    };
  } else if (network === 'httpupgrade') {
    stream.httpupgradeSettings = {
      path: p.path || '/',
      host: p.host || undefined,
    };
  } else if (network === 'xhttp' || network === 'splithttp') {
    stream.network = 'xhttp';
    stream.xhttpSettings = {
      path: p.path || '/',
      host: p.host || undefined,
      mode: p.mode || 'auto',
    };
  } else if (network === 'http' || network === 'h2') {
    stream.httpSettings = {
      path: p.path || '/',
      host: p.host ? [p.host] : undefined,
    };
  } else if (network === 'tcp' && p.headerType === 'http') {
    stream.tcpSettings = {
      header: {
        type: 'http',
        request: {
          path: [p.path || '/'],
          headers: p.host ? { Host: [p.host] } : {},
        },
      },
    };
  }

  return stream;
}

function buildOutbound(config) {
  if (!config || !config.protocol || !config.host || !config.port) {
    throw new Error('Incomplete proxy config.');
  }
  const p = config.parsed || {};
  const proto = config.protocol.toLowerCase();

  if (proto === 'vmess') {
    return {
      tag: 'proxy',
      protocol: 'vmess',
      settings: {
        vnext: [
          {
            address: config.host,
            port: Number(config.port),
            users: [
              {
                id: p.uuid,
                alterId: Number(p.alterId || 0),
                security: p.security || 'auto',
              },
            ],
          },
        ],
      },
      streamSettings: buildStreamSettings(p, 'none'),
    };
  }

  if (proto === 'vless') {
    const user = {
      id: p.uuid,
      encryption: p.encryption || 'none',
    };
    if (p.flow) user.flow = p.flow;
    return {
      tag: 'proxy',
      protocol: 'vless',
      settings: {
        vnext: [
          {
            address: config.host,
            port: Number(config.port),
            users: [user],
          },
        ],
      },
      streamSettings: buildStreamSettings(p, 'none'),
    };
  }

  if (proto === 'trojan') {
    return {
      tag: 'proxy',
      protocol: 'trojan',
      settings: {
        servers: [
          {
            address: config.host,
            port: Number(config.port),
            password: p.password,
          },
        ],
      },
      streamSettings: buildStreamSettings(p, 'tls'),
    };
  }

  if (proto === 'ss' || proto === 'shadowsocks') {
    return {
      tag: 'proxy',
      protocol: 'shadowsocks',
      settings: {
        servers: [
          {
            address: config.host,
            port: Number(config.port),
            method: p.method,
            password: p.password,
          },
        ],
      },
    };
  }

  if (proto === 'hysteria2' || proto === 'hy2') {
    // Xray-core v26+ native hysteria outbound (gracefully reports error if older binary rejects it)
    return {
      tag: 'proxy',
      protocol: 'hysteria',
      settings: {
        version: 2,
        address: config.host,
        port: Number(config.port),
      },
      streamSettings: {
        network: 'hysteria',
        security: 'tls',
        tlsSettings: {
          serverName: p.sni || config.host,
          allowInsecure: Boolean(p.allowInsecure),
          alpn: ['h3'],
        },
        hysteriaSettings: {
          version: 2,
          auth: p.password || '',
        },
      },
    };
  }

  throw new Error(`Unsupported protocol "${config.protocol}" for Xray-core.`);
}

function buildXrayConfig(config, opts = {}) {
  const socksPort = Number(opts.socksPort || 10808);
  const httpPort = Number(opts.httpPort || 10809);
  const listenAddr = opts.allowLan ? '0.0.0.0' : '127.0.0.1';
  const bypassLan = opts.bypassLan !== false;
  const dnsServer = opts.dnsServer || '1.1.1.1';

  const outbound = buildOutbound(config);
  const rules = [];

  if (bypassLan) {
    rules.push({
      type: 'field',
      ip: [
        '127.0.0.0/8',
        '10.0.0.0/8',
        '172.16.0.0/12',
        '192.168.0.0/16',
        '169.254.0.0/16',
        '::1/128',
        'fc00::/7',
        'fe80::/10',
      ],
      outboundTag: 'direct',
    });
  }

  return {
    log: {
      loglevel: 'warning',
    },
    dns: {
      servers: [dnsServer, '8.8.8.8'],
    },
    inbounds: [
      {
        tag: 'socks-in',
        listen: listenAddr,
        port: socksPort,
        protocol: 'socks',
        sniffing: {
          enabled: true,
          destOverride: ['http', 'tls', 'quic'],
          routeOnly: false,
        },
        settings: {
          auth: 'noauth',
          udp: true,
        },
      },
      {
        tag: 'http-in',
        listen: listenAddr,
        port: httpPort,
        protocol: 'http',
        sniffing: {
          enabled: true,
          destOverride: ['http', 'tls', 'quic'],
          routeOnly: false,
        },
        settings: {
          allowTransparent: false,
        },
      },
    ],
    outbounds: [
      outbound,
      {
        tag: 'direct',
        protocol: 'freedom',
        settings: {},
      },
      {
        tag: 'block',
        protocol: 'blackhole',
        settings: {},
      },
    ],
    routing: {
      domainStrategy: 'AsIs',
      rules,
    },
  };
}

// ============================================================================
// XRAY-CORE DOWNLOADER (FIRST-RUN GITHUB RELEASE FETCH + WINDOWS EXTRACT)
// ============================================================================
function fetchJson(url) {
  return new Promise((resolve, reject) => {
    const req = https.get(
      url,
      {
        headers: {
          'User-Agent': 'ArminNg-Windows/1.2.6',
          Accept: 'application/vnd.github+json',
        },
        timeout: 15000,
      },
      (res) => {
        if (res.statusCode !== 200) {
          res.resume();
          reject(new Error(`GitHub API HTTP ${res.statusCode}`));
          return;
        }
        let body = '';
        res.setEncoding('utf8');
        res.on('data', (c) => {
          if (body.length < 2 * 1024 * 1024) body += c;
        });
        res.on('end', () => {
          try {
            resolve(JSON.parse(body));
          } catch (err) {
            reject(err);
          }
        });
      }
    );
    req.on('timeout', () => req.destroy(new Error('GitHub request timed out')));
    req.on('error', reject);
  });
}

function downloadFileWithProgress(url, destPath, onProgress, redirects = 0) {
  return new Promise((resolve, reject) => {
    const req = https.get(
      url,
      {
        headers: { 'User-Agent': 'ArminNg-Windows/1.2.6' },
        timeout: 30000,
      },
      (res) => {
        if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
          res.resume();
          if (redirects >= 5) {
            reject(new Error('Too many redirects downloading Xray-core'));
            return;
          }
          const next = new URL(res.headers.location, url).toString();
          downloadFileWithProgress(next, destPath, onProgress, redirects + 1).then(resolve, reject);
          return;
        }
        if (res.statusCode !== 200) {
          res.resume();
          reject(new Error(`Download failed with HTTP ${res.statusCode}`));
          return;
        }

        const total = parseInt(res.headers['content-length'] || '0', 10);
        if (total > MAX_XRAY_ZIP_BYTES) {
          res.destroy();
          reject(new Error('Xray archive exceeds safety size limit.'));
          return;
        }

        const out = fs.createWriteStream(destPath);
        let received = 0;

        res.on('data', (chunk) => {
          received += chunk.length;
          if (received > MAX_XRAY_ZIP_BYTES) {
            res.destroy(new Error('Xray download exceeded safety size cap.'));
            out.destroy();
            return;
          }
          if (onProgress && total > 0) {
            onProgress(Math.min(99, Math.round((received / total) * 100)), received, total);
          }
        });

        res.pipe(out);
        out.on('finish', () => out.close(() => resolve(destPath)));
        out.on('error', (err) => {
          fs.unlink(destPath, () => {});
          reject(err);
        });
        res.on('error', (err) => {
          out.destroy();
          fs.unlink(destPath, () => {});
          reject(err);
        });
      }
    );
    req.on('timeout', () => req.destroy(new Error('Xray download timed out')));
    req.on('error', reject);
  });
}

function extractZip(zipPath, destDir) {
  return new Promise((resolve, reject) => {
    if (process.platform === 'win32') {
      // Windows 10/11 includes bsdtar (tar.exe) which extracts .zip natively and quickly
      execFile('tar.exe', ['-xf', zipPath, '-C', destDir], { windowsHide: true }, (tarErr) => {
        if (!tarErr) {
          resolve();
          return;
        }
        // Fallback to PowerShell Expand-Archive
        const psCmd = `Expand-Archive -LiteralPath '${zipPath.replace(/'/g, "''")}' -DestinationPath '${destDir.replace(/'/g, "''")}' -Force`;
        execFile(
          'powershell.exe',
          ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-Command', psCmd],
          { windowsHide: true },
          (psErr) => {
            if (psErr) reject(new Error(`Zip extraction failed: ${psErr.message}`));
            else resolve();
          }
        );
      });
    } else {
      execFile('unzip', ['-o', zipPath, '-d', destDir], (err) => {
        if (err) reject(new Error(`Zip extraction failed: ${err.message}`));
        else resolve();
      });
    }
  });
}

function selectXrayAssetName() {
  if (process.platform === 'win32') {
    return process.arch === 'arm64' ? 'Xray-windows-arm64-v8a.zip' : 'Xray-windows-64.zip';
  }
  if (process.platform === 'darwin') {
    return process.arch === 'arm64' ? 'Xray-macos-arm64-v8a.zip' : 'Xray-macos-64.zip';
  }
  return process.arch === 'arm64' ? 'Xray-linux-arm64-v8a.zip' : 'Xray-linux-64.zip';
}

// ============================================================================
// XRAY PROCESS MANAGER
// ============================================================================
class XrayManager {
  constructor(xrayDir, callbacks = {}) {
    this.xrayDir = xrayDir;
    this.onLog = callbacks.onLog || (() => {});
    this.onUnexpectedExit = callbacks.onUnexpectedExit || (() => {});
    this.proc = null;
    this.stopping = false;
    this.downloadPromise = null;
  }

  getBinaryPath() {
    const exeName = process.platform === 'win32' ? 'xray.exe' : 'xray';
    return path.join(this.xrayDir, exeName);
  }

  hasBinary() {
    const bin = this.getBinaryPath();
    try {
      return fs.existsSync(bin) && fs.statSync(bin).size > 100 * 1024;
    } catch (_) {
      return false;
    }
  }

  isRunning() {
    return Boolean(this.proc && !this.proc.killed && this.proc.exitCode === null);
  }

  async ensureBinary(onProgress = () => {}, forceRedownload = false) {
    if (!forceRedownload && this.hasBinary()) {
      return this.getBinaryPath();
    }
    if (this.downloadPromise) return this.downloadPromise;

    this.downloadPromise = (async () => {
      fs.mkdirSync(this.xrayDir, { recursive: true });
      const assetName = selectXrayAssetName();

      onProgress({ stage: 'checking', percent: 2, message: `Checking latest Xray-core release (${assetName})...` });
      this.onLog('info', `Fetching latest Xray-core release metadata for ${assetName}...`);

      const release = await fetchJson(`https://api.github.com/repos/${XRAY_REPO}/releases/latest`);
      const assets = Array.isArray(release.assets) ? release.assets : [];
      const asset = assets.find((a) => a.name === assetName);
      if (!asset || !asset.browser_download_url) {
        throw new Error(`Could not find ${assetName} in Xray-core release ${release.tag_name || 'latest'}.`);
      }

      const zipPath = path.join(this.xrayDir, assetName);
      onProgress({ stage: 'downloading', percent: 5, message: `Downloading Xray-core ${release.tag_name}...` });
      this.onLog('info', `Downloading ${asset.name} (${release.tag_name})...`);

      await downloadFileWithProgress(asset.browser_download_url, zipPath, (pct, rec, tot) => {
        const mbRec = (rec / 1024 / 1024).toFixed(1);
        const mbTot = (tot / 1024 / 1024).toFixed(1);
        onProgress({
          stage: 'downloading',
          percent: pct,
          message: `Downloading Xray-core ${release.tag_name} (${mbRec} / ${mbTot} MB)...`,
        });
      });

      onProgress({ stage: 'extracting', percent: 96, message: 'Extracting Xray-core...' });
      await extractZip(zipPath, this.xrayDir);
      try {
        fs.unlinkSync(zipPath);
      } catch (_) {}

      const binPath = this.getBinaryPath();
      if (!fs.existsSync(binPath)) {
        throw new Error('Xray binary not found after extraction.');
      }
      if (process.platform !== 'win32') {
        fs.chmodSync(binPath, 0o755);
      }

      this.onLog('info', `Xray-core ${release.tag_name} installed to ${binPath}`);
      onProgress({ stage: 'ready', percent: 100, message: `Xray-core ${release.tag_name} ready` });
      return binPath;
    })();

    try {
      return await this.downloadPromise;
    } finally {
      this.downloadPromise = null;
    }
  }

  async start(configObj, socksPort = 10808) {
    if (this.isRunning()) {
      await this.stop();
    }

    const binPath = this.getBinaryPath();
    if (!fs.existsSync(binPath)) {
      throw new Error('Xray-core binary is missing.');
    }

    fs.mkdirSync(this.xrayDir, { recursive: true });
    const configPath = path.join(this.xrayDir, 'active-config.json');
    fs.writeFileSync(configPath, JSON.stringify(configObj, null, 2), 'utf8');

    this.stopping = false;
    let earlyError = '';

    const proc = spawn(binPath, ['run', '-c', configPath], {
      cwd: this.xrayDir,
      windowsHide: true,
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    this.proc = proc;

    const handleLines = (level, chunk) => {
      const text = chunk.toString('utf8');
      for (const line of text.split(/\r?\n/)) {
        const clean = line.trim();
        if (!clean) continue;
        if (level === 'error' && earlyError.length < 300) {
          earlyError += (earlyError ? ' | ' : '') + clean;
        }
        const inferredLevel = /error|failed|panic/i.test(clean)
          ? 'error'
          : /warn/i.test(clean)
            ? 'warn'
            : level;
        this.onLog(inferredLevel, clean);
      }
    };

    proc.stdout.on('data', (d) => handleLines('info', d));
    proc.stderr.on('data', (d) => handleLines('error', d));

    proc.on('exit', (code, signal) => {
      const wasStopping = this.stopping;
      if (this.proc === proc) this.proc = null;
      if (!wasStopping) {
        this.onUnexpectedExit(code, signal);
      }
    });

    // Wait until local SOCKS5 port accepts connections OR process exits early
    const deadline = Date.now() + 4500;
    while (Date.now() < deadline) {
      if (!this.isRunning()) {
        throw new Error(earlyError || 'Xray exited immediately during startup.');
      }
      const open = await checkLocalPort(socksPort);
      if (open) return true;
      await new Promise((r) => setTimeout(r, 120));
    }

    if (!this.isRunning()) {
      throw new Error(earlyError || 'Xray failed to start.');
    }
    throw new Error(`Xray did not open local SOCKS5 port ${socksPort} within timeout.`);
  }

  async stop() {
    const proc = this.proc;
    if (!proc) return;
    this.stopping = true;
    this.proc = null;

    await new Promise((resolve) => {
      let settled = false;
      const done = () => {
        if (!settled) {
          settled = true;
          resolve();
        }
      };
      proc.once('exit', done);
      try {
        proc.kill();
      } catch (_) {
        done();
      }
      setTimeout(() => {
        try {
          if (proc.exitCode === null) proc.kill('SIGKILL');
        } catch (_) {}
        done();
      }, 1500);
    });
  }

  stopSync() {
    const proc = this.proc;
    if (!proc) return;
    this.stopping = true;
    this.proc = null;
    try {
      proc.kill();
    } catch (_) {}
  }
}

function checkLocalPort(port) {
  return new Promise((resolve) => {
    const sock = net.connect({ host: '127.0.0.1', port });
    sock.setTimeout(400);
    sock.once('connect', () => {
      sock.destroy();
      resolve(true);
    });
    sock.once('timeout', () => {
      sock.destroy();
      resolve(false);
    });
    sock.once('error', () => {
      sock.destroy();
      resolve(false);
    });
  });
}

module.exports = {
  buildOutbound,
  buildXrayConfig,
  XrayManager,
};