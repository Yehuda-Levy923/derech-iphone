// Puts the site together in dist/: the pages, the route search and the timetable.
//
//   node build.mjs [folder with timetable.bin and fares.bin]
import { createHash } from 'node:crypto';
import { cpSync, existsSync, mkdirSync, readFileSync, readdirSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { join } from 'node:path';
import { gzipSync } from 'node:zlib';

const DIST = 'dist';
const ENGINE = 'core/target/web';
const hash = bytes => createHash('sha256').update(bytes).digest('hex').slice(0, 12);

rmSync(DIST, { recursive: true, force: true });
cpSync('web', DIST, { recursive: true });
cpSync(join(ENGINE, 'engine.wasm'), join(DIST, 'engine/derech.wasm'));
cpSync(join(ENGINE, 'engine.js'), join(DIST, 'engine/derech.js'));
writeFileSync(join(DIST, 'engine/derech-runtime.js'), wasmLoader());

const files = readdirSync(DIST, { recursive: true }).filter(name => statSync(join(DIST, name)).isFile() && name !== 'sw.js').sort();
const version = hash(files.map(name => hash(readFileSync(join(DIST, name)))).join());
const worker = readFileSync('web/sw.js', 'utf8')
  .replace("VERSION = 'dev'", `VERSION = '${version}'`)
  .replace('FILES = []', `FILES = ${JSON.stringify(['./', ...files.filter(name => name !== 'index.html')])}`);
writeFileSync(join(DIST, 'sw.js'), worker);
writeFileSync(join(DIST, '.nojekyll'), '');

const data = process.argv[2];
if (data) addTimetable(data);
console.log(`site ${version}, ${files.length} files`);

/** The part of TeaVM that starts the WebAssembly file. */
function wasmLoader() {
  const jar = execFileSync('find', [join(process.env.HOME, '.m2/repository/org/teavm/teavm-core'), '-name', 'teavm-core-*.jar'])
    .toString().trim().split('\n').pop();
  return execFileSync('unzip', ['-p', jar, 'org/teavm/backend/wasm/wasm-gc-module-runtime.js']);
}

function addTimetable(folder) {
  const [timetable, fares] = ['timetable.bin', 'fares.bin'].map(name => readFileSync(join(folder, name)));
  const target = join(DIST, 'data');
  if (!existsSync(target)) mkdirSync(target);
  const packed = gzipSync(timetable, { level: 9 });
  const id = hash(Buffer.concat([timetable.subarray(28), fares]));
  writeFileSync(join(target, `timetable-${id}.bin`), timetable);
  writeFileSync(join(target, `timetable-${id}.bin.gz`), packed);
  writeFileSync(join(target, `fares-${id}.bin`), fares);
  writeFileSync(join(target, 'latest.json'), JSON.stringify({
    id, timetable: `timetable-${id}.bin.gz`, size: packed.length, fullSize: timetable.length, fares: `fares-${id}.bin`,
    published: Number(process.env.PUBLISHED) || undefined,
  }));
}
