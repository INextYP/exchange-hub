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
