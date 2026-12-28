'use strict';

const http = require('http');
const https = require('https');
const crypto = require('crypto');

const MAX_SUB_BYTES = 10 * 1024 * 1024; // 10 MB hard cap
const MAX_REDIRECTS = 5;
const FETCH_TIMEOUT_MS = 20000;

// ============================================================================
// COUNTRY DATABASE & DETECTOR (Flags, Names EN/FA, ISO2 tokens)
// ============================================================================
const COUNTRIES = {
  DE: { name: 'Germany', aliases: ['germany', 'deutschland', 'frankfurt', 'berlin', 'munich', 'nuremberg', 'falkenstein', 'آلمان'] },
  FI: { name: 'Finland', aliases: ['finland', 'helsinki', 'tuusula', 'فنلاند'] },
  TR: { name: 'Turkey', aliases: ['turkey', 'turkiye', 'türkiye', 'istanbul', 'ankara', 'izmir', 'ترکیه'] },
  NL: { name: 'Netherlands', aliases: ['netherlands', 'holland', 'amsterdam', 'rotterdam', 'هلند'] },
  US: { name: 'United States', aliases: ['united states', 'usa', 'america', 'new york', 'los angeles', 'dallas', 'miami', 'seattle', 'chicago', 'san jose', 'ashburn', 'virginia', 'california', 'آمریکا'] },
  GB: { name: 'United Kingdom', aliases: ['united kingdom', 'britain', 'england', 'london', 'manchester', 'انگلیس', 'بریتانیا'] },
  FR: { name: 'France', aliases: ['france', 'paris', 'marseille', 'strasbourg', 'فرانسه'] },
  CA: { name: 'Canada', aliases: ['canada', 'toronto', 'montreal', 'vancouver', 'کانادا'] },
  SE: { name: 'Sweden', aliases: ['sweden', 'stockholm', 'سوئد'] },
  CH: { name: 'Switzerland', aliases: ['switzerland', 'zurich', 'zürich', 'geneva', 'سوئیس'] },
  SG: { name: 'Singapore', aliases: ['singapore', 'سنگاپور'] },
  JP: { name: 'Japan', aliases: ['japan', 'tokyo', 'osaka', 'ژاپن'] },
  KR: { name: 'South Korea', aliases: ['south korea', 'korea', 'seoul', 'کره'] },
  AU: { name: 'Australia', aliases: ['australia', 'sydney', 'melbourne', 'استرالیا'] },
  PL: { name: 'Poland', aliases: ['poland', 'warsaw', 'لهستان'] },
  IT: { name: 'Italy', aliases: ['italy', 'milan', 'rome', 'ایتالیا'] },
  ES: { name: 'Spain', aliases: ['spain', 'madrid', 'barcelona', 'اسپانیا'] },
  AT: { name: 'Austria', aliases: ['austria', 'vienna', 'اتریش'] },
  BE: { name: 'Belgium', aliases: ['belgium', 'brussels', 'بلژیک'] },
  NO: { name: 'Norway', aliases: ['norway', 'oslo', 'نروژ'] },
  DK: { name: 'Denmark', aliases: ['denmark', 'copenhagen', 'دانمارک'] },
  CZ: { name: 'Czechia', aliases: ['czech', 'czechia', 'prague', 'چک'] },
  RO: { name: 'Romania', aliases: ['romania', 'bucharest', 'رومانی'] },
  UA: { name: 'Ukraine', aliases: ['ukraine', 'kyiv', 'kiev', 'اوکراین'] },
  RU: { name: 'Russia', aliases: ['russia', 'moscow', 'saint petersburg', 'روسیه'] },
  AE: { name: 'UAE', aliases: ['uae', 'emirates', 'dubai', 'abu dhabi', 'امارات', 'دبی'] },
  IN: { name: 'India', aliases: ['india', 'mumbai', 'bangalore', 'delhi', 'هند'] },
  HK: { name: 'Hong Kong', aliases: ['hong kong', 'hongkong', 'هنگ کنگ'] },
  TW: { name: 'Taiwan', aliases: ['taiwan', 'taipei', 'تایوان'] },
  BR: { name: 'Brazil', aliases: ['brazil', 'sao paulo', 'برزیل'] },
  IE: { name: 'Ireland', aliases: ['ireland', 'dublin', 'ایرلند'] },
  PT: { name: 'Portugal', aliases: ['portugal', 'lisbon', 'پرتغال'] },
  GR: { name: 'Greece', aliases: ['greece', 'athens', 'یونان'] },
  HU: { name: 'Hungary', aliases: ['hungary', 'budapest', 'مجارستان'] },
  BG: { name: 'Bulgaria', aliases: ['bulgaria', 'sofia', 'بلغارستان'] },
  LV: { name: 'Latvia', aliases: ['latvia', 'riga', 'لتونی'] },
  LT: { name: 'Lithuania', aliases: ['lithuania', 'vilnius', 'لیتوانی'] },
  EE: { name: 'Estonia', aliases: ['estonia', 'tallinn', 'استونی'] },
  MD: { name: 'Moldova', aliases: ['moldova', 'chisinau', 'مولداوی'] },
  KZ: { name: 'Kazakhstan', aliases: ['kazakhstan', 'almaty', 'قزاقستان'] },
  AM: { name: 'Armenia', aliases: ['armenia', 'yerevan', 'ارمنستان'] },
  GE: { name: 'Georgia', aliases: ['georgia', 'tbilisi', 'گرجستان'] },
  IL: { name: 'Israel', aliases: ['israel', 'tel aviv'] },
  ZA: { name: 'South Africa', aliases: ['south africa', 'johannesburg'] },
  MX: { name: 'Mexico', aliases: ['mexico'] },
  AR: { name: 'Argentina', aliases: ['argentina', 'buenos aires'] },
  CL: { name: 'Chile', aliases: ['chile', 'santiago'] },
  LU: { name: 'Luxembourg', aliases: ['luxembourg', 'لوکزامبورگ'] },
  IS: { name: 'Iceland', aliases: ['iceland', 'reykjavik', 'ایسلند'] },
  SK: { name: 'Slovakia', aliases: ['slovakia', 'bratislava'] },
  RS: { name: 'Serbia', aliases: ['serbia', 'belgrade'] },
  CY: { name: 'Cyprus', aliases: ['cyprus', 'قبرس'] },
  AL: { name: 'Albania', aliases: ['albania', 'tirana'] },
  IR: { name: 'Iran', aliases: ['iran', 'tehran', 'ایران'] },
  VN: { name: 'Vietnam', aliases: ['vietnam', 'hanoi', 'ho chi minh'] },
  TH: { name: 'Thailand', aliases: ['thailand', 'bangkok'] },
  MY: { name: 'Malaysia', aliases: ['malaysia', 'kuala lumpur'] },
  ID: { name: 'Indonesia', aliases: ['indonesia', 'jakarta'] },
  PH: { name: 'Philippines', aliases: ['philippines', 'manila'] },
  NZ: { name: 'New Zealand', aliases: ['new zealand', 'auckland'] },
};

// Ambiguous 2-letter codes that collide with common proxy terms unless bracketed/flagged
const AMBIGUOUS_ISO = new Set(['IN', 'ID', 'IS', 'IT', 'OR', 'TO', 'WS', 'GR', 'AL', 'AM', 'AT', 'BE', 'NO', 'ME']);

function detectCountry(name, host = '') {
  const combined = `${name || ''} ${host || ''}`;

  // 1. Unicode Regional Indicator Emoji Flag (e.g. 🇩🇪 -> DE)
  const chars = Array.from(combined);
  for (let i = 0; i < chars.length - 1; i++) {
    const c1 = chars[i].codePointAt(0);
    const c2 = chars[i + 1].codePointAt(0);
    if (c1 >= 0x1f1e6 && c1 <= 0x1f1ff && c2 >= 0x1f1e6 && c2 <= 0x1f1ff) {
      const code = String.fromCharCode(65 + (c1 - 0x1f1e6), 65 + (c2 - 0x1f1e6));
      if (COUNTRIES[code]) {
        return { countryCode: code, countryName: COUNTRIES[code].name };
      }
      return { countryCode: code, countryName: code };
    }
  }

  // 2. Explicit country / city names (EN + FA)
  const lower = combined.toLowerCase();
  for (const [code, info] of Object.entries(COUNTRIES)) {
    for (const alias of info.aliases) {
      if (/^[a-z\s]+$/.test(alias)) {
        const re = new RegExp(`(?:^|[^a-z])${escapeRegex(alias)}(?:$|[^a-z])`, 'i');
        if (re.test(lower)) {
          return { countryCode: code, countryName: info.name };
        }
      } else if (combined.includes(alias)) {
        return { countryCode: code, countryName: info.name };
      }
    }
  }

  // 3. Explicit bracketed ISO code like [DE], (NL), | FI |
  const bracketRe = /[\[\(\|]\s*([A-Z]{2})\s*[\]\)\|]/g;
  let m;
  while ((m = bracketRe.exec(name || '')) !== null) {
    const code = m[1].toUpperCase();
    if (COUNTRIES[code]) return { countryCode: code, countryName: COUNTRIES[code].name };
  }

  // 4. Standalone ISO2 token like "DE-01", "NL_2", "FI 110ms"
  const tokenRe = /(?:^|[\s\-_|/])([A-Z]{2})(?=$|[\s\-_|/\d])/g;
  while ((m = tokenRe.exec(name || '')) !== null) {
    const code = m[1].toUpperCase();
    if (COUNTRIES[code] && !AMBIGUOUS_ISO.has(code)) {
      return { countryCode: code, countryName: COUNTRIES[code].name };
    }
  }

  // 5. UK shorthand -> GB
  if (/(?:^|[^a-z])uk(?:$|[^a-z])/i.test(name || '')) {
    return { countryCode: 'GB', countryName: COUNTRIES.GB.name };
  }

  return { countryCode: 'XX', countryName: 'Unknown' };
}

function escapeRegex(s) {
  return s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

function makeId(prefix = 'id') {
  return `${prefix}_${crypto.randomBytes(6).toString('hex')}`;
}

function decodeBase64Flexible(str) {
  const cleaned = String(str || '')
    .trim()
    .replace(/\s+/g, '')
    .replace(/-/g, '+')
    .replace(/_/g, '/');
  if (!cleaned) return '';
  const pad = cleaned.length % 4;
  const padded = pad ? cleaned + '='.repeat(4 - pad) : cleaned;
  return Buffer.from(padded, 'base64').toString('utf8');
}

function safeDecodeURIComponent(str) {
  try {
    return decodeURIComponent(str || '');
  } catch (_) {
    return str || '';
  }
}

// ============================================================================
// SUBSCRIPTION URL VALIDATION & FETCHING (SSRF + SIZE CAP + REDIRECT CAP)
// ============================================================================
function isPrivateHost(hostname) {
  const h = String(hostname || '').toLowerCase().replace(/^\[|\]$/g, '');
  if (!h) return true;
  if (h === 'localhost' || h === '::1' || h === '0.0.0.0' || h.endsWith('.local')) return true;
  if (/^127\./.test(h)) return true;
  if (/^10\./.test(h)) return true;
  if (/^192\.168\./.test(h)) return true;
  if (/^169\.254\./.test(h)) return true;
  const m172 = h.match(/^172\.(\d+)\./);
  if (m172) {
    const n = parseInt(m172[1], 10);
    if (n >= 16 && n <= 31) return true;
  }
  if (/^fc|^fd|^fe80:/i.test(h)) return true;
  return false;
}

function validateSubscriptionUrl(rawUrl) {
  const trimmed = String(rawUrl || '').trim();
  if (!trimmed) throw new Error('Subscription URL is empty.');
  let parsed;
  try {
    parsed = new URL(trimmed);
  } catch (_) {
    throw new Error('Invalid URL format. Expected https:// or http:// link.');
  }
  if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') {
    throw new Error(`Unsupported URL scheme "${parsed.protocol}". Only http:// and https:// are allowed.`);
  }
  if (isPrivateHost(parsed.hostname)) {
    throw new Error('Local or private network URLs are blocked for security.');
  }
  return parsed.toString();
}

function inferSourceName(urlStr) {
  try {
    const u = new URL(urlStr);
    const host = u.hostname.replace(/^www\./, '');
    const segs = u.pathname.split('/').filter(Boolean);
    if (host.includes('github') && segs.length >= 2) {
      return `${segs[0]}/${segs[1]}`.slice(0, 32);
    }
    if (segs.length > 0) {
      const last = segs[segs.length - 1].replace(/\.(txt|yaml|yml|json)$/i, '');
      if (last && last.length <= 24) return last;
    }
    return host.slice(0, 32);
  } catch (_) {
    return 'Subscription';
  }
}

function fetchSubscription(urlStr, redirectCount = 0) {
  return new Promise((resolve, reject) => {
    let validUrl;
    try {
      validUrl = validateSubscriptionUrl(urlStr);
    } catch (err) {
      reject(err);
      return;
    }

    const u = new URL(validUrl);
    const client = u.protocol === 'https:' ? https : http;

    const req = client.get(
      validUrl,
      {
        headers: {
          'User-Agent': 'ArminNg/1.2.6 (Windows; Xray)',
          Accept: '*/*',
        },
        timeout: FETCH_TIMEOUT_MS,
      },
      (res) => {
        if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
          res.resume();
          if (redirectCount >= MAX_REDIRECTS) {
            reject(new Error('Too many HTTP redirects while fetching subscription.'));
            return;
          }
          const nextUrl = new URL(res.headers.location, validUrl).toString();
          fetchSubscription(nextUrl, redirectCount + 1).then(resolve, reject);
          return;
        }

        if (res.statusCode < 200 || res.statusCode >= 300) {
          res.resume();
          reject(new Error(`Server responded with HTTP ${res.statusCode}`));
          return;
        }

        const contentLen = parseInt(res.headers['content-length'] || '0', 10);
        if (contentLen > MAX_SUB_BYTES) {
          res.destroy();
          reject(new Error(`Subscription exceeds ${MAX_SUB_BYTES / 1024 / 1024} MB size cap.`));
          return;
        }

        const chunks = [];
        let total = 0;
        res.on('data', (chunk) => {
          total += chunk.length;
          if (total > MAX_SUB_BYTES) {
            res.destroy(new Error(`Subscription exceeded ${MAX_SUB_BYTES / 1024 / 1024} MB size cap.`));
            return;
          }
          chunks.push(chunk);
        });
        res.on('end', () => {
          resolve(Buffer.concat(chunks).toString('utf8'));
        });
        res.on('error', reject);
      }
    );

    req.on('timeout', () => {
      req.destroy(new Error('Subscription download timed out.'));
    });
    req.on('error', reject);
  });
}

// ============================================================================
// PROTOCOL PARSERS (vmess, vless, trojan, ss, hysteria2, Clash YAML, JSON)
// ============================================================================
function parseVmessUri(uri, sourceId) {
  const payload = uri.slice('vmess://'.length).trim();
  let jsonStr;
  try {
    jsonStr = decodeBase64Flexible(payload);
    const obj = JSON.parse(jsonStr);
    const host = String(obj.add || '').trim();
    const port = parseInt(obj.port, 10);
    const uuid = String(obj.id || '').trim();
    if (!host || !port || !uuid) return null;

    const transport = String(obj.net || 'tcp').toLowerCase();
    const tls = String(obj.tls || '').toLowerCase() === 'tls' ? 'tls' : 'none';
    const name = String(obj.ps || `${host}:${port}`).trim();
    const country = detectCountry(name, host);

    return {
      id: makeId('cfg'),
      sourceId,
      protocol: 'vmess',
      name,
      host,
      port,
      transport,
      tls,
      countryCode: country.countryCode,
      countryName: country.countryName,
      raw: uri,
      parsed: {
        uuid,
        alterId: parseInt(obj.aid || '0', 10) || 0,
        security: String(obj.scy || 'auto'),
        network: transport,
        headerType: String(obj.type || 'none'),
        host: String(obj.host || ''),
        path: String(obj.path || ''),
        tls,
        sni: String(obj.sni || obj.host || ''),
        alpn: obj.alpn ? String(obj.alpn).split(',').map((s) => s.trim()).filter(Boolean) : [],
        fingerprint: String(obj.fp || ''),
        allowInsecure: Boolean(obj.insecure || obj.skipCertVerify),
      },
      pingMs: null,
      verified: false,
      lastTestedAt: null,
    };
  } catch (_) {
    return null;
  }
}

function parseVlessUri(uri, sourceId) {
  let u;
  try {
    u = new URL(uri);
  } catch (_) {
    return null;
  }
  const uuid = safeDecodeURIComponent(u.username);
  const host = u.hostname.replace(/^\[|\]$/g, '');
  const port = parseInt(u.port || '443', 10);
  if (!uuid || !host || !port) return null;

  const q = u.searchParams;
  const transport = (q.get('type') || 'tcp').toLowerCase();
  const security = (q.get('security') || 'none').toLowerCase();
  const name = safeDecodeURIComponent(u.hash.replace(/^#/, '')).trim() || `${host}:${port}`;
  const country = detectCountry(name, host);

  return {
    id: makeId('cfg'),
    sourceId,
    protocol: 'vless',
    name,
    host,
    port,
    transport,
    tls: security,
    countryCode: country.countryCode,
    countryName: country.countryName,
    raw: uri,
    parsed: {
      uuid,
      encryption: q.get('encryption') || 'none',
      flow: q.get('flow') || '',
      network: transport,
      headerType: q.get('headerType') || 'none',
      host: q.get('host') || '',
      path: safeDecodeURIComponent(q.get('path') || ''),
      serviceName: safeDecodeURIComponent(q.get('serviceName') || ''),
      mode: q.get('mode') || '',
      security,
      sni: q.get('sni') || q.get('host') || '',
      alpn: (q.get('alpn') || '').split(',').map((s) => s.trim()).filter(Boolean),
      fingerprint: q.get('fp') || 'chrome',
      pbk: q.get('pbk') || '',
      sid: q.get('sid') || '',
      spx: safeDecodeURIComponent(q.get('spx') || ''),
      allowInsecure: q.get('allowInsecure') === '1' || q.get('insecure') === '1',
    },
    pingMs: null,
    verified: false,
    lastTestedAt: null,
  };
}

function parseTrojanUri(uri, sourceId) {
  let u;
  try {
    u = new URL(uri);
  } catch (_) {
    return null;
  }
  const password = safeDecodeURIComponent(u.username);
  const host = u.hostname.replace(/^\[|\]$/g, '');
  const port = parseInt(u.port || '443', 10);
  if (!password || !host || !port) return null;

  const q = u.searchParams;
  const transport = (q.get('type') || 'tcp').toLowerCase();
  const security = (q.get('security') || 'tls').toLowerCase();
  const name = safeDecodeURIComponent(u.hash.replace(/^#/, '')).trim() || `${host}:${port}`;
  const country = detectCountry(name, host);

  return {
    id: makeId('cfg'),
    sourceId,
    protocol: 'trojan',
    name,
    host,
    port,
    transport,
    tls: security,
    countryCode: country.countryCode,
    countryName: country.countryName,
    raw: uri,
    parsed: {
      password,
      network: transport,
      headerType: q.get('headerType') || 'none',
      host: q.get('host') || '',
      path: safeDecodeURIComponent(q.get('path') || ''),
      serviceName: safeDecodeURIComponent(q.get('serviceName') || ''),
      security,
      sni: q.get('sni') || q.get('peer') || q.get('host') || host,
      alpn: (q.get('alpn') || '').split(',').map((s) => s.trim()).filter(Boolean),
      fingerprint: q.get('fp') || '',
      pbk: q.get('pbk') || '',
      sid: q.get('sid') || '',
      allowInsecure: q.get('allowInsecure') === '1' || q.get('insecure') === '1',
    },
    pingMs: null,
    verified: false,
    lastTestedAt: null,
  };
}

function parseShadowsocksUri(uri, sourceId) {
  try {
    const withoutScheme = uri.slice('ss://'.length).trim();
    const hashIdx = withoutScheme.indexOf('#');
    const name = hashIdx >= 0 ? safeDecodeURIComponent(withoutScheme.slice(hashIdx + 1)).trim() : '';
    let mainPart = hashIdx >= 0 ? withoutScheme.slice(0, hashIdx) : withoutScheme;

    // Strip query params if present (plugin etc.)
    const qIdx = mainPart.indexOf('?');
    if (qIdx >= 0) mainPart = mainPart.slice(0, qIdx);

    let method = '';
    let password = '';
    let host = '';
    let port = 0;

    if (mainPart.includes('@')) {
      const atIdx = mainPart.lastIndexOf('@');
      const userInfoRaw = mainPart.slice(0, atIdx);
      const hostPort = mainPart.slice(atIdx + 1);

      let userInfo = safeDecodeURIComponent(userInfoRaw);
      if (!userInfo.includes(':')) {
        userInfo = decodeBase64Flexible(userInfoRaw);
      }
      const colonIdx = userInfo.indexOf(':');
      if (colonIdx < 0) return null;
      method = userInfo.slice(0, colonIdx);
      password = userInfo.slice(colonIdx + 1);

      const hp = splitHostPort(hostPort);
      host = hp.host;
      port = hp.port;
    } else {
      // Legacy full-base64: method:password@host:port
      const decoded = decodeBase64Flexible(mainPart);
      const atIdx = decoded.lastIndexOf('@');
      if (atIdx < 0) return null;
      const userInfo = decoded.slice(0, atIdx);
      const hostPort = decoded.slice(atIdx + 1);
      const colonIdx = userInfo.indexOf(':');
      if (colonIdx < 0) return null;
      method = userInfo.slice(0, colonIdx);
      password = userInfo.slice(colonIdx + 1);
      const hp = splitHostPort(hostPort);
      host = hp.host;
      port = hp.port;
    }

    if (!method || !host || !port) return null;
    const finalName = name || `${host}:${port}`;
    const country = detectCountry(finalName, host);

    return {
      id: makeId('cfg'),
      sourceId,
      protocol: 'ss',
      name: finalName,
      host,
      port,
      transport: 'tcp',
      tls: 'none',
      countryCode: country.countryCode,
      countryName: country.countryName,
      raw: uri,
      parsed: {
        method,
        password,
      },
      pingMs: null,
      verified: false,
      lastTestedAt: null,
    };
  } catch (_) {
    return null;
  }
}

function parseHysteria2Uri(uri, sourceId) {
  let u;
  try {
    const normalized = uri.replace(/^hy2:\/\//i, 'hysteria2://');
    u = new URL(normalized);
  } catch (_) {
    return null;
  }
  const auth = safeDecodeURIComponent(u.username + (u.password ? `:${u.password}` : ''));
  const host = u.hostname.replace(/^\[|\]$/g, '');
  const port = parseInt(u.port || '443', 10);
  if (!host || !port) return null;

  const q = u.searchParams;
  const name = safeDecodeURIComponent(u.hash.replace(/^#/, '')).trim() || `${host}:${port}`;
  const country = detectCountry(name, host);

  return {
    id: makeId('cfg'),
    sourceId,
    protocol: 'hysteria2',
    name,
    host,
    port,
    transport: 'quic',
    tls: 'tls',
    countryCode: country.countryCode,
    countryName: country.countryName,
    raw: uri,
    parsed: {
      password: auth,
      sni: q.get('sni') || host,
      obfs: q.get('obfs') || '',
      obfsPassword: q.get('obfs-password') || '',
      allowInsecure: q.get('insecure') === '1' || q.get('allowInsecure') === '1',
      pinSHA256: q.get('pinSHA256') || '',
    },
    pingMs: null,
    verified: false,
    lastTestedAt: null,
  };
}

function splitHostPort(hostPort) {
  const s = String(hostPort || '').trim();
  if (s.startsWith('[')) {
    const end = s.indexOf(']');
    if (end < 0) return { host: '', port: 0 };
    const host = s.slice(1, end);
    const port = parseInt(s.slice(end + 2), 10) || 0;
    return { host, port };
  }
  const idx = s.lastIndexOf(':');
  if (idx < 0) return { host: s, port: 0 };
  return {
    host: s.slice(0, idx),
    port: parseInt(s.slice(idx + 1), 10) || 0,
  };
}

function parseSingleUri(line, sourceId) {
  const trimmed = String(line || '').trim();
  if (!trimmed) return null;
  if (/^vmess:\/\//i.test(trimmed)) return parseVmessUri(trimmed, sourceId);
  if (/^vless:\/\//i.test(trimmed)) return parseVlessUri(trimmed, sourceId);
  if (/^trojan:\/\//i.test(trimmed)) return parseTrojanUri(trimmed, sourceId);
  if (/^ss:\/\//i.test(trimmed)) return parseShadowsocksUri(trimmed, sourceId);
  if (/^(hy2|hysteria2):\/\//i.test(trimmed)) return parseHysteria2Uri(trimmed, sourceId);
  return null;
}

// ============================================================================
// BASIC CLASH YAML PARSER (handles flow-style `{ ... }` and block-style proxies)
// ============================================================================
function parseInlineYamlObject(str) {
  const inner = str.trim().replace(/^\{/, '').replace(/\}$/, '');
  const obj = {};
  let key = '';
  let val = '';
  let inKey = true;
  let quote = null;
  let depth = 0;

  const commit = () => {
    const k = key.trim().replace(/^["']|["']$/g, '');
    let v = val.trim();
    if (k) {
      if ((v.startsWith('"') && v.endsWith('"')) || (v.startsWith("'") && v.endsWith("'"))) {
        v = v.slice(1, -1);
      } else if (v === 'true') v = true;
      else if (v === 'false') v = false;
      else if (/^\d+$/.test(v)) v = parseInt(v, 10);
      else if (v.startsWith('{') && v.endsWith('}')) v = parseInlineYamlObject(v);
      obj[k] = v;
    }
    key = '';
    val = '';
    inKey = true;
  };

  for (let i = 0; i < inner.length; i++) {
    const ch = inner[i];
    if (quote) {
      if (ch === quote && inner[i - 1] !== '\\') quote = null;
      if (inKey) key += ch;
      else val += ch;
      continue;
    }
    if (ch === '"' || ch === "'") {
      quote = ch;
      if (inKey) key += ch;
      else val += ch;
      continue;
    }
    if (ch === '{' || ch === '[') depth++;
    if (ch === '}' || ch === ']') depth = Math.max(0, depth - 1);

    if (depth === 0 && ch === ':' && inKey) {
      inKey = false;
      continue;
    }
    if (depth === 0 && ch === ',') {
      commit();
      continue;
    }
    if (inKey) key += ch;
    else val += ch;
  }
  commit();
  return obj;
}

function parseClashYaml(text, sourceId) {
  if (!/(?:^|\n)proxies\s*:/m.test(text)) return [];
  const lines = text.split(/\r?\n/);
  const rawObjects = [];
  let inProxies = false;
  let current = null;
  let subKey = null;

  for (const line of lines) {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith('#')) continue;

    if (/^proxies\s*:/i.test(line)) {
      inProxies = true;
      continue;
    }
    if (inProxies && /^\S/.test(line) && !line.startsWith('-')) {
      break; // Next top-level section
    }
    if (!inProxies) continue;

    if (/^\s*-\s*\{.*\}\s*$/.test(line)) {
      if (current) {
        rawObjects.push(current);
        current = null;
      }
      const braceStart = line.indexOf('{');
      rawObjects.push(parseInlineYamlObject(line.slice(braceStart)));
      continue;
    }

    if (/^\s*-\s+\S+/.test(line)) {
      if (current) rawObjects.push(current);
      current = {};
      subKey = null;
      const rest = line.replace(/^\s*-\s+/, '');
      const kv = rest.match(/^([^:]+):\s*(.*)$/);
      if (kv) {
        current[kv[1].trim()] = cleanYamlScalar(kv[2]);
      }
      continue;
    }

    if (current) {
      const indent = line.search(/\S/);
      const kv = trimmed.match(/^([^:]+):\s*(.*)$/);
      if (kv) {
        const k = kv[1].trim();
        const vRaw = kv[2].trim();
        if (indent >= 6 && subKey && typeof current[subKey] === 'object') {
          current[subKey][k] = cleanYamlScalar(vRaw);
        } else if (!vRaw) {
          current[k] = {};
          subKey = k;
        } else {
          current[k] = vRaw.startsWith('{') && vRaw.endsWith('}') ? parseInlineYamlObject(vRaw) : cleanYamlScalar(vRaw);
          subKey = null;
        }
      }
    }
  }
  if (current) rawObjects.push(current);

  const nodes = [];
  for (const p of rawObjects) {
    const node = clashProxyToConfig(p, sourceId);
    if (node) nodes.push(node);
  }
  return nodes;
}

function cleanYamlScalar(raw) {
  let v = String(raw || '').trim();
  if ((v.startsWith('"') && v.endsWith('"')) || (v.startsWith("'") && v.endsWith("'"))) {
    return v.slice(1, -1);
  }
  if (v === 'true') return true;
  if (v === 'false') return false;
  if (/^\d+$/.test(v)) return parseInt(v, 10);
  return v;
}

function clashProxyToConfig(p, sourceId) {
  if (!p || !p.type || !p.server || !p.port) return null;
  const type = String(p.type).toLowerCase();
  const host = String(p.server).trim();
  const port = parseInt(p.port, 10);
  const name = String(p.name || `${host}:${port}`).trim();
  const country = detectCountry(name, host);
  const wsOpts = p['ws-opts'] || {};
  const grpcOpts = p['grpc-opts'] || {};
  const realityOpts = p['reality-opts'] || {};

  if (type === 'vmess' && p.uuid) {
    const transport = String(p.network || 'tcp').toLowerCase();
    const tls = p.tls ? 'tls' : 'none';
    return {
      id: makeId('cfg'),
      sourceId,
      protocol: 'vmess',
      name,
      host,
      port,
      transport,
      tls,
      countryCode: country.countryCode,
      countryName: country.countryName,
      raw: `clash-vmess://${p.uuid}@${host}:${port}#${encodeURIComponent(name)}`,
      parsed: {
        uuid: String(p.uuid),
        alterId: parseInt(p.alterId || '0', 10) || 0,
        security: String(p.cipher || 'auto'),
        network: transport,
        headerType: 'none',
        host: String((wsOpts.headers && wsOpts.headers.Host) || p.servername || ''),
        path: String(wsOpts.path || ''),
        tls,
        sni: String(p.servername || p.sni || ''),
        alpn: [],
        fingerprint: String(p['client-fingerprint'] || ''),
        allowInsecure: Boolean(p['skip-cert-verify']),
      },
      pingMs: null,
      verified: false,
      lastTestedAt: null,
    };
  }

  if (type === 'vless' && p.uuid) {
    const transport = String(p.network || 'tcp').toLowerCase();
    const hasReality = Boolean(realityOpts['public-key']);
    const security = hasReality ? 'reality' : p.tls ? 'tls' : 'none';
    return {
      id: makeId('cfg'),
      sourceId,
      protocol: 'vless',
      name,
      host,
      port,
      transport,
      tls: security,
      countryCode: country.countryCode,
      countryName: country.countryName,
      raw: `clash-vless://${p.uuid}@${host}:${port}#${encodeURIComponent(name)}`,
      parsed: {
        uuid: String(p.uuid),
        encryption: 'none',
        flow: String(p.flow || ''),
        network: transport,
        headerType: 'none',
        host: String((wsOpts.headers && wsOpts.headers.Host) || p.servername || ''),
        path: String(wsOpts.path || ''),
        serviceName: String(grpcOpts['grpc-service-name'] || ''),
        mode: '',
        security,
        sni: String(p.servername || p.sni || ''),
        alpn: [],
        fingerprint: String(p['client-fingerprint'] || 'chrome'),
        pbk: String(realityOpts['public-key'] || ''),
        sid: String(realityOpts['short-id'] || ''),
        spx: '',
        allowInsecure: Boolean(p['skip-cert-verify']),
      },
      pingMs: null,
      verified: false,
      lastTestedAt: null,
    };
  }

  if (type === 'trojan' && p.password) {
    const transport = String(p.network || 'tcp').toLowerCase();
    return {
      id: makeId('cfg'),
      sourceId,
      protocol: 'trojan',
      name,
      host,
      port,
      transport,
      tls: 'tls',
      countryCode: country.countryCode,
      countryName: country.countryName,
      raw: `clash-trojan://${encodeURIComponent(p.password)}@${host}:${port}#${encodeURIComponent(name)}`,
      parsed: {
        password: String(p.password),
        network: transport,
        headerType: 'none',
        host: String((wsOpts.headers && wsOpts.headers.Host) || p.sni || ''),
        path: String(wsOpts.path || ''),
        serviceName: String(grpcOpts['grpc-service-name'] || ''),
        security: 'tls',
        sni: String(p.sni || p.servername || host),
        alpn: [],
        fingerprint: String(p['client-fingerprint'] || ''),
        allowInsecure: Boolean(p['skip-cert-verify']),
      },
      pingMs: null,
      verified: false,
      lastTestedAt: null,
    };
  }

  if (type === 'ss' && p.cipher && p.password) {
    return {
      id: makeId('cfg'),
      sourceId,
      protocol: 'ss',
      name,
      host,
      port,
      transport: 'tcp',
      tls: 'none',
      countryCode: country.countryCode,
      countryName: country.countryName,
      raw: `clash-ss://${p.cipher}@${host}:${port}#${encodeURIComponent(name)}`,
      parsed: {
        method: String(p.cipher),
        password: String(p.password),
      },
      pingMs: null,
      verified: false,
      lastTestedAt: null,
    };
  }

  if (type === 'hysteria2' && p.password) {
    return {
      id: makeId('cfg'),
      sourceId,
      protocol: 'hysteria2',
      name,
      host,
      port,
      transport: 'quic',
      tls: 'tls',
      countryCode: country.countryCode,
      countryName: country.countryName,
      raw: `hy2://${encodeURIComponent(p.password)}@${host}:${port}#${encodeURIComponent(name)}`,
      parsed: {
        password: String(p.password),
        sni: String(p.sni || host),
        obfs: String(p.obfs || ''),
        obfsPassword: String(p['obfs-password'] || ''),
        allowInsecure: Boolean(p['skip-cert-verify']),
      },
      pingMs: null,
      verified: false,
      lastTestedAt: null,
    };
  }

  return null;
}

// ============================================================================
// MASTER SUBSCRIPTION / FILE CONTENT PARSER
// ============================================================================
function parseSubscriptionContent(rawText, sourceId) {
  const text = String(rawText || '').trim();
  if (!text) return [];

  const results = [];
  const seen = new Set();

  const pushUnique = (node) => {
    if (!node) return;
    const key = `${node.protocol}|${node.host}|${node.port}|${node.name}|${node.raw}`;
    if (seen.has(key)) return;
    seen.add(key);
    results.push(node);
  };

  // 1. Check JSON file (array of URI strings, array of objects, or Clash JSON)
  if (text.startsWith('[') || text.startsWith('{')) {
    try {
      const json = JSON.parse(text);
      if (Array.isArray(json)) {
        for (const item of json) {
          if (typeof item === 'string') {
            pushUnique(parseSingleUri(item, sourceId));
          } else if (item && typeof item === 'object') {
            if (item.raw && typeof item.raw === 'string') {
              pushUnique(parseSingleUri(item.raw, sourceId));
            } else {
              pushUnique(clashProxyToConfig(item, sourceId));
            }
          }
        }
        if (results.length > 0) return results;
      } else if (json && Array.isArray(json.proxies)) {
        for (const p of json.proxies) {
          pushUnique(clashProxyToConfig(p, sourceId));
        }
        if (results.length > 0) return results;
      }
    } catch (_) {
      // Fall through to text/base64/yaml
    }
  }

  // 2. Check Clash YAML
  if (/(?:^|\n)proxies\s*:/m.test(text)) {
    const yamlNodes = parseClashYaml(text, sourceId);
    if (yamlNodes.length > 0) {
      yamlNodes.forEach(pushUnique);
      return results;
    }
  }

  // 3. Direct URI lines
  const directLines = text.split(/\r?\n/);
  for (const line of directLines) {
    const n = parseSingleUri(line, sourceId);
    if (n) pushUnique(n);
  }
  if (results.length > 0) return results;

  // 4. Base64-encoded subscription body
  if (/^[A-Za-z0-9+/=_\-\s]+$/.test(text) && text.length >= 16) {
    try {
      const decoded = decodeBase64Flexible(text);
      if (decoded && /(vmess|vless|trojan|ss|hy2|hysteria2):\/\//i.test(decoded)) {
        for (const line of decoded.split(/\r?\n/)) {
          const n = parseSingleUri(line, sourceId);
          if (n) pushUnique(n);
        }
      } else if (decoded && /(?:^|\n)proxies\s*:/m.test(decoded)) {
        parseClashYaml(decoded, sourceId).forEach(pushUnique);
      }
    } catch (_) {
      // Not valid base64
    }
  }

  return results;
}

module.exports = {
  COUNTRIES,
  makeId,
  detectCountry,
  validateSubscriptionUrl,
  inferSourceName,
  fetchSubscription,
  parseSingleUri,
  parseSubscriptionContent,
};