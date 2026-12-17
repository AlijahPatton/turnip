const fs = require('fs'), path = require('path');
const { Resvg } = require('@resvg/resvg-js');
const [tsv, out, size] = [process.argv[2], process.argv[3], +process.argv[4]];
const svgDir = path.join(__dirname, 'node_modules/@twemoji/svg');
const pngDir = path.join(__dirname, 'node_modules/emoji-datasource-twitter/img/twitter/64');
const rows = fs.readFileSync(tsv, 'utf8').split('\n').filter(Boolean).map(l => l.split('\t'));
let svg = 0, png = 0, miss = [];
for (const r of rows) {
  const cps = r[0].split('-');
  const tries = [cps.includes('200d') ? cps.join('-') : cps.filter(c => c !== 'fe0f').join('-'), cps.join('-'), cps.filter(c => c !== 'fe0f').join('-')];
  const f = tries.map(t => path.join(svgDir, t + '.svg')).find(fs.existsSync);
  if (f) {
    const img = new Resvg(fs.readFileSync(f), { fitTo: { mode: 'width', value: size } }).render();
    fs.writeFileSync(path.join(out, r[1] + '.png'), img.asPng()); svg++; continue;
  }
  const p = tries.map(t => path.join(pngDir, t + '.png')).find(fs.existsSync);
  if (p) { fs.copyFileSync(p, path.join(out, r[1] + '.png')); png++; continue; }
  miss.push(r[0] + ' ' + r[2]);
}
console.log('svg', svg, 'png64', png, 'missing', miss.length); console.log(miss.join('\n'));
