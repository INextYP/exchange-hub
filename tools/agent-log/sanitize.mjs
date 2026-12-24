// Secret / personal-data scrubber for the session archive. Keeps UUIDs (session ids, message ids) intact
// so links between sessions and events survive.
import os from 'node:os';
import { findPrivateWords, loadPrivateWords } from '../ci/no-local-paths.mjs';

const ALLOWED_EMAIL_DOMAINS = ['anthropic.com', 'example.com', 'example.org', 'example.net', 'exchange-hub.local', 'users.noreply.github.com'];

/** Object keys whose values are always redacted (account identifiers, credentials). */
const SENSITIVE_KEYS = /^(accountUuid|organizationUuid|account|credential|credentials|userEmail|email|emailAddress|apiKey|api_key|authorization|cookie|cookies|password|secret|token|accessToken|refreshToken|oauthAccount)$/i;

function escapeRe(s) {
  return s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

export function defaultIdentity() {
  const home = os.homedir();
  return { home, username: os.userInfo().username, hostname: os.hostname() };
}

/**
 * @param {object} opts
 * @param {{home:string, username:string, hostname:string}} opts.identity
 * @param {string[]} opts.literals exact secret values to remove (e.g. from .env files / env vars)
 */
export function createSanitizer({ identity = defaultIdentity(), literals = [], words = loadPrivateWords() } = {}) {
  const counts = {};
  const rules = [];
  const add = (label, re, replacer) => rules.push({ label, re, replacer });

  // H34: the deny list of .claude/settings.local.json, as Claude Code repeats it in system reminders, goes as a whole —
  // it names the private folders the project was isolated from. Works on decoded text and on encoded JSONL (\n).
  // The header is matched exactly (no lazy scan, so no quadratic time on long lines); blank lines before items are allowed.
  add('deny-rules', /(Denied tool calls(?:, as tool or tool\(pattern\))?:)((?:(?:\r?\n|\\r\\n|\\n)+- (?:(?!\\n)[^\r\n])*)+)/g,
    (_m, header) => `${header} <PRIVATE-DENY-RULES>`);

  for (const lit of [...new Set(literals)].filter((l) => l && l.length >= 6).sort((a, b) => b.length - a.length)) {
    add('secret-literal', new RegExp(escapeRe(lit), 'g'), () => '<REDACTED:secret>');
  }
  add('private-key', /-----BEGIN [A-Z ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z ]*PRIVATE KEY-----/g, () => '<REDACTED:private-key>');
  add('anthropic-key', /sk-ant-[A-Za-z0-9_-]{16,}/g, () => '<REDACTED:api-key>');
  add('api-key', /\bsk-[A-Za-z0-9]{20,}\b/g, () => '<REDACTED:api-key>');
  add('github-token', /\b(gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{30,})\b/g, () => '<REDACTED:github-token>');
  add('aws-key', /\bAKIA[0-9A-Z]{16}\b/g, () => '<REDACTED:aws-key>');
  add('jwt', /\beyJ[A-Za-z0-9_-]{8,}\.eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\b/g, () => '<REDACTED:jwt>');
  add('bearer', /\b(Bearer)\s+[A-Za-z0-9._~+/=-]{16,}/g, (_m, b) => `${b} <REDACTED:token>`);
  // value stops at quote/backslash so serialized JSON ("...\n...") is not over-matched; idempotent on redacted values
  add('cookie', /\b(Set-Cookie|Cookie)(\s*[:=]\s*)([^\r\n"\\]+)/gi,
    (m, h, sep, val) => (val.startsWith('<REDACTED') ? m : `${h}${sep}<REDACTED:cookie>`));
  add('session-cookie', /\b(JSESSIONID|SESSION|XSRF-TOKEN)=([A-Za-z0-9%._-]{16,})/g, (_m, n) => `${n}=<REDACTED:cookie>`);
  add('env-secret', /\b([A-Z0-9_]*(?:SECRET|TOKEN|PASSWORD|PASSWD|API_KEY|HMAC_KEY)[A-Z0-9_]*)(\s*[=:]\s*)(["']?)([^\s"'&,;)}]{6,})/g,
    // a leading JSON escape (\n) appears when the encoded JSONL is re-scanned after the decoded value was redacted
    (m, name, sep, q, val) => (/^(\\[nrt])*(<REDACTED|\$\{|\$[A-Z_]|change-?me|example|xxx)/i.test(val) ? m : `${name}${sep}${q}<REDACTED:secret>`));
  add('email', /\b[A-Za-z0-9._%+-]+@([A-Za-z0-9-]+\.)+[A-Za-z]{2,}\b/g,
    (m) => {
      // a Java annotation such as x@org.springframework.context.annotation.Profile is not an address: its last part is a
      // mixed-case class name, never a top-level domain
      const tld = m.slice(m.lastIndexOf('.') + 1);
      if (/[A-Z]/.test(tld) && /[a-z]/.test(tld)) return m;
      return ALLOWED_EMAIL_DOMAINS.some((d) => m.toLowerCase().endsWith('@' + d) || m.toLowerCase().endsWith('.' + d)) ? m : '<REDACTED:email>';
    });

  if (identity.home) {
    const rest = identity.home.replace(/^[A-Za-z]:[\\/]/, '').split(/[\\/]/).filter(Boolean);
    const drive = (/^([A-Za-z]):/.exec(identity.home) || [])[1];
    const variants = new Set([identity.home]);
    if (drive) {
      for (const sep of ['\\', '/', '\\\\']) variants.add(`${drive}:${sep}${rest.join(sep)}`);
      variants.add(`/${drive.toLowerCase()}/${rest.join('/')}`);
      variants.add(`${drive}--${rest.join('-').replace(/[^A-Za-z0-9-]/g, '-')}`);
    } else {
      variants.add(identity.home.replace(/[^A-Za-z0-9]/g, '-'));
    }
    for (const v of [...variants].sort((a, b) => b.length - a.length)) {
      add('home-path', new RegExp(escapeRe(v), 'gi'), () => '<HOME>');
    }
  }
  // H33: any home directory, not only this machine's spelling of it — 8.3 short names (JOHNDO~1.DOE), other users,
  // the encoded project directory — so the archive passes the same patterns as tools/ci/no-local-paths.mjs
  // a tool may wrap the line right inside the user name of a home path (Gradle wraps at a fixed width, see the tests):
  // when the path ends at a line break, the first word of the indented next line belongs to it
  // (indented or not); only name characters are taken, so at worst the first word of the next line goes too
  const WRAP = String.raw`(?:(?:\r?\n|\\r\\n|\\n)[ \t]*[A-Za-z0-9._~-]+)?`;
  add('home-path', new RegExp(String.raw`[A-Za-z]:(?:\\+|\/+)Users(?:(?:\\+|\/+)[^\\/"'\`\s<>]*)?(?![A-Za-z0-9])` + WRAP, 'gi'), () => '<HOME>');
  add('home-path', new RegExp(String.raw`(?<![A-Za-z0-9])\/[a-z]\/Users\/[^\\/"'\`\s<>]*` + WRAP, 'gi'), () => '<HOME>'); // Git Bash
  add('home-path', /(?:\\)+Users(?:\\)+[^\\/"'`\s<>]*/gi, () => '<HOME>');
  add('home-path', /\b[A-Za-z]--Users-/g, () => '<HOME-ENC>-');
  if (identity.username && identity.username.length >= 3) {
    const u = identity.username;
    for (const v of new Set([u, u.replace(/[^A-Za-z0-9]/g, '-')])) add('username', new RegExp(escapeRe(v), 'gi'), () => '<USER>');
    // the parts of a dotted name (a surname) alone, e.g. when a tool wrapped the name across two lines
    for (const part of u.split(/[^A-Za-z0-9]+/).filter((x) => x.length >= 5)) {
      add('username', new RegExp(`\\b${escapeRe(part)}\\b`, 'gi'), () => '<USER>');
    }
  }
  if (identity.hostname && identity.hostname.length >= 4) {
    add('hostname', new RegExp(`\\b${escapeRe(identity.hostname)}\\b`, 'gi'), () => '<HOST>');
  }

  // an 8.3 short name anywhere (JOHNDO~1.DOE): it is built from the user name
  add('home-path', /(?<![A-Za-z0-9])(?:[A-Z0-9]{6}~[0-9]|[A-Z0-9]{5}~[0-9]{2})(?:\.[A-Z0-9]{1,3})?(?![A-Za-z0-9])/g, () => '<SHORT-NAME>');

  // H34: retellings of the same deny list (session summaries, notes) — any line naming the SSH folder as a denied path
  // (~/.ssh/**, <HOME>\.ssh\…, `.ssh`; over-scrubbing a line about SSH is acceptable). In the re-scan of encoded JSONL a
  // backslash before a quote is JSON escaping of the quote (".ssh" written as .ssh\"), not a path separator
  const DENY_LINE = /\.ssh(?:[\\/*`]|$)/;
  const DENY_LINE_ENCODED = /\.ssh(?:[/*`]|\\(?!")|$)/;
  function denyLines(s, count) {
    if (!s.includes('.ssh')) return { out: s, n: 0 };
    let n = 0;
    const out = s.split(/(\r?\n|\\r\\n|\\n)/).map((seg, i) => (i % 2 === 0 && (count ? DENY_LINE : DENY_LINE_ENCODED).test(seg) ? (n++, '<PRIVATE-DENY-RULES>') : seg)).join('');
    if (count && n) counts['deny-rules'] = (counts['deny-rules'] || 0) + n;
    return { out, n };
  }

  /** H34: private words anywhere and in any case, from the ignored local list (tools/ci/no-local-paths.mjs). */
  function replaceWords(s) {
    const hits = findPrivateWords(s, words);
    if (!hits.length) return s;
    counts['private-word'] = (counts['private-word'] || 0) + hits.length;
    let out = '';
    let at = 0;
    for (const h of hits) { out += s.slice(at, h.index) + '<PRIVATE>'; at = h.index + h.length; }
    return out + s.slice(at);
  }

  function sanitizeString(s) {
    if (typeof s !== 'string' || !s) return s;
    let out = s;
    for (const r of rules) {
      out = out.replace(r.re, (...args) => {
        const rep = r.replacer(...args);
        if (rep !== args[0]) counts[r.label] = (counts[r.label] || 0) + 1;
        return rep;
      });
    }
    return replaceWords(denyLines(out, true).out);
  }

  function sanitizeValue(v, key) {
    if (key && SENSITIVE_KEYS.test(key) && v != null && v !== '' && typeof v !== 'boolean') {
      counts['sensitive-key'] = (counts['sensitive-key'] || 0) + 1;
      return '<REDACTED>';
    }
    if (typeof v === 'string') return sanitizeString(v);
    if (Array.isArray(v)) return v.map((x) => sanitizeValue(x));
    if (v && typeof v === 'object') {
      const o = {};
      for (const [k, val] of Object.entries(v)) o[sanitizeString(k)] = sanitizeValue(val, k);
      return o;
    }
    return v;
  }

  /** Sanitizes JSONL text line by line; unparseable lines are scrubbed as plain text. */
  function sanitizeJsonl(text) {
    return text.split('\n').map((line) => {
      if (!line.trim()) return line;
      try { return JSON.stringify(sanitizeValue(JSON.parse(line))); } catch { return sanitizeString(line); }
    }).join('\n');
  }

  /** Returns labels of rules that still match (for the post-build verification pass). */
  function findResiduals(text) {
    const hits = {};
    for (const r of rules) {
      r.re.lastIndex = 0;
      for (const m of text.matchAll(r.re)) {
        const rep = r.replacer(...m, m.index, text);
        if (rep !== m[0]) hits[r.label] = (hits[r.label] || 0) + 1;
      }
    }
    const d = denyLines(text, false).n;
    if (d) hits['deny-rules'] = (hits['deny-rules'] || 0) + d;
    const w = findPrivateWords(text, words).length;
    if (w) hits['private-word'] = w;
    return hits;
  }

  return { sanitizeString, sanitizeValue, sanitizeJsonl, findResiduals, counts };
}
