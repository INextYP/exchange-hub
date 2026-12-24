import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { isoLocal, encodeProjectPath, findProjectDirs, listTranscripts } from '../lib.mjs';
import { analyzeRecords, buildSessions, buildStats } from '../analyze.mjs';
import { buildEvent } from '../hook.mjs';
import { createSanitizer } from '../sanitize.mjs';
import { createZip, readZip } from '../zip.mjs';
import { buildArchive, collectSecretLiterals } from '../export.mjs';

const identity = { home: 'C:\\Users\\jane.doe', username: 'jane.doe', hostname: 'WORKSTATION42' };

function tmp() {
  return fs.mkdtempSync(path.join(os.tmpdir(), 'agentlog-'));
}

test('isoLocal has explicit offset', () => {
  assert.match(isoLocal(new Date('2026-12-21T11:44:23Z')), /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{3}[+-]\d\d:\d\d$/);
});

test('encodeProjectPath matches Claude Code folder naming', () => {
  assert.equal(encodeProjectPath('C:\\Users\\a.b\\Desktop\\exchange-hub'), 'C--Users-a-b-Desktop-exchange-hub');
});

test('findProjectDirs includes repo and worktrees, excludes siblings', () => {
  const cfg = tmp();
  const repo = 'C:\\x\\exchange-hub';
  const enc = encodeProjectPath(repo);
  for (const d of [enc, `${enc}--worktrees-emulator`, `${enc}--claude-worktrees-web`, `${enc}-check`, 'other']) {
    fs.mkdirSync(path.join(cfg, 'projects', d), { recursive: true });
  }
  const names = findProjectDirs(cfg, repo).map((p) => path.basename(p)).sort();
  assert.deepEqual(names, [enc, `${enc}--claude-worktrees-web`, `${enc}--worktrees-emulator`].sort());
});

test('hook event carries metadata only, never prompt text or tool payloads', () => {
  const ev = buildEvent({
    hook_event_name: 'PostToolUse', session_id: 's1', cwd: '/r', transcript_path: '/t.jsonl',
    tool_name: 'Bash', tool_use_id: 'tu1', tool_input: { command: 'echo SECRET' }, tool_response: 'SECRET',
  }, new Date('2026-12-21T11:00:00Z'));
  assert.equal(ev.tool_name, 'Bash');
  assert.equal(ev.success, true);
  assert.ok(!JSON.stringify(ev).includes('SECRET'));
  const p = buildEvent({ hook_event_name: 'UserPromptSubmit', session_id: 's1', prompt: 'my password is hunter22' });
  assert.equal(p.prompt_chars, 23);
  assert.ok(!JSON.stringify(p).includes('hunter'));
  const f = buildEvent({ hook_event_name: 'PostToolUseFailure', session_id: 's1', tool_name: 'Edit', error: 'boom' });
  assert.equal(f.success, false);
  assert.ok(!JSON.stringify(f).includes('boom'));
});

test('hook stores paths relative to project and config dir (no home paths in the log)', () => {
  const roots = [['$CLAUDE_CONFIG_DIR', 'C:\\Users\\jane\\.cc'], ['$PROJECT', 'C:\\Users\\jane\\Desktop\\hub']];
  const ev = buildEvent({
    hook_event_name: 'SubagentStop', session_id: 's', cwd: 'C:\\Users\\jane\\Desktop\\hub\\.worktrees\\emu',
    transcript_path: 'C:\\Users\\jane\\.cc\\projects\\C--Users-jane-Desktop-hub\\s.jsonl',
    agent_transcript_path: 'C:\\Users\\jane\\.cc\\projects\\C--Users-jane-Desktop-hub--worktrees-emu\\s\\subagents\\agent-a.jsonl',
  }, new Date(), roots);
  assert.equal(ev.cwd, '$PROJECT/.worktrees/emu');
  assert.equal(ev.transcript_path, '$CLAUDE_CONFIG_DIR/projects/$PROJECT_ENC/s.jsonl');
  assert.equal(ev.agent_transcript_path, '$CLAUDE_CONFIG_DIR/projects/$PROJECT_ENC--worktrees-emu/s/subagents/agent-a.jsonl');
  assert.ok(!JSON.stringify(ev).includes('jane'));
});

test('analyzeRecords counts usage once per message id and tool calls once per id', () => {
  const usage = { input_tokens: 10, output_tokens: 5, cache_creation_input_tokens: 100, cache_read_input_tokens: 1000 };
  const recs = [
    { type: 'user', timestamp: '2026-12-21T10:00:00Z', message: { content: 'hi' }, version: '2.1.353' },
    { type: 'assistant', timestamp: '2026-12-21T10:00:10Z', message: { id: 'm1', model: 'claude-opus-5-5', usage, content: [{ type: 'text' }] } },
    { type: 'assistant', timestamp: '2026-12-21T10:00:11Z', message: { id: 'm1', model: 'claude-opus-5-5', usage, content: [{ type: 'tool_use', id: 't1', name: 'Bash' }] } },
    { type: 'assistant', timestamp: '2026-12-21T11:00:00Z', message: { id: 'm2', model: 'claude-sonnet-5-5', usage, content: [{ type: 'tool_use', id: 't2', name: 'Read' }] } },
  ];
  const a = analyzeRecords(recs);
  assert.equal(a.usage.input_tokens, 20);
  assert.equal(a.usage_by_model['claude-opus-5-5'].cache_read_input_tokens, 1000);
  assert.equal(a.tool_calls, 2);
  assert.equal(a.user_prompts, 1);
  assert.equal(a.wall_ms, 3600 * 1000);
  assert.equal(a.active_ms, 11 * 1000); // the 59-minute gap is idle
});

test('session span ignores leading attachment records inherited from the parent session', () => {
  const a = analyzeRecords([
    { type: 'attachment', timestamp: '2026-12-21T11:44:11Z' },
    { type: 'user', timestamp: '2026-12-21T12:03:12Z', message: { content: 'task' } },
    { type: 'assistant', timestamp: '2026-12-21T12:09:57Z', message: { id: 'm', model: 'claude-opus-5-5', content: [] } },
  ]);
  assert.equal(new Date(a.start).toISOString(), '2026-12-21T12:03:12.000Z');
  assert.equal(a.wall_ms, (6 * 60 + 45) * 1000);
});

test('sanitizer removes secrets and personal data but keeps UUIDs', () => {
  const s = createSanitizer({ identity, literals: ['super-hmac-secret-value'], words: [] });
  const sid = '99cfbc45-6752-4916-bd65-3faa83e635a8';
  const input = JSON.stringify({
    sessionId: sid,
    accountUuid: 'acc-123',
    cwd: 'C:\\Users\\jane.doe\\Desktop\\exchange-hub',
    text: [
      'key sk-ant-api03-AAAAAAAAAAAAAAAAAAAAAAAA', 'gh token ghp_abcdefghijklmnopqrstuvwxyz0123456789',
      'mail jane@corp.example.ru and noreply@anthropic.com', 'Cookie: JSESSIONID=abcdef', 'hmac super-hmac-secret-value',
      'APP_HMAC_SECRET=s3cr3tvalue1', 'path /c/Users/jane.doe/x and C:/Users/jane.doe/y', 'dir C--Users-jane-doe-Desktop',
      'user jane.doe on WORKSTATION42', 'Authorization: Bearer abcdefghijklmnopqrstuvwxyz',
    ].join('\n'),
  });
  const out = s.sanitizeJsonl(input);
  for (const leaked of ['sk-ant-api03', 'ghp_abc', 'jane@corp', 'JSESSIONID=abcdef', 'super-hmac', 's3cr3tvalue1', 'jane.doe', 'jane-doe', 'WORKSTATION42', 'acc-123', 'abcdefghijklmnopqrstuvwxyz']) {
    assert.ok(!out.includes(leaked), `leaked ${leaked}: ${out}`);
  }
  assert.ok(out.includes(sid));
  assert.ok(out.includes('noreply@anthropic.com'));
  assert.ok(out.includes('<HOME>'));
  assert.deepEqual(s.findResiduals(out), {});
  assert.ok(s.counts['home-path'] >= 3);
});

test('zip round-trip', () => {
  const z = createZip([{ name: 'a.txt', data: 'hello' }, { name: 'dir/b.json', data: '{"x":1}' }]);
  const files = readZip(z);
  assert.deepEqual(files.map((f) => f.name), ['a.txt', 'dir/b.json']);
  assert.equal(files[1].data.toString(), '{"x":1}');
});

test('collectSecretLiterals reads .env but not .env.example', () => {
  const repo = tmp();
  fs.writeFileSync(path.join(repo, '.env'), 'HMAC_SECRET=from-dotenv-123\nPORT=8080\n');
  fs.writeFileSync(path.join(repo, '.env.example'), 'HMAC_SECRET=change-me\n');
  const lits = collectSecretLiterals(repo, { GH_TOKEN: 'envtoken12345', PATH: 'x' });
  assert.ok(lits.includes('from-dotenv-123'));
  assert.ok(lits.includes('envtoken12345'));
  assert.ok(!lits.includes('change-me'));
  assert.ok(!lits.includes('8080'));
});

test('buildArchive end-to-end: sessions, subagents, links and scrubbing', () => {
  const repo = tmp();
  const git = (...a) => execFileSync('git', a, { cwd: repo, stdio: 'pipe' });
  git('init', '-q');
  git('config', 'user.email', 'test@example.com');
  git('config', 'user.name', 'Test');
  fs.writeFileSync(path.join(repo, 'PROGRESS.md'), 'T0: 2026-12-21T14:44:23+03:00 | x\n');
  fs.mkdirSync(path.join(repo, 'agent-log'));
  fs.writeFileSync(path.join(repo, 'agent-log', 'annotations.json'), JSON.stringify({ sessions: { s1: { task: 't', outcome: 'ok', phase: 'p1' } } }));
  fs.writeFileSync(path.join(repo, 'agent-log', 'events.jsonl'), JSON.stringify({ session_id: 's1', event: 'SessionStart', source: 'startup', cwd: 'C:\\Users\\jane.doe\\r' }) + '\n');
  git('add', '.');
  git('commit', '-q', '-m', 'chore: init', '-m', 'Agent-Session: s1');
  const cfg = tmp();
  const pdir = path.join(cfg, 'projects', encodeProjectPath(repo));
  fs.mkdirSync(path.join(pdir, 's1', 'subagents'), { recursive: true });
  const usage = { input_tokens: 1, output_tokens: 2, cache_creation_input_tokens: 3, cache_read_input_tokens: 4 };
  fs.writeFileSync(path.join(pdir, 's1.jsonl'), [
    { type: 'user', sessionId: 's1', timestamp: '2026-12-21T11:44:00Z', message: { content: 'mail me at jane@corp.example.ru' }, version: '2.1.353' },
    { type: 'assistant', sessionId: 's1', timestamp: '2026-12-21T11:45:00Z', message: { id: 'm1', model: 'claude-opus-5-5', usage, content: [] } },
  ].map((o) => JSON.stringify(o)).join('\n') + '\n');
  fs.writeFileSync(path.join(pdir, 's1', 'subagents', 'agent-a1.jsonl'),
    JSON.stringify({ type: 'assistant', sessionId: 's1', agentId: 'a1', timestamp: '2026-12-21T11:46:00Z', message: { id: 'm2', model: 'claude-sonnet-5-5', usage, content: [] } }) + '\n');
  fs.writeFileSync(path.join(pdir, 's1', 'subagents', 'agent-a1.meta.json'), JSON.stringify({ agentType: 'general-purpose', model: 'claude-sonnet-5-5', description: 'impl' }));

  const r = buildArchive({ repo, configDir: cfg, identity, env: {} });
  const files = Object.fromEntries(readZip(r.zip).map((f) => [f.name, f.data.toString()]));
  assert.ok(files['transcripts/s1.jsonl']);
  assert.ok(files['transcripts/s1/subagents/agent-a1.jsonl']);
  const reg = JSON.parse(files['sessions.json']).sessions;
  const main = reg.find((x) => x.id === 's1');
  const sub = reg.find((x) => x.id === 'a1');
  assert.equal(main.type, 'main');
  assert.equal(main.task, 't');
  assert.equal(main.commits.length, 1);
  assert.equal(sub.parent_id, 's1');
  assert.equal(sub.type, 'subagent');
  assert.equal(sub.model, 'claude-sonnet-5-5');
  const stats = JSON.parse(files['stats.json']);
  assert.equal(stats.cost, null);
  assert.equal(stats.tokens_total.input_tokens, 2);
  assert.ok(stats.calendar_duration_seconds !== undefined);
  assert.ok('sessions_wall_time_sum_seconds' in stats);
  assert.ok(!files['transcripts/s1.jsonl'].includes('jane@corp'));
  assert.ok(!files['events.jsonl'].includes('jane.doe'));
  assert.ok(files['README.md'].includes(r.head));
  assert.ok(JSON.parse(files['sanitize-report.json']).replacements.email >= 1);
  assert.deepEqual(r.report.residuals_after_scrub, {});
});

test('listTranscripts finds sessions and subagents', () => {
  const d = tmp();
  fs.mkdirSync(path.join(d, 'x', 'subagents'), { recursive: true });
  fs.writeFileSync(path.join(d, 'x.jsonl'), '');
  fs.writeFileSync(path.join(d, 'x', 'subagents', 'agent-y.jsonl'), '');
  const t = listTranscripts([d]);
  assert.equal(t.length, 2);
  assert.equal(t.find((e) => e.kind === 'subagent').parentId, 'x');
});

test('buildSessions marks resumed sessions as restart and sessions without replies as failed', () => {
  const d = tmp();
  fs.writeFileSync(path.join(d, 'r.jsonl'), JSON.stringify({ type: 'assistant', timestamp: '2026-12-21T10:00:00Z', message: { id: 'm', model: 'claude-opus-5-5', content: [] } }) + '\n');
  fs.writeFileSync(path.join(d, 'f.jsonl'), JSON.stringify({ type: 'user', timestamp: '2026-12-21T10:00:00Z', message: { content: 'x' } }) + '\n');
  const ss = buildSessions(listTranscripts([d]), [{ session_id: 'r', event: 'SessionStart', source: 'resume' }], {}, new Map());
  assert.equal(ss.find((s) => s.id === 'r').type, 'restart');
  assert.equal(ss.find((s) => s.id === 'f').type, 'failed');
  const st = buildStats(ss, { t0: '2026-12-21T10:00:00Z', submittedAt: '2026-12-21T12:00:00Z' });
  assert.equal(st.calendar_duration_seconds, 7200);
});

test('residual scan: Java annotations are not e-mails, an escaped newline before a redaction is not a secret, real ones still are', async () => {
  const { createSanitizer } = await import('../sanitize.mjs');
  const s = createSanitizer({ identity: { home: 'C:\\Users\\jane.doe', username: 'jane.doe', hostname: 'WORKSTATION42' }, words: [] });
  assert.deepEqual(s.findResiduals('package-info: x@org.springframework.modulith.ApplicationModule'), {});
  assert.deepEqual(s.findResiduals('"APP_DB_PASSWORD: \\n<REDACTED:secret>"'), {});
  assert.equal(s.findResiduals('mail jane@corp.example.ru').email, 1);
  assert.equal(s.findResiduals('APP_DB_PASSWORD=realvalue123')['env-secret'], 1);
});

test('H34: private words anywhere become <PRIVATE>, the settings deny list goes as a whole, 8.3 names go', async () => {
  const { createSanitizer } = await import('../sanitize.mjs');
  const s = createSanitizer({
    identity: { home: 'C:\\Users\\john.doe', username: 'john.doe', hostname: 'WORKSTATION42' },
    words: ['johndoe', 'ohndoe', 'secretproj', 'джондоу'],
  });
  assert.equal(s.sanitizeString('see ~/.SecretProj-keys and Desktop/secretproj, by Джондоу'), 'see ~/.<PRIVATE>-keys and Desktop/<PRIVATE>, by <PRIVATE>');
  assert.equal(s.sanitizeString('tmpdir=C:\\Users\\j\r\n      ohndoe.smith'), 'tmpdir=<HOME>');
  assert.equal(s.sanitizeString('C:\\Users\\JOHNDO~1.DOE\\AppData and git diff HEAD~1'), '<HOME>\\AppData and git diff HEAD~1');
  assert.equal(s.sanitizeString('cd JOHNDO~1.DOE'), 'cd <SHORT-NAME>');
  assert.equal(s.sanitizeString('C:\\Users\\joh\n      ndoe.smith\\AppData'), '<HOME>\\AppData'); // wrap at any position
  assert.equal(s.sanitizeString('git log master~1 origin~2'), 'git log master~1 origin~2');
  assert.equal(s.sanitizeString('C:\\Users\\jo\nhn.doe\\x'), '<HOME>\\x'); // a wrap without indentation
  assert.equal(s.sanitizeString('cd ABCDE~12.TXT'), 'cd <SHORT-NAME>');
  assert.equal(s.sanitizeString('Denied tool calls, as tool or tool(pattern):\n\n- Bash(x)\nend'), 'Denied tool calls, as tool or tool(pattern): <PRIVATE-DENY-RULES>\nend');
  assert.equal(s.sanitizeString('a\nkey at <HOME>\\.ssh\\id_x\nb'), 'a\n<PRIVATE-DENY-RULES>\nb');
  assert.deepEqual(s.findResiduals(JSON.stringify(s.sanitizeString('grep -c "\\.ssh" file'))), {}); // escaped quote, not a path
  assert.equal(s.sanitizeString('p "X:\\h\\.ssh\\" q'), '<PRIVATE-DENY-RULES>'); // decoded: a backslash before a quote is still a path
  const long = 'Denied tool calls'.repeat(20000);
  const t0 = Date.now(); s.sanitizeString(long); assert.ok(Date.now() - t0 < 1000, 'linear on long lines');
  assert.deepEqual(s.findResiduals(JSON.stringify(s.sanitizeString('pattern C:/Users\nnext line'))), {}); // a bare drive-Users mention
  const reminder = 'Denied tool calls, as tool or tool(pattern):\n- Read(//c/Users/x/.ssh/**)\n- Bash(ssh:*)\n\nWhile auto mode is active';
  assert.equal(s.sanitizeString(reminder), 'Denied tool calls, as tool or tool(pattern): <PRIVATE-DENY-RULES>\n\nWhile auto mode is active');
  const encoded = JSON.stringify({ t: reminder }).slice(1, -1);
  assert.ok(s.findResiduals(encoded)['deny-rules'] >= 1); // the header rule and the .ssh line both see it
  assert.deepEqual(s.findResiduals(JSON.stringify(s.sanitizeValue({ t: reminder + ' Johndoe' }))), {});
  assert.equal(s.findResiduals('a johndoe b')['private-word'], 1);
  const retold = 'rules:\n - Auto-mode denials: Read/Edit of `~/.ssh/**`, `~/.secretproj-keys/**`.\n - next point';
  assert.equal(s.sanitizeString(retold), 'rules:\n<PRIVATE-DENY-RULES>\n - next point');
  assert.equal(s.findResiduals(JSON.stringify(retold))['deny-rules'], 1);
});
