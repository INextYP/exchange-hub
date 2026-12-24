import assert from 'node:assert/strict';
import { test } from 'node:test';
import { patterns, scanFiles, scanText } from '../no-local-paths.mjs';

test('finds the three path forms and the encoded project path', () => {
  const p = patterns();
  for (const s of ['"out": "C:/Users/jane/Desktop/hub/build/x.json"', 'C:\\Users\\jane\\x', 'cd /c/Users/jane/hub',
    'dir C--Users-jane-Desktop-hub', 'see d:\\\\Users\\\\jane']) {
    assert.equal(scanText(s, p).length > 0, true, s);
  }
});

test('relative paths and ordinary words pass', () => {
  const p = patterns();
  for (const s of ['"out": "build/load-5000.json"', 'Users of the registry', '/api/users/me', 'src/Users.tsx']) {
    assert.deepEqual(scanText(s, p), [], s);
  }
});

test('the names of the machine running the check are found when given', () => {
  const p = patterns({ username: 'jane.doe', hostname: 'WORKSTATION42' });
  assert.equal(scanText('by jane.doe on workstation42', p).length, 2);
  assert.deepEqual(scanText('jane and the workstation', p), []);
});

test('agent-log fixtures are allowed, other files are not; the report has file and line, not the text', () => {
  const files = [
    { name: 'tools/agent-log/test/agent-log.test.mjs', text: "home: 'C:\\\\Users\\\\jane'" },
    { name: 'docs/performance-results/a.json', text: '{\n  "out": "C:/Users/jane/x"\n}' },
  ];
  assert.deepEqual(scanFiles(files, patterns()), [{ file: 'docs/performance-results/a.json', line: 2, pattern: 'windows path C:/Users' }]);
});

test('H34: private words from the local list are found anywhere and in any case', async () => {
  const { findPrivateWords } = await import('../no-local-paths.mjs');
  const words = ['johndoe', 'ohndoe', 'джондоу', 'johndo~1'];
  for (const s of ['user JohnDoe here', 'xjohndoey', 'C:\\Users\\j\r\n   ohndoe.smith', 'Джондоу', 'JOHNDO~1.DOE']) {
    assert.equal(findPrivateWords(s, words).length, 1, s);
    assert.equal(scanText(s, [], words).some((h) => h.pattern === 'private word'), true, s);
  }
  assert.deepEqual(findPrivateWords('john doe, jo hndoe, ordinary text', words), []);
  assert.deepEqual(findPrivateWords('İ x johndoe', words), [{ index: 4, length: 7 }]); // İ lower-cases to two units, positions stay
  assert.equal(findPrivateWords('abcdef', ['abxy', 'bcdef']).length, 1); // a miss moves one character
});

test('H34: the local word list is optional and ignored by git', async () => {
  const fs = await import('node:fs');
  const { loadPrivateWords, PRIVATE_WORDS_FILE } = await import('../no-local-paths.mjs');
  assert.deepEqual(loadPrivateWords('does-not-exist.txt'), []);
  const path = await import('node:path'); const { fileURLToPath } = await import('node:url');
  const build = fileURLToPath(new URL('../../../build/', import.meta.url)); // ignored folder inside the project
  fs.mkdirSync(build, { recursive: true });
  const f = path.join(fs.mkdtempSync(path.join(build, 'pw-')), 'w.txt');
  fs.writeFileSync(f, Buffer.from('\uFEFFjohndoe\r\n', 'utf16le'));
  assert.throws(() => loadPrivateWords(f), /not UTF-8/);
  fs.writeFileSync(f, '\uFEFFjohndoe\r\n# comment\n');
  assert.deepEqual(loadPrivateWords(f), ['johndoe']);
  fs.rmSync(path.dirname(f), { recursive: true });
  assert.match(fs.readFileSync(new URL('../../../.gitignore', import.meta.url), 'utf8'), new RegExp('^/?' + PRIVATE_WORDS_FILE.replace(/\./g, '\\.') + '$', 'm'));
});

test('H35: no hashes of names in the repository — a dictionary of names reverses them', async () => {
  const fs = await import('node:fs');
  assert.equal(fs.existsSync(new URL('../identity-hashes.json', import.meta.url)), false);
});
