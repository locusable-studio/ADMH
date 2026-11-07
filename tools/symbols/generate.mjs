import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { pipeline, env } from '@huggingface/transformers';
import * as fontkit from 'fontkit';

const here = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(here, '../..');
const assets = path.join(root, 'app/src/main/assets/symbols');
const modelDir = process.argv[2];
if (!modelDir) throw new Error('Usage: node generate.mjs /absolute/path/to/pinned-model');
const sha = file => crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');
const expected = {
  'onnx/model_quantized.onnx': '66fc00f5f29afcaff34092e1bdd20008ca3918265a82fb9695a551e510cc4ebc',
  'tokenizer.json': 'b60b6b43406a48bf3638526314f3d232d97058bc93472ff2de930d43686fa441'
};
for (const [file, digest] of Object.entries(expected)) {
  if (sha(path.join(modelDir, file)) !== digest) throw new Error('Wrong model artifact: ' + file);
}
const font = fontkit.openSync(path.join(root, 'app/src/main/res/font/material_symbols_rounded.ttf'));
const catalog = fs.readFileSync(path.join(assets, 'catalog.tsv'), 'utf8').trim().split('\n').map(line => {
  const [name, hex] = line.split('\t');
  if (!font.hasGlyphForCodePoint(parseInt(hex, 16))) throw new Error('Missing glyph: ' + name);
  return name;
});
const aliases = JSON.parse(fs.readFileSync(path.join(here, 'aliases.json'), 'utf8'));
for (const name of Object.keys(aliases)) {
  if (!catalog.includes(name)) throw new Error('Unknown alias icon: ' + name);
}
const docs = catalog.flatMap(name => [
  { name, text: name.replaceAll('_', ' ') },
  ...(aliases[name] || []).map(text => ({ name, text }))
]);
env.allowRemoteModels = false;
const encoder = await pipeline('feature-extraction', path.resolve(modelDir) + '/', {
  dtype: 'q8', device: 'cpu', session_options: { intraOpNumThreads: 2 }
});
try {
  const dimensions = 384;
  const bytes = Buffer.alloc(docs.length * dimensions * 4);
  for (let start = 0; start < docs.length; start += 8) {
    const result = await encoder(docs.slice(start, start + 8).map(x => x.text),
      { pooling: 'mean', normalize: true, truncation: true, max_length: 64 });
    for (let i = 0; i < result.data.length; i++) bytes.writeFloatLE(result.data[i], (start * dimensions + i) * 4);
  }
  fs.writeFileSync(path.join(assets, 'vectors.tsv'), docs.map(x => x.name).join('\n') + '\n');
  fs.writeFileSync(path.join(assets, 'minilm-v1.f32'), bytes);
  const manifest = {
    id: 'minilm-v1', model: 'Xenova/paraphrase-multilingual-MiniLM-L12-v2',
    revision: '2c4055b12046f11709e9df2c122e59ffbdc2f900',
    modelSha256: expected['onnx/model_quantized.onnx'],
    tokenizerSha256: expected['tokenizer.json'],
    sentencepieceSha256: 'cfc8146abe2a0488e9e2a0c56de7952f7c11ab059eca145a0a727afce0db2865',
    dimensions, maxTokens: 64, pooling: 'masked-mean', normalization: 'L2',
    format: 'float32-le', iconCount: catalog.length, rows: docs.length,
    vectorsSha256: sha(path.join(assets, 'minilm-v1.f32')),
    labelsSha256: sha(path.join(assets, 'vectors.tsv')),
    catalogSha256: sha(path.join(assets, 'catalog.tsv')),
    fontSha256: sha(path.join(root, 'app/src/main/res/font/material_symbols_rounded.ttf'))
  };
  fs.writeFileSync(path.join(assets, 'manifest.json'), JSON.stringify(manifest, null, 2) + '\n');
  console.log(manifest);
} finally { await encoder.dispose(); }
