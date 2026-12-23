// Prints identity-hashes.json `words` entries for words read from stdin (one per line), so a private word can be
// added to the checks without writing it down (H34):  node tools/ci/hash-private-words.mjs < words.txt
import fs from 'node:fs';
import { privateWordEntry } from './no-local-paths.mjs';

const words = fs.readFileSync(0, 'utf8').split(/\r?\n/).map((w) => w.trim()).filter((w) => w.length >= 4);
console.log(JSON.stringify(words.map(privateWordEntry), null, 2));
