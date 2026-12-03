import {stat} from 'node:fs/promises';
import {createReadStream} from 'node:fs';
import {extname} from 'node:path';

const [action, ...args] = process.argv.slice(2);
const token = process.env.ALBUM_STORY_TOKEN;
const base = new URL(process.env.ALBUM_STORY_URL || 'http://127.0.0.1:4191');
const mime = {'.jpg':'image/jpeg','.jpeg':'image/jpeg','.png':'image/png','.webp':'image/webp','.mp4':'video/mp4'};

async function call(route, options = {}) {
  if (!token) throw Error('Missing ALBUM_STORY_TOKEN');
  if (base.username || base.password || !((base.protocol === 'http:' && base.hostname === '127.0.0.1') ||
      base.protocol === 'https:')) throw Error('Connect through a local SSH tunnel or HTTPS');
  const response = await fetch(new URL(route, base), {
    ...options, redirect:'error', signal:AbortSignal.timeout(120_000),
    headers:{...options.headers, Authorization:'Bearer ' + token},
  });
  const result = await response.json();
  if (!response.ok) throw Error(`HTTP ${response.status}: ${result.error ?? 'Request failed'}`);
  return result;
}
const json = value => ({method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify(value)});
try {
  let result;
  if (action === 'upload' && args.length === 1) {
    const file = args[0];
    const type = mime[extname(file).toLowerCase()];
    if (!type) throw Error('Choose a JPEG, PNG, WebP or MP4 file');
    result = await call('/media', {method:'POST', body:createReadStream(file), duplex:'half',
      headers:{'Content-Type':type, 'Content-Length':String((await stat(file)).size)}});
  } else if (action === 'draft' && args.length >= 3) {
    const [title, text, ...mediaIds] = args;
    result = await call('/drafts', json({title, text, mediaIds}));
  } else if (action === 'vision' && args[0] === '--allow-dashscope' && args.length > 1) {
    result = await call('/vision', json({allowProvider:true, mediaIds:args.slice(1)}));
  } else throw Error('Usage: library.mjs upload <file> | draft <title> <text> <media-id>... | vision --allow-dashscope <photo-id>...');
  console.log(JSON.stringify(result, null, 2));
} catch (error) {
  console.error(error.message);
  process.exitCode = 1;
}
