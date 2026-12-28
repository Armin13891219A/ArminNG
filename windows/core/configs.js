'use strict';

const http = require('http');
const https = require('https');
const net = require('net');
const dns = require('dns');
const crypto = require('crypto');
const xrayCore = require('./xray');

const APP_VERSION = xrayCore.APP_VERSION || '1.0.1';
const MAX_SUB_BYTES = 10 * 1024 * 1024; // 10 MB hard cap
const MAX_REDIRECTS = 5;
const FETCH_TIMEOUT_MS = 20000;

// ============================================================================
// COUNTRY DATABASE & DETECTOR (Flags, ISO2, Names EN/FA)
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
  IR: { name: 'Iran', aliases: ['iran', 'tehran', 'ایران', 'تهران'] },
  VN: { name: 'Vietnam', aliases: ['vietnam', 'hanoi', 'ho chi minh'] },
  TH: { name: 'Thailand', aliases: ['thailand', 'bangkok'] },
  MY: { name: 'Malaysia', aliases: ['malaysia', 'kuala lumpur'] },
  ID: { name: 'Indonesia', aliases: ['indonesia', 'jakarta'] },
  PH: { name: 'Philippines', aliases: ['philippines', 'manila'] },
  NZ: { name: 'New Zealand', aliases: ['new zealand', 'auckland'] },
};

// Ambiguous 2-letter codes that collide with common proxy terms unless bracketed/flagged
const AMBIGUOUS_ISO = new Set(['IN', 'ID', 'IS', 'IT', 'OR', 'TO', 'WS', 'GR', 'AL', 'AM', 'AT', 'BE', 'NO', 'ME', 'IR']);

// Phrases in Persian/English server labels indicating target audience ("for Iran"), not server location
const IRAN_AUDIENCE_RE = /(?:مخصوص\s*ایران|برای\s*ایران|ویژه\s*ایران|ایرانسل|همراه\s*اول|رایتل|for\s+iran|iran\s*(?:cell|mci|mtn|ok|ready|direct|access))/i;

function matchAlias(combined, lower, aliases) {
  for (const alias of aliases) {
    if (/^[a-z\s]+$/.test(alias)) {
      const re = new RegExp(`(?:^|[^a-z])${escapeRegex(alias)}(?:$|[^a-z])`, 'i');
      if (re.test(lower)) return true;
    } else if (combined.includes(alias)) {
      return true;
    }
  }
  return false;
}

function detectCountry(name, host = '') {
  const safeName = String(name || '');
  const combined = `${safeName} ${host || ''}`;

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

  // 2. Explicit bracketed ISO code like [DE], (NL), | FI |
  const bracketRe = /[\[\(\|]\s*([A-Z]{2})\s*[\]\)\|]/g;
  let m;
  while ((m = bracketRe.exec(safeName)) !== null) {
    const code = m[1].toUpperCase();
    if (COUNTRIES[code]) return { countryCode: code, countryName: COUNTRIES[code].name };
  }

  // 3. Standalone ISO2 token like "DE-01", "NL_2", "FI 110ms"
  const tokenRe = /(?:^|[\s\-_|/])([A-Z]{2})(?=$|[\s\-_|/\d])/g;
  while ((m = tokenRe.exec(safeName)) !== null) {
    const code = m[1].toUpperCase();
    if (COUNTRIES[code] && !AMBIGUOUS_ISO.has(code)) {
      return { countryCode: code, countryName: COUNTRIES[code].name };
    }
  }

  // 4. Explicit non-IR country / city names (EN + FA) so "Germany مخصوص ایران" resolves to Germany
  const lower = combined.toLowerCase();
  for (const [code, info] of Object.entries(COUNTRIES)) {
    if (code === 'IR') continue;
    if (matchAlias(combined, lower, info.aliases)) {
      return { countryCode: code, countryName: info.name };
    }
  }

  // 5. UK shorthand -> GB
  if (/(?:^|[^a-z])uk(?:$|[^a-z])/i.test(safeName)) {
    return { countryCode: 'GB', countryName: COUNTRIES.GB.name };
  }

  // 6. Iran fallback only when not an audience tag ("مخصوص ایران" / "for Iran" / "Irancell")
  if (!IRAN_AUDIENCE_RE.test(combined) && matchAlias(combined, lower, COUNTRIES.IR.aliases)) {
    return { countryCode: 'IR', countryName: COUNTRIES.IR.name };
  }

  return { countryCode: 'XX', countryName: 'Unknown' };
}

function escapeRegex(s) {
  return s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

function makeId(prefix = 'id') {
  return `${prefix}_${crypto.randomBytes(6).toString('hex')}`;
}

function parseBool(val) {
  if (typeof val === 'boolean') return val;
  if (typeof val === 'number') return val === 1;
  const s = String(val || '').trim().toLowerCase();
  return s === '1' || s === 'true' || s === 'yes';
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

function tryParseUrl(rawUri) {
  const trimmed = String(rawUri || '').trim();
  try {
    return new URL(trimmed);
  } catch (_) {
    // Sanitize real-world proxy URIs with unencoded spaces or characters in fragment/userinfo
    try {
      const hashIdx = trimmed.indexOf('#');
      const main = hashIdx >= 0 ? trimmed.slice(0, hashIdx) : trimmed;
      const frag = hashIdx >= 0 ? trimmed.slice(hashIdx + 1) : '';
      const schemeEnd = main.indexOf('://');
      if (schemeEnd < 0) return null;
      const scheme = main.slice(0, schemeEnd + 3);
      const rest = main.slice(schemeEnd + 3);

      const qIdx = rest.indexOf('?');
      const authAndPath = qIdx >= 0 ? rest.slice(0, qIdx) : rest;
      const query = qIdx >= 0 ? rest.slice(qIdx) : '';

      const slashIdx = authAndPath.indexOf('/');
      let authority = slashIdx >= 0 ? authAndPath.slice(0, slashIdx) : authAndPath;
      const pathPart = slashIdx >= 0 ? authAndPath.slice(slashIdx) : '';

      const atIdx = authority.lastIndexOf('@');
      if (atIdx >= 0) {
        const userInfo = authority.slice(0, atIdx);
        const hostPort = authority.slice(atIdx + 1);
        const encodedUser = userInfo.replace(/[\s#@?\\<>"{}|^`\[\]]/g, (c) => encodeURIComponent(c));
        authority = `${encodedUser}@${hostPort}`;
      }

      const safeFrag = frag ? `#${encodeURIComponent(safeDecodeURIComponent(frag))}` : '';
      const rebuilt = `${scheme}${authority}${pathPart.replace(/\s/g, '%20')}${query.replace(/\s/g, '%20')}${safeFrag}`;
      return new URL(rebuilt);
    } catch (_) {
      return null;
    }
  }
}

// ============================================================================
// SUBSCRIPTION URL VALIDATION & FETCHING (DNS SSRF + PROXY + SIZE CAP)
// ============================================================================
function isPrivateIpv4(ip) {
  const parts = String(ip).split('.').map((n) => parseInt(n, 10));
  if (parts.length !== 4 || parts.some((n) => !Number.isInteger(n) || n < 0 || n > 255)) return true;
  const [a, b] = parts;
  if (a === 0) return true; // 0.0.0.0/8
  if (a === 10) return true; // 10.0.0.0/8
  if (a === 100 && b >= 64 && b <= 127) return true; // CGNAT 100.64.0.0/10
  if (a === 127) return true; // 127.0.0.0/8
  if (a === 169 && b === 254) return true; // Link-local
  if (a === 172 && b >= 16 && b <= 31) return true; // 172.16.0.0/12
  if (a === 192 && b === 168) return true; // 192.168.0.0/16
  if (a === 192 && b === 0 && parts[2] === 0) return true; // 192.0.0.0/24
  if (a === 198 && (b === 18 || b === 19)) return true; // Benchmark 198.18.0.0/15
  if (a >= 224) return true; // Multicast & Reserved
  return false;
}

function isPrivateIp(rawIp) {
  const ip = String(rawIp || '').toLowerCase().trim().replace(/^\[|\]$/g, '').split('%')[0];
  const ver = net.isIP(ip);
  if (ver === 4) return isPrivateIpv4(ip);
  if (ver !== 6) return false;

  if (ip === '::' || ip === '::1') return true;
  if (/^fc|^fd|^fe[89ab]|^ff/i.test(ip)) return true;

  // IPv4-mapped IPv6 dotted form: ::ffff:127.0.0.1
  const mappedDot = ip.match(/^::ffff:(\d+\.\d+\.\d+\.\d+)$/i);
  if (mappedDot) return isPrivateIpv4(mappedDot[1]);

  // IPv4-mapped IPv6 hex form normalized by WHATWG URL: ::ffff:7f00:1
  const mappedHex = ip.match(/^::ffff:([0-9a-f]{1,4}):([0-9a-f]{1,4})$/i);
  if (mappedHex) {
    const hi = parseInt(mappedHex[1], 16);
    const lo = parseInt(mappedHex[2], 16);
    const v4 = `${(hi >> 8) & 255}.${hi & 255}.${(lo >> 8) & 255}.${lo & 255}`;
    return isPrivateIpv4(v4);
  }

  // NAT64 well-known prefix 64:ff9b::/96
  if (/^64:ff9b:/i.test(ip)) return true;

  return false;
}

function isPrivateHost(hostname) {
  const h = String(hostname || '').toLowerCase().trim().replace(/^\[|\]$/g, '');
  if (!h) return true;
  if (
    h === 'localhost' ||
    h.endsWith('.localhost') ||
    h.endsWith('.local') ||
    h.endsWith('.internal') ||
    h === '::1' ||
    h === '::' ||
    h === '0.0.0.0'
  ) {
    return true;
  }
  if (net.isIP(h)) return isPrivateIp(h);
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

function resolveAndValidateHost(hostname) {
  return new Promise((resolve, reject) => {
    const clean = String(hostname || '').replace(/^\[|\]$/g, '');
    if (net.isIP(clean)) {
      if (isPrivateIp(clean)) {
        reject(new Error('Local or private network IP addresses are blocked for security.'));
      } else {
        resolve({ address: clean, family: net.isIP(clean) });
      }
      return;
    }

    dns.lookup(clean, { all: true, verbatim: true }, (err, records) => {
      if (err) {
        reject(err);
        return;
      }
      if (!Array.isArray(records) || records.length === 0) {
        reject(new Error(`Could not resolve hostname "${clean}".`));
        return;
      }
      for (const rec of records) {
        if (isPrivateIp(rec.address)) {
          reject(new Error(`Blocked subscription host "${clean}" resolving to private IP (${rec.address}).`));
          return;
        }
      }
      resolve(records[0]);
    });
  });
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

async function fetchSubscriptionOnce(urlStr, { proxyPort = null, signal = null } = {}, redirectCount = 0) {
  const validUrl = validateSubscriptionUrl(urlStr);
  const u = new URL(validUrl);

  let pinned = null;
  if (!proxyPort) {
    pinned = await resolveAndValidateHost(u.hostname);
  }

  return new Promise((resolve, reject) => {
    if (signal && signal.aborted) {
      reject(new Error('Subscription download cancelled.'));
      return;
    }

    const client = u.protocol === 'https:' ? https : http;
    const reqOpts = {
      headers: {
        'User-Agent': `ArminNg/${APP_VERSION} (Windows; Xray)`,
        Accept: '*/*',
      },
      timeout: FETCH_TIMEOUT_MS,
    };

    if (proxyPort) {
      reqOpts.agent = u.protocol === 'https:'
        ? xrayCore.createProxiedHttpsAgent(proxyPort, FETCH_TIMEOUT_MS, signal)
        : xrayCore.createProxiedHttpAgent(proxyPort, FETCH_TIMEOUT_MS, signal);
    } else if (pinned) {
      reqOpts.lookup = (_host, _opts, cb) => {
        if (typeof _opts === 'function') _opts(null, pinned.address, pinned.family);
        else cb(null, pinned.address, pinned.family);
      };
    }

    const req = client.get(validUrl, reqOpts, (res) => {
      if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
        res.resume();
        if (redirectCount >= MAX_REDIRECTS) {
          reject(new Error('Too many HTTP redirects while fetching subscription.'));
          return;
        }
        const nextUrl = new URL(res.headers.location, validUrl).toString();
        fetchSubscriptionOnce(nextUrl, { proxyPort, signal }, redirectCount + 1).then(resolve, reject);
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
    });

    const onAbort = () => req.destroy(new Error('Subscription download cancelled.'));
    if (signal) signal.addEventListener('abort', onAbort, { once: true });
    req.on('close', () => {
      if (signal) signal.removeEventListener('abort', onAbort);
    });
    req.on('timeout', () => {
      req.destroy(new Error('Subscription download timed out.'));
    });
    req.on('error', reject);
  });
}

async function fetchSubscription(urlStr, opts = {}) {
  const { proxyPort = null, signal = null } = opts || {};
  if (proxyPort) {
    try {
      return await fetchSubscriptionOnce(urlStr, { proxyPort, signal }, 0);
    } catch (err) {
      if (signal && signal.aborted) throw err;
      // If active VPN proxy failed, fall back cleanly to direct (with DNS SSRF protection)
      return fetchSubscriptionOnce(urlStr, { proxyPort: null, signal }, 0);
    }
  }
  return fetchSubscriptionOnce(urlStr, { proxyPort: null, signal }, 0);
}

// ============================================================================
// PROTOCOL PARSERS (vmess, vless, trojan, ss, hysteria2, Clash YAML, JSON)
// ============================================================================
function parseVmessUri(uri, sourceId) {
  const payload = uri.slice('vmess://'.length).trim();
  try {
    const jsonStr = decodeBase64Flexible(payload);
    const obj = JSON.parse(jsonStr);
    const host = String(obj.add || '').trim();
    const port = parseInt(obj.port, 10);
    const uuid = String(obj.id || '').trim();
    if (!host || !port || port < 1 || port > 65535 || !uuid) return null;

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
        cipher: String(obj.scy || 'auto'),
        network: transport,
        headerType: String(obj.type || 'none'),
        host: String(obj.host || ''),
        path: String(obj.path || ''),
        serviceName: String(obj.path || ''),
        mode: String(obj.type || ''),
        tls,
        sni: String(obj.sni || obj.host || ''),
        alpn: obj.alpn ? String(obj.alpn).split(',').map((s) => s.trim()).filter(Boolean) : [],
        fingerprint: String(obj.fp || ''),
        allowInsecure: parseBool(obj.insecure) || parseBool(obj.skipCertVerify) || parseBool(obj.allowInsecure),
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
  const u = tryParseUrl(uri);
  if (!u) return null;
  const uuid = safeDecodeURIComponent(u.username);
  const host = u.hostname.replace(/^\[|\]$/g, '');
  const port = parseInt(u.port || '443', 10);
  if (!uuid || !host || !port || port < 1 || port > 65535) return null;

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
      path: q.get('path') || '',
      serviceName: q.get('serviceName') || '',
      mode: q.get('mode') || '',
      security,
      sni: q.get('sni') || q.get('host') || '',
      alpn: (q.get('alpn') || '').split(',').map((s) => s.trim()).filter(Boolean),
      fingerprint: q.get('fp') || 'chrome',
      pbk: q.get('pbk') || '',
      sid: q.get('sid') || '',
      spx: q.get('spx') || '',
      allowInsecure: parseBool(q.get('allowInsecure')) || parseBool(q.get('insecure')),
    },
    pingMs: null,
    verified: false,
    lastTestedAt: null,
  };
}

function parseTrojanUri(uri, sourceId) {
  const u = tryParseUrl(uri);
  if (!u) return null;
  const password = safeDecodeURIComponent(u.username + (u.password ? `:${u.password}` : ''));
  const host = u.hostname.replace(/^\[|\]$/g, '');
  const port = parseInt(u.port || '443', 10);
  if (!password || !host || !port || port < 1 || port > 65535) return null;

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
      path: q.get('path') || '',
      serviceName: q.get('serviceName') || '',
      mode: q.get('mode') || '',
      security,
      sni: q.get('sni') || q.get('peer') || q.get('host') || host,
      alpn: (q.get('alpn') || '').split(',').map((s) => s.trim()).filter(Boolean),
      fingerprint: q.get('fp') || '',
      pbk: q.get('pbk') || '',
      sid: q.get('sid') || '',
      spx: q.get('spx') || '',
      allowInsecure: parseBool(q.get('allowInsecure')) || parseBool(q.get('insecure')),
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

    let plugin = '';
    const qIdx = mainPart.indexOf('?');
    if (qIdx >= 0) {
      const qs = new URLSearchParams(mainPart.slice(qIdx + 1));
      plugin = qs.get('plugin') || '';
      mainPart = mainPart.slice(0, qIdx);
    }

    let method = '';
    let password = '';
    let host = '';
    let port = 0;

    if (mainPart.includes('@')) {
      const atIdx = mainPart.lastIndexOf('@');
      const userInfoRaw = mainPart.slice(0, atIdx);
      const hostPort = mainPart.slice(atIdx + 1).replace(/\/+$/, '');

      // Decode percent-encoding first (fixes %3D/%2B/%2F in base64 userinfo)
      let userInfo = safeDecodeURIComponent(userInfoRaw);
      if (!userInfo.includes(':')) {
        userInfo = decodeBase64Flexible(userInfo);
      }
      const colonIdx = userInfo.indexOf(':');
      if (colonIdx < 0) return null;
      method = userInfo.slice(0, colonIdx).trim();
      password = userInfo.slice(colonIdx + 1);

      const hp = splitHostPort(hostPort);
      host = hp.host;
      port = hp.port;
    } else {
      const decoded = decodeBase64Flexible(safeDecodeURIComponent(mainPart));
      const atIdx = decoded.lastIndexOf('@');
      if (atIdx < 0) return null;
      const userInfo = decoded.slice(0, atIdx);
      const hostPort = decoded.slice(atIdx + 1).replace(/\/+$/, '');
      const colonIdx = userInfo.indexOf(':');
      if (colonIdx < 0) return null;
      method = userInfo.slice(0, colonIdx).trim();
      password = userInfo.slice(colonIdx + 1);
      const hp = splitHostPort(hostPort);
      host = hp.host;
      port = hp.port;
    }

    if (!method || !host || !port || port < 1 || port > 65535) return null;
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
        plugin,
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
  let normalized = uri.replace(/^hy2:\/\//i, 'hysteria2://');
  let portHopping = '';

  // Support port-hopping ranges like host:20000-50000 before URL parsing
  const hopMatch = normalized.match(/^(hysteria2:\/\/(?:[^@/?#]+@)?(?:\[[^\]]+\]|[^:/?#]+)):(\d+-\d+(?:,\d+(?:-\d+)?)*)([/?#]|$)/i);
  if (hopMatch) {
    portHopping = hopMatch[2];
    const firstPort = portHopping.split(/[-,]/)[0];
    normalized = `${hopMatch[1]}:${firstPort}${hopMatch[3]}${normalized.slice(hopMatch[0].length)}`;
  }

  const u = tryParseUrl(normalized);
  if (!u) return null;
  const auth = safeDecodeURIComponent(u.username + (u.password ? `:${u.password}` : ''));
  const host = u.hostname.replace(/^\[|\]$/g, '');
  const port = parseInt(u.port || '443', 10);
  if (!host || !port || port < 1 || port > 65535) return null;

  const q = u.searchParams;
  if (!portHopping && q.get('mport')) {
    portHopping = q.get('mport').trim();
  }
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
      allowInsecure: parseBool(q.get('insecure')) || parseBool(q.get('allowInsecure')),
      pinSHA256: q.get('pinSHA256') || '',
      portHopping,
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
// CLASH YAML PARSER (FLOW `{ ... }` + ARBITRARY-DEPTH BLOCK INDENTATION STACK)
// ============================================================================
function parseInlineYamlArray(str) {
  const inner = str.trim().replace(/^\[/, '').replace(/\]$/, '');
  const items = [];
  let cur = '';
  let quote = null;
  let depth = 0;

  for (let i = 0; i < inner.length; i++) {
    const ch = inner[i];
    if (quote) {
      if (ch === quote && inner[i - 1] !== '\\') quote = null;
      cur += ch;
      continue;
    }
    if (ch === '"' || ch === "'") {
      quote = ch;
      cur += ch;
      continue;
    }
    if (ch === '{' || ch === '[') depth++;
    if (ch === '}' || ch === ']') depth = Math.max(0, depth - 1);
    if (depth === 0 && ch === ',') {
      if (cur.trim()) items.push(cleanYamlValue(cur));
      cur = '';
      continue;
    }
    cur += ch;
  }
  if (cur.trim()) items.push(cleanYamlValue(cur));
  return items;
}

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
    if (k) {
      obj[k] = cleanYamlValue(val);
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

function cleanYamlValue(raw) {
  let v = String(raw || '').trim();
  if (!v) return '';
  if (v.startsWith('{') && v.endsWith('}')) return parseInlineYamlObject(v);
  if (v.startsWith('[') && v.endsWith(']')) return parseInlineYamlArray(v);
  if ((v.startsWith('"') && v.endsWith('"')) || (v.startsWith("'") && v.endsWith("'"))) {
    return v.slice(1, -1);
  }
  // Strip inline YAML comments outside quotes
  const hashIdx = v.search(/\s+#/);
  if (hashIdx >= 0) v = v.slice(0, hashIdx).trim();
  if (v === 'true') return true;
  if (v === 'false') return false;
  if (/^\d+$/.test(v)) return parseInt(v, 10);
  return v;
}

function parseClashYaml(text, sourceId) {
  if (!/(?:^|\n)proxies\s*:/m.test(text)) return [];
  const lines = text.split(/\r?\n/);
  const rawObjects = [];
  let inProxies = false;
  let itemIndent = -1;
  let current = null;
  let stack = []; // [{ indent, obj, lastKey }]

  const flushCurrent = () => {
    if (current) {
      rawObjects.push(current);
      current = null;
      stack = [];
    }
  };

  for (const line of lines) {
    const trimmed = line.trim();
    if (!trimmed || trimmed.startsWith('#')) continue;

    if (/^proxies\s*:/i.test(line)) {
      inProxies = true;
      itemIndent = -1;
      continue;
    }

    const indent = line.search(/\S/);
    if (inProxies && indent === 0 && !trimmed.startsWith('-')) {
      break; // Next top-level YAML key
    }
    if (!inProxies) continue;

    // Flow-style proxy item: `  - { name: ..., type: ... }`
    if (/^\s*-\s*\{.*\}\s*$/.test(line)) {
      flushCurrent();
      const braceStart = line.indexOf('{');
      rawObjects.push(parseInlineYamlObject(line.slice(braceStart)));
      continue;
    }

    // Sequence item `- ...`
    if (/^-\s+/.test(trimmed)) {
      // Determine whether this is a new proxy item or a nested list item (e.g. alpn:\n  - h2)
      const isNewProxy = itemIndent === -1 || indent <= itemIndent;
      if (isNewProxy) {
        flushCurrent();
        itemIndent = indent;
        current = {};
        const keyIndent = indent + 2;
        stack = [{ indent: keyIndent, obj: current, lastKey: null }];

        const rest = trimmed.replace(/^-\s+/, '');
        const kv = rest.match(/^([^:]+):\s*(.*)$/);
        if (kv) {
          const k = kv[1].trim().replace(/^["']|["']$/g, '');
          const vRaw = kv[2].trim();
          if (!vRaw) {
            current[k] = {};
            stack[0].lastKey = k;
          } else {
            current[k] = cleanYamlValue(vRaw);
            stack[0].lastKey = k;
          }
        }
        continue;
      }

      // Nested list element (e.g. alpn / host)
      if (current && stack.length > 0) {
        while (stack.length > 1 && indent < stack[stack.length - 1].indent) {
          stack.pop();
        }
        const top = stack[stack.length - 1];
        if (top && top.lastKey) {
          const parentVal = top.obj[top.lastKey];
          if (!Array.isArray(parentVal)) {
            top.obj[top.lastKey] = [];
          }
          top.obj[top.lastKey].push(cleanYamlValue(trimmed.replace(/^-\s+/, '')));
        }
      }
      continue;
    }

    // Key-value pair inside current proxy object
    if (current && stack.length > 0) {
      const kv = trimmed.match(/^([^:]+):\s*(.*)$/);
      if (!kv) continue;
      const k = kv[1].trim().replace(/^["']|["']$/g, '');
      const vRaw = kv[2].trim();

      // Pop stack back to parent level for this indentation
      while (stack.length > 1 && indent < stack[stack.length - 1].indent) {
        stack.pop();
      }

      let target = stack[stack.length - 1];
      // If more indented than current frame and parent had a nested map key, descend into it
      if (indent > target.indent && target.lastKey && target.obj[target.lastKey] && typeof target.obj[target.lastKey] === 'object' && !Array.isArray(target.obj[target.lastKey])) {
        const nextFrame = { indent, obj: target.obj[target.lastKey], lastKey: null };
        stack.push(nextFrame);
        target = nextFrame;
      }

      if (!vRaw) {
        target.obj[k] = {};
        target.lastKey = k;
      } else {
        target.obj[k] = cleanYamlValue(vRaw);
        target.lastKey = k;
      }
    }
  }
  flushCurrent();

  const nodes = [];
  for (const p of rawObjects) {
    const node = clashProxyToConfig(p, sourceId);
    if (node) nodes.push(node);
  }
  return nodes;
}

function stableHash(obj) {
  return crypto.createHash('sha256').update(JSON.stringify(obj)).digest('hex').slice(0, 16);
}

function normalizeAlpn(val) {
  if (Array.isArray(val)) return val.map((s) => String(s).trim()).filter(Boolean);
  if (typeof val === 'string' && val.trim()) {
    return val.split(',').map((s) => s.trim()).filter(Boolean);
  }
  return [];
}

function clashProxyToConfig(p, sourceId) {
  if (!p || !p.type || !p.server || !p.port) return null;
  const type = String(p.type).toLowerCase();
  const host = String(p.server).trim();
  const port = parseInt(p.port, 10);
  if (!host || !port || port < 1 || port > 65535) return null;

  const name = String(p.name || `${host}:${port}`).trim();
  const country = detectCountry(name, host);
  const wsOpts = (p['ws-opts'] && typeof p['ws-opts'] === 'object') ? p['ws-opts'] : {};
  const grpcOpts = (p['grpc-opts'] && typeof p['grpc-opts'] === 'object') ? p['grpc-opts'] : {};
  const realityOpts = (p['reality-opts'] && typeof p['reality-opts'] === 'object') ? p['reality-opts'] : {};
  const h2Opts = (p['h2-opts'] && typeof p['h2-opts'] === 'object') ? p['h2-opts'] : {};
  const httpOpts = (p['http-opts'] && typeof p['http-opts'] === 'object') ? p['http-opts'] : {};

  const wsHost = (wsOpts.headers && (wsOpts.headers.Host || wsOpts.headers.host)) || '';
  const h2Host = Array.isArray(h2Opts.host) ? h2Opts.host[0] : (h2Opts.host || '');
  const httpHost = (httpOpts.headers && (httpOpts.headers.Host || httpOpts.headers.host)) || '';
  const resolvedHostHeader = String(
    wsHost || h2Host || (Array.isArray(httpHost) ? httpHost[0] : httpHost) || p.servername || p.sni || ''
  );
  const resolvedPath = String(
    wsOpts.path || h2Opts.path || (Array.isArray(httpOpts.path) ? httpOpts.path[0] : httpOpts.path) || ''
  );
  const alpn = normalizeAlpn(p.alpn);

  if (type === 'vmess' && p.uuid) {
    const transport = String(p.network || 'tcp').toLowerCase();
    const tls = parseBool(p.tls) ? 'tls' : 'none';
    const parsed = {
      uuid: String(p.uuid),
      alterId: parseInt(p.alterId || '0', 10) || 0,
      cipher: String(p.cipher || 'auto'),
      network: transport,
      headerType: 'none',
      host: resolvedHostHeader,
      path: resolvedPath,
      serviceName: String(grpcOpts['grpc-service-name'] || ''),
      mode: '',
      tls,
      sni: String(p.servername || p.sni || ''),
      alpn,
      fingerprint: String(p['client-fingerprint'] || ''),
      allowInsecure: parseBool(p['skip-cert-verify']),
    };
    const fp = stableHash({ type, host, port, parsed });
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
      raw: `clash-vmess://${fp}@${host}:${port}#${encodeURIComponent(name)}`,
      parsed,
      pingMs: null,
      verified: false,
      lastTestedAt: null,
    };
  }

  if (type === 'vless' && p.uuid) {
    const transport = String(p.network || 'tcp').toLowerCase();
    const hasReality = Boolean(realityOpts['public-key']);
    const security = hasReality ? 'reality' : parseBool(p.tls) ? 'tls' : 'none';
    const parsed = {
      uuid: String(p.uuid),
      encryption: 'none',
      flow: String(p.flow || ''),
      network: transport,
      headerType: 'none',
      host: resolvedHostHeader,
      path: resolvedPath,
      serviceName: String(grpcOpts['grpc-service-name'] || ''),
      mode: '',
      security,
      sni: String(p.servername || p.sni || ''),
      alpn,
      fingerprint: String(p['client-fingerprint'] || 'chrome'),
      pbk: String(realityOpts['public-key'] || ''),
      sid: String(realityOpts['short-id'] || ''),
      spx: String(realityOpts['spider-x'] || ''),
      allowInsecure: parseBool(p['skip-cert-verify']),
    };
    const fp = stableHash({ type, host, port, parsed });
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
      raw: `clash-vless://${fp}@${host}:${port}#${encodeURIComponent(name)}`,
      parsed,
      pingMs: null,
      verified: false,
      lastTestedAt: null,
    };
  }

  if (type === 'trojan' && p.password) {
    const transport = String(p.network || 'tcp').toLowerCase();
    const hasReality = Boolean(realityOpts['public-key']);
    const security = hasReality ? 'reality' : 'tls';
    const parsed = {
      password: String(p.password),
      network: transport,
      headerType: 'none',
      host: resolvedHostHeader,
      path: resolvedPath,
      serviceName: String(grpcOpts['grpc-service-name'] || ''),
      mode: '',
      security,
      sni: String(p.sni || p.servername || host),
      alpn,
      fingerprint: String(p['client-fingerprint'] || ''),
      pbk: String(realityOpts['public-key'] || ''),
      sid: String(realityOpts['short-id'] || ''),
      spx: String(realityOpts['spider-x'] || ''),
      allowInsecure: parseBool(p['skip-cert-verify']),
    };
    const fp = stableHash({ type, host, port, parsed });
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
      raw: `clash-trojan://${fp}@${host}:${port}#${encodeURIComponent(name)}`,
      parsed,
      pingMs: null,
      verified: false,
      lastTestedAt: null,
    };
  }

  if (type === 'ss' && p.cipher && p.password) {
    const parsed = {
      method: String(p.cipher),
      password: String(p.password),
      plugin: String(p.plugin || ''),
    };
    const fp = stableHash({ type, host, port, parsed });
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
      raw: `clash-ss://${fp}@${host}:${port}#${encodeURIComponent(name)}`,
      parsed,
      pingMs: null,
      verified: false,
      lastTestedAt: null,
    };
  }

  if (type === 'hysteria2' && p.password) {
    const parsed = {
      password: String(p.password),
      sni: String(p.sni || host),
      obfs: String(p.obfs || ''),
      obfsPassword: String(p['obfs-password'] || ''),
      allowInsecure: parseBool(p['skip-cert-verify']),
      pinSHA256: String(p.fingerprint || ''),
      portHopping: String(p.ports || ''),
    };
    const fp = stableHash({ type, host, port, parsed });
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
      raw: `clash-hy2://${fp}@${host}:${port}#${encodeURIComponent(name)}`,
      parsed,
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
  parseBool,
  detectCountry,
  isPrivateIp,
  isPrivateHost,
  validateSubscriptionUrl,
  inferSourceName,
  fetchSubscription,
  parseSingleUri,
  parseSubscriptionContent,
};