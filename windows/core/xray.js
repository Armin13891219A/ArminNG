'use strict';

const fs = require('fs');
const path = require('path');
const net = require('net');
const tls = require('tls');
const http = require('http');
const https = require('https');
const crypto = require('crypto');
const { spawn, execFile } = require('child_process');

let APP_VERSION = '1.0.1';
try {
  APP_VERSION = require('../package.json').version || APP_VERSION;
} catch (_) {}

const XRAY_REPO = 'XTLS/Xray-core';
const MAX_XRAY_ZIP_BYTES = 100 * 1024 * 1024; // 100 MB safety cap

const VALID_SS_METHODS = new Set([
  'aes-128-gcm',
  'aes-256-gcm',
  'chacha20-poly1305',
  'chacha20-ietf-poly1305',
  'xchacha20-poly1305',
  'xchacha20-ietf-poly1305',
  '2022-blake3-aes-128-gcm',
  '2022-blake3-aes-256-gcm',
  '2022-blake3-chacha20-poly1305',
  'none',
  'plain',
]);

const VALID_VMESS_CIPHERS = new Set([
  'auto',
  'aes-128-gcm',
  'chacha20-poly1305',
  'none',
  'zero',
]);

// ============================================================================
// LOCAL HTTP CONNECT PROXY SOCKET HELPER (SHARED BY XRAY, UPDATER & SUBS)
// ============================================================================
function connectViaHttpProxy(proxyPort, targetHost, targetPort, timeoutMs = 15000, signal = null) {
  return new Promise((resolve, reject) => {
    if (!proxyPort || proxyPort < 1 || proxyPort > 65535) {
      reject(new Error('Invalid local HTTP proxy port'));
      return;
    }

    let settled = false;
    const socket = net.connect({ host: '127.0.0.1', port: Number(proxyPort) });
    let buf = Buffer.alloc(0);

    const fail = (err) => {
      if (settled) return;
      settled = true;
      cleanup();
      try {
        socket.destroy();
      } catch (_) {}
      reject(err);
    };

    const onAbort = () => fail(new Error('Request aborted'));
    const timer = setTimeout(() => fail(new Error('Local proxy tunnel timed out')), timeoutMs);

    const cleanup = () => {
      clearTimeout(timer);
      if (signal) signal.removeEventListener('abort', onAbort);
    };

    if (signal) {
      if (signal.aborted) {
        onAbort();
        return;
      }
      signal.addEventListener('abort', onAbort, { once: true });
    }

    const hostHeader = targetHost.includes(':') ? `[${targetHost}]` : targetHost;

    socket.once('connect', () => {
      socket.write(
        `CONNECT ${hostHeader}:${targetPort} HTTP/1.1\r\n` +
        `Host: ${hostHeader}:${targetPort}\r\n` +
        `Proxy-Connection: Keep-Alive\r\n\r\n`
      );
    });

    const onData = (chunk) => {
      buf = Buffer.concat([buf, chunk]);
      const idx = buf.indexOf('\r\n\r\n');
      if (idx < 0) {
        if (buf.length > 8192) fail(new Error('Invalid local proxy response'));
        return;
      }
      const headerStr = buf.slice(0, idx).toString('latin1');
      const statusLine = headerStr.split('\r\n')[0] || '';
      const m = statusLine.match(/^HTTP\/1\.[01]\s+(\d{3})/);
      const code = m ? parseInt(m[1], 10) : 0;
      socket.removeListener('data', onData);
      if (code !== 200) {
        fail(new Error(`Local proxy CONNECT failed (HTTP ${code || 'unknown'})`));
        return;
      }
      const leftover = buf.slice(idx + 4);
      if (leftover.length > 0) socket.unshift(leftover);
      settled = true;
      cleanup();
      resolve(socket);
    };

    socket.on('data', onData);
    socket.on('error', (err) => fail(err));
    socket.once('close', () => {
      if (!settled) fail(new Error('Local proxy closed connection unexpectedly'));
    });
  });
}

function createProxiedHttpsAgent(proxyPort, timeoutMs = 20000, signal = null) {
  const agent = new https.Agent({ keepAlive: false });
  agent.createConnection = (options, cb) => {
    const targetHost = options.host || options.hostname;
    const targetPort = Number(options.port || 443);
    connectViaHttpProxy(proxyPort, targetHost, targetPort, timeoutMs, signal)
      .then((rawSocket) => {
        const tlsOpts = {
          socket: rawSocket,
          rejectUnauthorized: options.rejectUnauthorized !== false,
        };
        const sni = options.servername || targetHost;
        if (sni && !net.isIP(sni)) tlsOpts.servername = sni;
        const tlsSock = tls.connect(tlsOpts);
        cb(null, tlsSock);
      })
      .catch((err) => cb(err));
  };
  return agent;
}

function createProxiedHttpAgent(proxyPort, timeoutMs = 20000, signal = null) {
  const agent = new http.Agent({ keepAlive: false });
  agent.createConnection = (options, cb) => {
    const targetHost = options.host || options.hostname;
    const targetPort = Number(options.port || 80);
    connectViaHttpProxy(proxyPort, targetHost, targetPort, timeoutMs, signal)
      .then((rawSocket) => cb(null, rawSocket))
      .catch((err) => cb(err));
  };
  return agent;
}

// ============================================================================
// VALIDATE & BUILD XRAY OUTBOUND & FULL CONFIG JSON
// ============================================================================
function validateOutboundConfig(config) {
  if (!config || typeof config !== 'object') {
    throw new Error('Missing proxy config.');
  }
  const proto = String(config.protocol || '').toLowerCase();
  const host = String(config.host || '').trim();
  const port = Number(config.port);
  const p = config.parsed || {};

  if (!proto) throw new Error('Missing proxy protocol.');
  if (!host || /\s/.test(host)) throw new Error('Invalid server hostname.');
  if (!Number.isInteger(port) || port < 1 || port > 65535) {
    throw new Error(`Invalid server port "${config.port}".`);
  }

  if (proto === 'vmess' || proto === 'vless') {
    const uuid = String(p.uuid || '').trim();
    if (!uuid || /\s/.test(uuid) || uuid.length > 64) {
      throw new Error(`Invalid ${proto.toUpperCase()} UUID.`);
    }
    if (proto === 'vless') {
      const sec = String(p.security || p.tls || 'none').toLowerCase();
      if (sec === 'reality' && !String(p.pbk || '').trim()) {
        throw new Error('VLESS Reality config is missing publicKey (pbk).');
      }
    }
    return;
  }

  if (proto === 'trojan') {
    if (!String(p.password || '').trim()) {
      throw new Error('Trojan config is missing password.');
    }
    const sec = String(p.security || p.tls || 'tls').toLowerCase();
    if (sec === 'reality' && !String(p.pbk || '').trim()) {
      throw new Error('Trojan Reality config is missing publicKey (pbk).');
    }
    return;
  }

  if (proto === 'ss' || proto === 'shadowsocks') {
    const method = String(p.method || '').toLowerCase().trim();
    if (!VALID_SS_METHODS.has(method)) {
      throw new Error(`Unsupported Shadowsocks cipher "${p.method || ''}".`);
    }
    if (method !== 'none' && method !== 'plain' && !String(p.password || '')) {
      throw new Error('Shadowsocks config is missing password.');
    }
    return;
  }

  if (proto === 'hysteria2' || proto === 'hy2') {
    return;
  }

  throw new Error(`Unsupported protocol "${config.protocol}" for Xray-core.`);
}

function buildStreamSettings(p, defaultTls = 'none', isVmess = false) {
  const network = String(p.network || 'tcp').toLowerCase();
  // VMess stores cipher in legacy p.security and TLS state in p.tls
  const rawSecurity = isVmess
    ? (p.tls || defaultTls)
    : (p.security || p.tls || defaultTls);
  const security = String(rawSecurity || defaultTls).toLowerCase();

  const stream = {
    network: network === 'h2' ? 'http' : network,
    security: security === 'tls' || security === 'reality' ? security : 'none',
  };

  if (stream.security === 'tls') {
    const tlsSettings = {
      allowInsecure: Boolean(p.allowInsecure),
    };
    const sni = String(p.sni || p.host || '').trim();
    if (sni && !net.isIP(sni)) tlsSettings.serverName = sni;
    if (Array.isArray(p.alpn) && p.alpn.length > 0) tlsSettings.alpn = p.alpn;
    if (p.fingerprint) tlsSettings.fingerprint = String(p.fingerprint);
    else tlsSettings.fingerprint = 'chrome';
    stream.tlsSettings = tlsSettings;
  } else if (stream.security === 'reality') {
    stream.realitySettings = {
      serverName: String(p.sni || p.host || '').trim(),
      fingerprint: String(p.fingerprint || 'chrome'),
      publicKey: String(p.pbk || '').trim(),
      shortId: String(p.sid || '').trim(),
      spiderX: String(p.spx || '/'),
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
      host: p.host ? (Array.isArray(p.host) ? p.host : [p.host]) : undefined,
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
  validateOutboundConfig(config);
  const p = config.parsed || {};
  const proto = config.protocol.toLowerCase();

  if (proto === 'vmess') {
    const rawCipher = String(p.cipher || (p.security && p.security !== 'tls' && p.security !== 'reality' ? p.security : 'auto')).toLowerCase();
    const cipher = VALID_VMESS_CIPHERS.has(rawCipher) ? rawCipher : 'auto';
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
                security: cipher,
              },
            ],
          },
        ],
      },
      streamSettings: buildStreamSettings(p, 'none', true),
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
      streamSettings: buildStreamSettings(p, 'none', false),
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
      streamSettings: buildStreamSettings(p, 'tls', false),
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
            method: String(p.method).toLowerCase(),
            password: p.password || '',
          },
        ],
      },
    };
  }

  if (proto === 'hysteria2' || proto === 'hy2') {
    const tlsSettings = {
      serverName: p.sni || config.host,
      allowInsecure: Boolean(p.allowInsecure),
      alpn: ['h3'],
    };
    if (p.pinSHA256) {
      tlsSettings.pinnedPeerCertSha256 = String(p.pinSHA256).trim();
    }

    const streamSettings = {
      network: 'hysteria',
      security: 'tls',
      tlsSettings,
      hysteriaSettings: {
        version: 2,
        auth: p.password || '',
      },
    };

    if (p.obfs && String(p.obfs).toLowerCase() === 'salamander' && p.obfsPassword) {
      streamSettings.finalmask = {
        udp: [
          {
            type: 'salamander',
            settings: {
              password: String(p.obfsPassword),
            },
          },
        ],
      };
    }

    const outbound = {
      tag: 'proxy',
      protocol: 'hysteria',
      settings: {
        version: 2,
        address: config.host,
        port: Number(config.port),
      },
      streamSettings,
    };

    if (p.portHopping) {
      outbound.streamSettings.hysteriaSettings.udphop = {
        port: String(p.portHopping),
        interval: 30,
      };
    }

    return outbound;
  }

  throw new Error(`Unsupported protocol "${config.protocol}" for Xray-core.`);
}

function buildXrayConfig(config, opts = {}) {
  const socksPort = Number(opts.socksPort || 10808);
  const httpPort = Number(opts.httpPort || 10809);
  if (socksPort === httpPort) {
    throw new Error('SOCKS5 port and HTTP port must be different.');
  }
  const listenAddr = opts.allowLan ? '0.0.0.0' : '127.0.0.1';
  const bypassLan = opts.bypassLan !== false;
  const dnsServer = String(opts.dnsServer || '1.1.1.1').trim() || '1.1.1.1';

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
      queryStrategy: 'UseIPv4',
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
      domainStrategy: 'IPIfNonMatch',
      rules,
    },
  };
}

// ============================================================================
// XRAY-CORE DOWNLOADER (PROXY-AWARE, REDIRECTS, SHA-256 VERIFIED, UNICODE-SAFE)
// ============================================================================
function fetchTextWithRedirects(urlStr, { proxyPort = null, timeoutMs = 15000, signal = null, accept = '*/*' } = {}, redirects = 0) {
  return new Promise((resolve, reject) => {
    if (signal && signal.aborted) {
      reject(new Error('Download cancelled'));
      return;
    }

    const u = new URL(urlStr);
    const client = u.protocol === 'https:' ? https : http;
    const agent = proxyPort
      ? (u.protocol === 'https:' ? createProxiedHttpsAgent(proxyPort, timeoutMs, signal) : createProxiedHttpAgent(proxyPort, timeoutMs, signal))
      : undefined;

    const req = client.get(
      urlStr,
      {
        agent,
        headers: {
          'User-Agent': `ArminNg-Windows/${APP_VERSION}`,
          Accept: accept,
        },
        timeout: timeoutMs,
      },
      (res) => {
        if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
          res.resume();
          if (redirects >= 5) {
            reject(new Error('Too many redirects'));
            return;
          }
          const next = new URL(res.headers.location, urlStr).toString();
          fetchTextWithRedirects(next, { proxyPort, timeoutMs, signal, accept }, redirects + 1).then(resolve, reject);
          return;
        }
        if (res.statusCode !== 200) {
          res.resume();
          reject(new Error(`HTTP ${res.statusCode}`));
          return;
        }
        let body = '';
        res.setEncoding('utf8');
        res.on('data', (c) => {
          if (body.length < 2 * 1024 * 1024) body += c;
        });
        res.on('end', () => resolve(body));
        res.on('error', reject);
      }
    );

    const onAbort = () => req.destroy(new Error('Download cancelled'));
    if (signal) signal.addEventListener('abort', onAbort, { once: true });
    req.on('close', () => {
      if (signal) signal.removeEventListener('abort', onAbort);
    });
    req.on('timeout', () => req.destroy(new Error('GitHub request timed out')));
    req.on('error', reject);
  });
}

async function fetchJsonProxyAware(urlStr, opts = {}) {
  const { proxyPort = null, signal = null } = opts;
  try {
    const raw = await fetchTextWithRedirects(urlStr, {
      proxyPort,
      signal,
      accept: 'application/vnd.github+json',
    });
    return JSON.parse(raw);
  } catch (err) {
    if (proxyPort && !(signal && signal.aborted)) {
      const raw = await fetchTextWithRedirects(urlStr, {
        proxyPort: null,
        signal,
        accept: 'application/vnd.github+json',
      });
      return JSON.parse(raw);
    }
    throw err;
  }
}

function downloadFileWithProgress(urlStr, destPath, onProgress, { proxyPort = null, signal = null } = {}, redirects = 0) {
  return new Promise((resolve, reject) => {
    if (signal && signal.aborted) {
      reject(new Error('Download cancelled'));
      return;
    }

    const u = new URL(urlStr);
    const client = u.protocol === 'https:' ? https : http;
    const agent = proxyPort
      ? (u.protocol === 'https:' ? createProxiedHttpsAgent(proxyPort, 30000, signal) : createProxiedHttpAgent(proxyPort, 30000, signal))
      : undefined;

    let out = null;
    let settled = false;

    const fail = (err) => {
      if (settled) return;
      settled = true;
      if (out) {
        try {
          out.destroy();
        } catch (_) {}
      }
      fs.unlink(destPath, () => {});
      reject(err);
    };

    const req = client.get(
      urlStr,
      {
        agent,
        headers: { 'User-Agent': `ArminNg-Windows/${APP_VERSION}` },
        timeout: 30000,
      },
      (res) => {
        if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
          res.resume();
          if (redirects >= 5) {
            fail(new Error('Too many redirects downloading Xray-core'));
            return;
          }
          const next = new URL(res.headers.location, urlStr).toString();
          downloadFileWithProgress(next, destPath, onProgress, { proxyPort, signal }, redirects + 1).then(resolve, reject);
          return;
        }
        if (res.statusCode !== 200) {
          res.resume();
          fail(new Error(`Download failed with HTTP ${res.statusCode}`));
          return;
        }

        const total = parseInt(res.headers['content-length'] || '0', 10);
        if (total > MAX_XRAY_ZIP_BYTES) {
          res.destroy();
          fail(new Error('Xray archive exceeds safety size limit.'));
          return;
        }

        out = fs.createWriteStream(destPath);
        let received = 0;

        res.on('data', (chunk) => {
          received += chunk.length;
          if (received > MAX_XRAY_ZIP_BYTES) {
            res.destroy(new Error('Xray download exceeded safety size cap.'));
            return;
          }
          if (onProgress && total > 0) {
            onProgress(Math.min(94, Math.round((received / total) * 94)), received, total);
          }
        });

        res.pipe(out);
        out.on('finish', () => {
          out.close(() => {
            if (!settled) {
              settled = true;
              resolve(destPath);
            }
          });
        });
        out.on('error', fail);
        res.on('error', fail);
      }
    );

    const onAbort = () => {
      req.destroy(new Error('Download cancelled'));
      fail(new Error('Download cancelled'));
    };
    if (signal) signal.addEventListener('abort', onAbort, { once: true });
    req.on('close', () => {
      if (signal) signal.removeEventListener('abort', onAbort);
    });
    req.on('timeout', () => {
      req.destroy(new Error('Xray download timed out'));
      fail(new Error('Xray download timed out'));
    });
    req.on('error', fail);
  });
}

function sha256File(filePath) {
  return new Promise((resolve, reject) => {
    const hash = crypto.createHash('sha256');
    const stream = fs.createReadStream(filePath);
    stream.on('data', (d) => hash.update(d));
    stream.on('end', () => resolve(hash.digest('hex').toLowerCase()));
    stream.on('error', reject);
  });
}

function parseSha256FromDgst(text) {
  const m = String(text || '').match(/SHA2?-?256\s*=\s*([0-9a-fA-F]{64})/i);
  return m ? m[1].toLowerCase() : null;
}

function extractZip(zipPath, destDir) {
  return new Promise((resolve, reject) => {
    if (process.platform === 'win32') {
      const hasNonAscii = /[^\x00-\x7F]/.test(zipPath) || /[^\x00-\x7F]/.test(destDir);
      const runPsExpand = () => {
        const psCmd =
          `Expand-Archive -LiteralPath '${zipPath.replace(/'/g, "''")}' ` +
          `-DestinationPath '${destDir.replace(/'/g, "''")}' -Force`;
        const encoded = Buffer.from(psCmd, 'utf16le').toString('base64');
        execFile(
          'powershell.exe',
          ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-EncodedCommand', encoded],
          { windowsHide: true, timeout: 60000 },
          (psErr) => {
            if (psErr) reject(new Error(`Zip extraction failed: ${psErr.message}`));
            else resolve();
          }
        );
      };

      if (hasNonAscii) {
        runPsExpand();
        return;
      }

      execFile('tar.exe', ['-xf', zipPath, '-C', destDir], { windowsHide: true, timeout: 60000 }, (tarErr) => {
        if (!tarErr) resolve();
        else runPsExpand();
      });
    } else {
      execFile('unzip', ['-o', zipPath, '-d', destDir], { timeout: 60000 }, (err) => {
        if (err) reject(new Error(`Zip extraction failed: ${err.message}`));
        else resolve();
      });
    }
  });
}

async function moveFileWithRetry(src, dst, retries = 5) {
  for (let i = 0; i < retries; i++) {
    try {
      fs.renameSync(src, dst);
      return;
    } catch (err) {
      if (err && (err.code === 'EXDEV' || err.code === 'EEXIST' || err.code === 'EPERM' || err.code === 'EBUSY')) {
        try {
          if (fs.existsSync(dst)) fs.unlinkSync(dst);
          fs.copyFileSync(src, dst);
          fs.unlinkSync(src);
          return;
        } catch (inner) {
          if (i === retries - 1) throw inner;
          await new Promise((r) => setTimeout(r, 180 * (i + 1)));
        }
      } else {
        throw err;
      }
    }
  }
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

  getActiveConfigPath() {
    return path.join(this.xrayDir, 'active-config.json');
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

  async ensureBinary(onProgress = () => {}, forceRedownload = false, opts = {}) {
    if (!forceRedownload && this.hasBinary()) {
      return this.getBinaryPath();
    }
    if (this.downloadPromise) return this.downloadPromise;

    const { proxyPort = null, signal = null } = opts || {};

    this.downloadPromise = (async () => {
      fs.mkdirSync(this.xrayDir, { recursive: true });
      const assetName = selectXrayAssetName();

      onProgress({ stage: 'checking', percent: 2, assetName, tag: '' });
      this.onLog('info', `Fetching latest Xray-core release metadata for ${assetName}...`);

      const release = await fetchJsonProxyAware(`https://api.github.com/repos/${XRAY_REPO}/releases/latest`, {
        proxyPort,
        signal,
      });
      const assets = Array.isArray(release.assets) ? release.assets : [];
      const asset = assets.find((a) => a.name === assetName);
      if (!asset || !asset.browser_download_url) {
        throw new Error(`Could not find ${assetName} in Xray-core release ${release.tag_name || 'latest'}.`);
      }

      const dgstAsset = assets.find((a) => a.name === `${assetName}.dgst`);
      let expectedSha256 = null;
      if (dgstAsset && dgstAsset.browser_download_url) {
        try {
          const dgstText = await fetchTextWithRedirects(dgstAsset.browser_download_url, {
            proxyPort,
            signal,
          }).catch(() => (proxyPort ? fetchTextWithRedirects(dgstAsset.browser_download_url, { signal }) : ''));
          expectedSha256 = parseSha256FromDgst(dgstText);
        } catch (_) {
          // Proceed if .dgst temporarily unreachable, logged below
        }
      }

      const zipPath = path.join(this.xrayDir, `${assetName}.download`);
      const stagingDir = path.join(this.xrayDir, '.staging');
      onProgress({ stage: 'downloading', percent: 5, tag: release.tag_name || '', mbRec: '0.0', mbTot: '0.0' });
      this.onLog('info', `Downloading ${asset.name} (${release.tag_name})...`);

      try {
        try {
          await downloadFileWithProgress(
            asset.browser_download_url,
            zipPath,
            (pct, rec, tot) => {
              onProgress({
                stage: 'downloading',
                percent: pct,
                tag: release.tag_name || '',
                mbRec: (rec / 1024 / 1024).toFixed(1),
                mbTot: (tot / 1024 / 1024).toFixed(1),
              });
            },
            { proxyPort, signal }
          );
        } catch (dlErr) {
          if (proxyPort && !(signal && signal.aborted)) {
            await downloadFileWithProgress(
              asset.browser_download_url,
              zipPath,
              (pct, rec, tot) => {
                onProgress({
                  stage: 'downloading',
                  percent: pct,
                  tag: release.tag_name || '',
                  mbRec: (rec / 1024 / 1024).toFixed(1),
                  mbTot: (tot / 1024 / 1024).toFixed(1),
                });
              },
              { proxyPort: null, signal }
            );
          } else {
            throw dlErr;
          }
        }

        if (signal && signal.aborted) throw new Error('Download cancelled');

        if (expectedSha256) {
          onProgress({ stage: 'verifying', percent: 95, tag: release.tag_name || '' });
          const actualSha256 = await sha256File(zipPath);
          if (actualSha256 !== expectedSha256) {
            throw new Error(`Xray-core SHA-256 verification failed (expected ${expectedSha256.slice(0, 12)}…, got ${actualSha256.slice(0, 12)}…).`);
          }
          this.onLog('info', `Xray-core SHA-256 verified (${actualSha256.slice(0, 16)}…).`);
        }

        onProgress({ stage: 'extracting', percent: 97, tag: release.tag_name || '' });
        fs.rmSync(stagingDir, { recursive: true, force: true });
        fs.mkdirSync(stagingDir, { recursive: true });
        await extractZip(zipPath, stagingDir);

        const exeName = process.platform === 'win32' ? 'xray.exe' : 'xray';
        const stagedBin = path.join(stagingDir, exeName);
        if (!fs.existsSync(stagedBin)) {
          throw new Error('Xray binary not found after extraction.');
        }

        // Move extracted files atomically into xrayDir
        const entries = fs.readdirSync(stagingDir);
        for (const entry of entries) {
          const src = path.join(stagingDir, entry);
          const dst = path.join(this.xrayDir, entry);
          const st = fs.statSync(src);
          if (st.isFile()) {
            await moveFileWithRetry(src, dst);
          }
        }

        const binPath = this.getBinaryPath();
        if (process.platform !== 'win32') {
          fs.chmodSync(binPath, 0o755);
        }

        this.onLog('info', `Xray-core ${release.tag_name} installed to ${binPath}`);
        onProgress({ stage: 'ready', percent: 100, tag: release.tag_name || '' });
        return binPath;
      } finally {
        try {
          if (fs.existsSync(zipPath)) fs.unlinkSync(zipPath);
        } catch (_) {}
        try {
          fs.rmSync(stagingDir, { recursive: true, force: true });
        } catch (_) {}
      }
    })();

    try {
      return await this.downloadPromise;
    } finally {
      this.downloadPromise = null;
    }
  }

  async start(configObj, socksPort = 10808, signal = null) {
    if (this.isRunning()) {
      await this.stop();
    }

    const binPath = this.getBinaryPath();
    if (!fs.existsSync(binPath)) {
      throw new Error('Xray-core binary is missing.');
    }

    fs.mkdirSync(this.xrayDir, { recursive: true });
    const configPath = this.getActiveConfigPath();
    fs.writeFileSync(configPath, JSON.stringify(configObj, null, 2), 'utf8');

    this.stopping = false;
    let earlyError = '';
    let spawnError = null;
    let startingUp = true;

    const proc = spawn(binPath, ['run', '-c', configPath], {
      cwd: this.xrayDir,
      windowsHide: true,
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    this.proc = proc;

    proc.on('error', (err) => {
      spawnError = err;
      if (this.proc === proc) this.proc = null;
      this.onLog('error', `Failed to spawn Xray-core: ${err.message}`);
    });

    const handleLines = (defaultLevel, chunk) => {
      const text = chunk.toString('utf8');
      for (const line of text.split(/\r?\n/)) {
        const clean = line.trim();
        if (!clean) continue;
        // Suppress benign EOF generated by startup port readiness check
        if (startingUp && /socks.*EOF|unexpected EOF/i.test(clean)) continue;

        const inferredLevel = /error|failed|panic|cannot|address already in use|bind:/i.test(clean)
          ? 'error'
          : /warn/i.test(clean)
            ? 'warn'
            : defaultLevel;

        if (inferredLevel === 'error' && earlyError.length < 360) {
          earlyError += (earlyError ? ' | ' : '') + clean;
        }
        this.onLog(inferredLevel, clean);
      }
    };

    proc.stdout.on('data', (d) => handleLines('info', d));
    proc.stderr.on('data', (d) => handleLines('error', d));

    proc.on('exit', (code, signalName) => {
      const wasStopping = this.stopping;
      if (this.proc === proc) this.proc = null;
      if (!wasStopping && !startingUp) {
        this.onUnexpectedExit(code, signalName);
      }
    });

    // Brief settle so Xray initializes before probing its local SOCKS port
    await new Promise((r) => setTimeout(r, 180));

    const deadline = Date.now() + 4500;
    try {
      while (Date.now() < deadline) {
        if (signal && signal.aborted) {
          await this.stop();
          throw new Error('Connection cancelled.');
        }
        if (spawnError) {
          throw new Error(`Could not start xray.exe (${spawnError.code || spawnError.message}). Check Windows Defender/antivirus exclusions.`);
        }
        if (!this.isRunning()) {
          throw new Error(earlyError || 'Xray exited immediately during startup.');
        }
        const open = await checkLocalPort(socksPort);
        if (open) {
          startingUp = false;
          return true;
        }
        await new Promise((r) => setTimeout(r, 130));
      }

      if (spawnError) {
        throw new Error(`Could not start xray.exe (${spawnError.message}).`);
      }
      if (!this.isRunning()) {
        throw new Error(earlyError || 'Xray failed to start.');
      }
      throw new Error(`Xray did not open local SOCKS5 port ${socksPort} within timeout.`);
    } catch (err) {
      startingUp = false;
      await this.stop().catch(() => {});
      throw err;
    }
  }

  cleanupActiveConfig() {
    try {
      const p = this.getActiveConfigPath();
      if (fs.existsSync(p)) fs.unlinkSync(p);
    } catch (_) {}
  }

  async stop() {
    const proc = this.proc;
    this.stopping = true;
    this.proc = null;

    if (proc) {
      await new Promise((resolve) => {
        let settled = false;
        const done = () => {
          if (!settled) {
            settled = true;
            resolve();
          }
        };
        if (proc.exitCode !== null) {
          done();
          return;
        }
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

    this.cleanupActiveConfig();
  }

  stopSync() {
    const proc = this.proc;
    this.stopping = true;
    this.proc = null;
    if (proc) {
      try {
        proc.kill();
      } catch (_) {}
    }
    this.cleanupActiveConfig();
  }
}

function checkLocalPort(port) {
  return new Promise((resolve) => {
    const sock = net.connect({ host: '127.0.0.1', port });
    sock.setTimeout(350);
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
  APP_VERSION,
  connectViaHttpProxy,
  createProxiedHttpAgent,
  createProxiedHttpsAgent,
  validateOutboundConfig,
  buildOutbound,
  buildXrayConfig,
  XrayManager,
};