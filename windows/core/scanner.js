'use strict';

const net = require('net');
const tls = require('tls');
const fs = require('fs');
const path = require('path');
const { spawn } = require('child_process');
const xrayCore = require('./xray');

// ============================================================================
// REAL TCP CONNECT PING
// ============================================================================
function tcpConnectOnce(host, port, timeoutMs = 4500) {
  return new Promise((resolve) => {
    const started = process.hrtime.bigint();
    let settled = false;
    const socket = new net.Socket();

    const finish = (ok, error = null) => {
      if (settled) return;
      settled = true;
      const elapsedMs = Math.max(1, Math.round(Number(process.hrtime.bigint() - started) / 1e6));
      try {
        socket.destroy();
      } catch (_) {}
      resolve(ok ? { ok: true, latencyMs: elapsedMs } : { ok: false, latencyMs: null, error });
    };

    socket.setTimeout(timeoutMs);
    socket.once('connect', () => finish(true));
    socket.once('timeout', () => finish(false, 'TCP connect timeout'));
    socket.once('error', (err) => finish(false, err.message || 'TCP error'));

    try {
      socket.connect(port, host);
    } catch (err) {
      finish(false, err.message);
    }
  });
}

async function testTcpConfig(config, { mode = 'warm', timeoutMs = 4500 } = {}) {
  if (mode === 'warm') {
    const first = await tcpConnectOnce(config.host, config.port, timeoutMs);
    if (!first.ok) return first;
    const second = await tcpConnectOnce(config.host, config.port, timeoutMs);
    return second.ok ? second : first;
  }
  return tcpConnectOnce(config.host, config.port, timeoutMs);
}

// ============================================================================
// PURE-NODE SOCKS5 -> TLS -> HTTPS GET PROBE (REAL IN-TUNNEL VERIFICATION)
// ============================================================================
function probeThroughSocks5({ socksHost = '127.0.0.1', socksPort, testUrl = 'https://www.gstatic.com/generate_204', timeoutMs = 6000 }) {
  return new Promise((resolve) => {
    let parsedUrl;
    try {
      parsedUrl = new URL(testUrl);
    } catch (_) {
      resolve({ ok: false, latencyMs: null, error: 'Invalid test URL' });
      return;
    }

    const targetHost = parsedUrl.hostname;
    const targetPort = parseInt(parsedUrl.port || (parsedUrl.protocol === 'https:' ? '443' : '80'), 10);
    const reqPath = `${parsedUrl.pathname || '/'}${parsedUrl.search || ''}`;

    let settled = false;
    let rawSocket = null;
    let tlsSocket = null;
    let timer = null;
    const started = process.hrtime.bigint();

    const done = (result) => {
      if (settled) return;
      settled = true;
      if (timer) clearTimeout(timer);
      try {
        if (tlsSocket) tlsSocket.destroy();
      } catch (_) {}
      try {
        if (rawSocket) rawSocket.destroy();
      } catch (_) {}
      resolve(result);
    };

    timer = setTimeout(() => {
      done({ ok: false, latencyMs: null, error: `Tunnel probe timed out after ${timeoutMs}ms` });
    }, timeoutMs);

    rawSocket = net.connect({ host: socksHost, port: socksPort });
    rawSocket.on('error', (err) => {
      done({ ok: false, latencyMs: null, error: `SOCKS5 connect error: ${err.message}` });
    });

    let stage = 'greeting';
    let acc = Buffer.alloc(0);

    const onRawData = (chunk) => {
      acc = Buffer.concat([acc, chunk]);

      if (stage === 'greeting') {
        if (acc.length < 2) return;
        const ver = acc[0];
        const method = acc[1];
        acc = acc.slice(2);
        if (ver !== 0x05 || method !== 0x00) {
          done({ ok: false, latencyMs: null, error: 'SOCKS5 handshake rejected' });
          return;
        }

        // Send CONNECT command with domain name (ATYP = 0x03)
        const hostBuf = Buffer.from(targetHost, 'utf8');
        const reqBuf = Buffer.alloc(4 + 1 + hostBuf.length + 2);
        reqBuf[0] = 0x05; // VER
        reqBuf[1] = 0x01; // CMD CONNECT
        reqBuf[2] = 0x00; // RSV
        reqBuf[3] = 0x03; // ATYP DOMAIN
        reqBuf[4] = hostBuf.length;
        hostBuf.copy(reqBuf, 5);
        reqBuf.writeUInt16BE(targetPort, 5 + hostBuf.length);

        stage = 'connect';
        rawSocket.write(reqBuf);
        return;
      }

      if (stage === 'connect') {
        if (acc.length < 4) return;
        const ver = acc[0];
        const rep = acc[1];
        const atyp = acc[3];
        let needed = 4;
        if (atyp === 0x01) needed = 4 + 4 + 2;
        else if (atyp === 0x03) {
          if (acc.length < 5) return;
          needed = 4 + 1 + acc[4] + 2;
        } else if (atyp === 0x04) needed = 4 + 16 + 2;
        else {
          done({ ok: false, latencyMs: null, error: 'SOCKS5 invalid address type' });
          return;
        }

        if (acc.length < needed) return;
        if (ver !== 0x05 || rep !== 0x00) {
          done({ ok: false, latencyMs: null, error: `SOCKS5 upstream failed (reply 0x${rep.toString(16)})` });
          return;
        }

        // SOCKS5 tunnel is open! Hand off socket to TLS (or plain HTTP)
        rawSocket.removeListener('data', onRawData);
        stage = 'http';

        const httpRequest =
          `GET ${reqPath} HTTP/1.1\r\n` +
          `Host: ${targetHost}\r\n` +
          `User-Agent: ArminNg/1.2.6\r\n` +
          `Connection: close\r\n\r\n`;

        const handleHttpStream = (stream) => {
          let head = '';
          stream.on('data', (d) => {
            head += d.toString('latin1');
            const nl = head.indexOf('\r\n');
            if (nl >= 0) {
              const statusLine = head.slice(0, nl);
              const m = statusLine.match(/^HTTP\/1\.[01]\s+(\d{3})/);
              const code = m ? parseInt(m[1], 10) : 0;
              const latencyMs = Math.max(1, Math.round(Number(process.hrtime.bigint() - started) / 1e6));
              if (code >= 200 && code < 400) {
                done({ ok: true, latencyMs, statusCode: code });
              } else {
                done({ ok: false, latencyMs: null, error: `Unexpected HTTP status ${code || statusLine}` });
              }
            }
          });
          stream.on('error', (err) => {
            done({ ok: false, latencyMs: null, error: `TLS/HTTP error: ${err.message}` });
          });
          stream.on('end', () => {
            if (!settled) {
              done({ ok: false, latencyMs: null, error: 'Tunnel closed before HTTP response' });
            }
          });
        };

        if (parsedUrl.protocol === 'https:') {
          tlsSocket = tls.connect({
            socket: rawSocket,
            servername: targetHost,
            rejectUnauthorized: true,
          });
          tlsSocket.once('secureConnect', () => {
            tlsSocket.write(httpRequest);
          });
          handleHttpStream(tlsSocket);
        } else {
          rawSocket.write(httpRequest);
          handleHttpStream(rawSocket);
        }
      }
    };

    rawSocket.on('data', onRawData);
    rawSocket.once('connect', () => {
      // SOCKS5 greeting: version 5, 1 auth method, 0x00 (no auth)
      rawSocket.write(Buffer.from([0x05, 0x01, 0x00]));
    });
  });
}

// ============================================================================
// EPHEMERAL MULTI-OUTBOUND XRAY BATCH SCANNER (REAL HTTPS-THROUGH-PROXY TESTS)
// ============================================================================
function allocateFreePorts(count) {
  return new Promise((resolve, reject) => {
    const servers = [];
    const ports = [];
    let failed = false;

    const cleanup = () => {
      for (const s of servers) {
        try {
          s.close();
        } catch (_) {}
      }
    };

    const next = () => {
      if (ports.length >= count) {
        cleanup();
        // Wait a tick for OS sockets to release
        setTimeout(() => resolve(ports), 30);
        return;
      }
      const srv = net.createServer();
      srv.unref();
      srv.on('error', (err) => {
        if (!failed) {
          failed = true;
          cleanup();
          reject(err);
        }
      });
      srv.listen(0, '127.0.0.1', () => {
        const addr = srv.address();
        ports.push(addr.port);
        servers.push(srv);
        next();
      });
    };
    next();
  });
}

function waitForPortOpen(port, timeoutMs = 3500) {
  return new Promise((resolve) => {
    const deadline = Date.now() + timeoutMs;
    const attempt = () => {
      const sock = net.connect({ host: '127.0.0.1', port });
      sock.once('connect', () => {
        sock.destroy();
        resolve(true);
      });
      sock.once('error', () => {
        sock.destroy();
        if (Date.now() < deadline) {
          setTimeout(attempt, 80);
        } else {
          resolve(false);
        }
      });
    };
    attempt();
  });
}

async function scanHttpsBatch(batch, options) {
  const { xrayBinPath, tempDir, mode, timeoutMs, testUrl, signal, onResult } = options;
  fs.mkdirSync(tempDir, { recursive: true });

  // Filter out configs that cannot build a valid Xray outbound
  const runnable = [];
  for (const cfg of batch) {
    try {
      const outbound = xrayCore.buildOutbound(cfg);
      runnable.push({ cfg, outbound });
    } catch (err) {
      onResult({ configId: cfg.id, ok: false, latencyMs: null, error: err.message });
    }
  }
  if (runnable.length === 0) return;

  const ports = await allocateFreePorts(runnable.length);
  const inbounds = [];
  const outbounds = [];
  const rules = [];

  runnable.forEach((item, idx) => {
    const inTag = `in_${idx}`;
    const outTag = `out_${idx}`;
    item.port = ports[idx];
    item.outbound.tag = outTag;

    inbounds.push({
      tag: inTag,
      listen: '127.0.0.1',
      port: ports[idx],
      protocol: 'socks',
      settings: { udp: false },
    });
    outbounds.push(item.outbound);
    rules.push({
      type: 'field',
      inboundTag: [inTag],
      outboundTag: outTag,
    });
  });

  const configObj = {
    log: { loglevel: 'none' },
    inbounds,
    outbounds,
    routing: { domainStrategy: 'AsIs', rules },
  };

  const cfgFile = path.join(tempDir, `scan_${Date.now()}_${Math.random().toString(16).slice(2)}.json`);
  fs.writeFileSync(cfgFile, JSON.stringify(configObj), 'utf8');

  const proc = spawn(xrayBinPath, ['run', '-c', cfgFile], {
    windowsHide: true,
    stdio: ['ignore', 'ignore', 'pipe'],
  });

  let stderrBuf = '';
  proc.stderr.on('data', (d) => {
    if (stderrBuf.length < 2048) stderrBuf += d.toString('utf8');
  });

  const killProc = () => {
    try {
      if (!proc.killed) proc.kill();
    } catch (_) {}
  };

  const onAbort = () => killProc();
  if (signal) signal.addEventListener('abort', onAbort, { once: true });

  try {
    const ready = await waitForPortOpen(ports[0], 4000);
    if (!ready || (signal && signal.aborted)) {
      const errMsg = signal && signal.aborted
        ? 'Scan cancelled'
        : `Scanner Xray startup failed${stderrBuf ? ': ' + stderrBuf.trim().slice(0, 140) : ''}`;
      for (const item of runnable) {
        onResult({ configId: item.cfg.id, ok: false, latencyMs: null, error: errMsg });
      }
      return;
    }

    await Promise.all(
      runnable.map(async (item) => {
        if (signal && signal.aborted) {
          onResult({ configId: item.cfg.id, ok: false, latencyMs: null, error: 'Cancelled' });
          return;
        }
        const first = await probeThroughSocks5({
          socksHost: '127.0.0.1',
          socksPort: item.port,
          testUrl,
          timeoutMs,
        });
        if (!first.ok) {
          onResult({ configId: item.cfg.id, ok: false, latencyMs: null, error: first.error });
          return;
        }
        if (mode === 'warm' && !(signal && signal.aborted)) {
          const second = await probeThroughSocks5({
            socksHost: '127.0.0.1',
            socksPort: item.port,
            testUrl,
            timeoutMs,
          });
          const best = second.ok ? second : first;
          onResult({ configId: item.cfg.id, ok: true, latencyMs: best.latencyMs });
        } else {
          onResult({ configId: item.cfg.id, ok: true, latencyMs: first.latencyMs });
        }
      })
    );
  } finally {
    if (signal) signal.removeEventListener('abort', onAbort);
    killProc();
    try {
      fs.unlinkSync(cfgFile);
    } catch (_) {}
  }
}

// ============================================================================
// PUBLIC SCANNER ENTRY POINT
// ============================================================================
async function scanConfigs(configs, options) {
  const {
    method = 'https',
    mode = 'warm',
    concurrency = 8,
    timeoutMs = 5000,
    testUrl = 'https://www.gstatic.com/generate_204',
    xrayBinPath = null,
    tempDir = '',
    signal = null,
    onResult = () => {},
  } = options || {};

  const safeConcurrency = Math.max(1, Math.min(32, parseInt(concurrency, 10) || 8));

  if (method === 'https' && xrayBinPath) {
    // Run batches of `safeConcurrency` simultaneously inside one temporary Xray instance per batch
    for (let i = 0; i < configs.length; i += safeConcurrency) {
      if (signal && signal.aborted) break;
      const batch = configs.slice(i, i + safeConcurrency);
      await scanHttpsBatch(batch, {
        xrayBinPath,
        tempDir,
        mode,
        timeoutMs,
        testUrl,
        signal,
        onResult,
      });
    }
    return;
  }

  // TCP Ping mode with worker pool
  let idx = 0;
  const worker = async () => {
    while (idx < configs.length) {
      if (signal && signal.aborted) return;
      const cfg = configs[idx++];
      const res = await testTcpConfig(cfg, { mode, timeoutMs });
      onResult({ configId: cfg.id, ok: res.ok, latencyMs: res.latencyMs, error: res.error || null });
    }
  };

  const workers = Array.from({ length: Math.min(safeConcurrency, configs.length) }, () => worker());
  await Promise.all(workers);
}

module.exports = {
  tcpConnectOnce,
  probeThroughSocks5,
  scanConfigs,
};