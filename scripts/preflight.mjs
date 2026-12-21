#!/usr/bin/env node
// Environment preflight: prints tool versions, Docker availability and the test mode that will be used.
// Cross-platform (Windows PowerShell/Git Bash, Linux CI). Exit code 1 only if a required tool is missing.
import { spawnSync } from 'node:child_process';

const isWin = process.platform === 'win32';

function run(cmd, args) {
  let r = spawnSync(cmd, args, { encoding: 'utf8', timeout: 20000 });
  // .cmd shims (pnpm on Windows) need a shell; only retry with one when the binary was not found
  if (r.error?.code === 'ENOENT' && isWin) r = spawnSync(cmd, args, { encoding: 'utf8', shell: true, timeout: 20000 });
  if (r.error || r.status !== 0) return null;
  return `${r.stdout || ''}${r.stderr || ''}`.trim().split(/\r?\n/)[0];
}

const checks = [
  { name: 'java', args: ['-version'], required: true },
  { name: 'node', args: ['--version'], required: true },
  { name: 'pnpm', args: ['--version'], required: true },
  { name: 'git', args: ['--version'], required: true },
  { name: 'gh', args: ['--version'], required: false },
  { name: 'psql', args: ['--version'], required: false },
  { name: 'docker', args: ['--version'], required: false },
];

let missingRequired = false;
const results = {};
for (const c of checks) {
  const v = run(c.name, c.args);
  results[c.name] = v;
  if (!v && c.required) missingRequired = true;
  console.log(`${c.name.padEnd(8)} ${v ?? (c.required ? 'MISSING (required)' : 'not available')}`);
}

const dockerUp = results.docker ? run('docker', ['info', '--format', '{{.ServerVersion}}']) : null;
console.log(`${'dockerd'.padEnd(8)} ${dockerUp ? `running (server ${dockerUp})` : 'not running / not installed'}`);
console.log(`${'JAVA_HOME'.padEnd(8)} ${process.env.JAVA_HOME ?? '(not set)'}`);

const dbUrl = process.env.TEST_DB_URL;
let mode;
if (dbUrl) {
  mode = `external PostgreSQL via TEST_DB_URL=${dbUrl} (user ${process.env.TEST_DB_USER ?? 'postgres'})`;
  if (results.psql) {
    const m = /^jdbc:postgresql:\/\/([^:/]+)(?::(\d+))?\/(\w+)/.exec(dbUrl);
    if (m) {
      const ok = run('psql', ['-h', m[1], '-p', m[2] ?? '5432', '-U', process.env.TEST_DB_USER ?? 'postgres', '-d', m[3], '-Atc', 'select version()']);
      console.log(`${'test-db'.padEnd(8)} ${ok ?? 'NOT REACHABLE'}`);
    }
  }
} else if (dockerUp) {
  mode = 'Testcontainers (Docker available)';
} else {
  mode = 'NONE: neither TEST_DB_URL nor Docker — integration tests cannot run';
}
console.log(`\nintegration test mode: ${mode}`);
console.log(`docker compose checks: ${dockerUp ? 'possible here' : 'CI only (no Docker on this machine)'}`);
process.exit(missingRequired ? 1 : 0);
