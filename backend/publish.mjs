import {createHash} from 'node:crypto';
import {mkdir, writeFile, rename} from 'node:fs/promises';
import {join, resolve} from 'node:path';
import {setTimeout as delay} from 'node:timers/promises';

const [platform, draftId, ...options] = process.argv.slice(2);
const env = process.env;
const goLive = options.includes('--publish');
const uuid = /^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/;
const base = new URL(env.ALBUM_STORY_URL || 'http://127.0.0.1:4191');
const googleHost = 'www.googleapis.com';
const digest = bytes => createHash('sha256').update(bytes).digest('hex');

function requireEnv(name) {
  if (!env[name]) throw Error('Missing ' + name);
  return env[name];
}
async function request(label, url, opts = {}, ms = 30_000) {
  let result;
  try { result = await fetch(url, {...opts, redirect:'error', signal:AbortSignal.timeout(ms)}); }
  catch { throw Error(label + ': network request failed'); }
  if (!result.ok) {
    await result.body?.cancel();
    throw Error(label + ': HTTP ' + result.status);
  }
  return result;
}
function bearer(access) { return {Authorization:'Bearer ' + access}; }
function post(access, data) {
  return {method:'POST', headers:{...bearer(access), 'Content-Type':'application/json'}, body:JSON.stringify(data)};
}
async function source(path) {
  return request('Private library', new URL(path, base), {headers:bearer(requireEnv('ALBUM_STORY_TOKEN'))});
}
async function clean(id) {
  if (!uuid.test(id)) throw Error('Invalid media ID');
  return Buffer.from(await (await source('/media/' + id + '/clean')).arrayBuffer());
}
const needed = (id, label) => {
  if (typeof id !== 'string' || !id) throw Error(label + ': response did not include an ID');
  return id;
};

async function sendX(draft, items) {
  const token = requireEnv('X_ACCESS_TOKEN');
  const ids = [];
  for (const item of items) {
    const bytes = await clean(item.id);
    const response = await request('X media', 'https://api.x.com/2/media/upload', post(token, {
      media:bytes.toString('base64'), media_category:'tweet_image', media_type:'image/jpeg',
    }));
    ids.push(needed((await response.json()).data?.id, 'X media'));
  }
  const response = await request('X post', 'https://api.x.com/2/tweets',
    post(token, {text:draft.text, media:{media_ids:ids}}));
  return needed((await response.json()).data?.id, 'X post');
}

async function sendYouTube(draft, [item], privacy) {
  const token = requireEnv('YOUTUBE_ACCESS_TOKEN');
  const call = post(token, {
    snippet:{title:draft.title, description:draft.text, categoryId:'22'},
    status:{privacyStatus:privacy, selfDeclaredMadeForKids:options.includes('--made-for-kids')},
  });
  const bytes = await clean(item.id);
  Object.assign(call.headers, {'X-Upload-Content-Type':'video/mp4', 'X-Upload-Content-Length':String(bytes.length)});
  const started = await request('YouTube upload session',
    'https://' + googleHost + '/upload/youtube/v3/videos?part=snippet,status&uploadType=resumable', call);
  const session = new URL(started.headers.get('location') ?? '');
  if (session.origin !== 'https://' + googleHost || !session.pathname.startsWith('/upload/youtube/')) {
    throw Error('Unrecognized YouTube upload location');
  }
  const response = await request('YouTube video', session, {method:'PUT',
    headers:{...bearer(token), 'Content-Type':'video/mp4', 'Content-Length':String(bytes.length)}, body:bytes}, 180_000);
  return needed((await response.json()).id, 'YouTube video');
}

async function sendInstagram(draft, items) {
  const token = requireEnv('INSTAGRAM_ACCESS_TOKEN');
  const account = requireEnv('INSTAGRAM_ACCOUNT_ID');
  const version = requireEnv('INSTAGRAM_GRAPH_VERSION');
  if (!/^\d+$/.test(account) || !/^v\d+\.\d+$/.test(version)) throw Error('Invalid Instagram account or version');
  const host = env.INSTAGRAM_UNIFIED_LOGIN === '1' ? 'graph.facebook.com' : 'graph.instagram.com';
  const api = `https://${host}/${version}`;
  const urls = JSON.parse(requireEnv('INSTAGRAM_IMAGE_URLS_JSON'));
  if (!Array.isArray(urls) || urls.length !== items.length) throw Error('Provide one staged HTTPS URL per photo');
  const stagedOrigin = new URL(requireEnv('INSTAGRAM_STAGING_ORIGIN')).origin;
  for (const [i, item] of items.entries()) {
    const url = new URL(urls[i]);
    if (url.protocol !== 'https:' || url.origin !== stagedOrigin || url.username || url.password) {
      throw Error('Instagram URL must be on the configured HTTPS staging origin');
    }
    const response = await request('Instagram staging check', url);
    const bytes = Buffer.from(await response.arrayBuffer());
    if (bytes.length !== item.cleanSize || digest(bytes) !== digest(await clean(item.id))) {
      throw Error('Staged Instagram photo is not the sanitized copy for this draft');
    }
  }
  async function create(data) {
    const result = await request('Instagram container', api + '/' + account + '/media', post(token, data));
    return needed((await result.json()).id, 'Instagram container');
  }
  async function ready(id) {
    for (let tries = 0; tries < 5; tries++) {
      const response = await request('Instagram processing',
        api + '/' + encodeURIComponent(id) + '?fields=status_code', {headers:bearer(token)});
      const code = (await response.json()).status_code;
      if (code === 'FINISHED') return;
      if (code !== 'IN_PROGRESS') break;
      if (tries < 4) await delay(60_000);
    }
    throw Error('Instagram container did not become ready');
  }
  let publishId;
  if (urls.length === 1) publishId = await create({image_url:urls[0], caption:draft.text});
  else {
    const children = [];
    for (const url of urls) {
      const id = await create({image_url:url, is_carousel_item:true});
      await ready(id);
      children.push(id);
    }
    publishId = await create({media_type:'CAROUSEL', children, caption:draft.text});
  }
  await ready(publishId);
  const response = await request('Instagram publish', api + '/' + account + '/media_publish',
    post(token, {creation_id:publishId}));
  return needed((await response.json()).id, 'Instagram publish');
}

async function main() {
  if (!['x','instagram','youtube'].includes(platform) || !uuid.test(draftId ?? '')) {
    throw Error('Usage: node publish.mjs <x|instagram|youtube> <draft-id> [--publish] [--privacy=private] [--made-for-kids|--not-for-kids]');
  }
  if (base.username || base.password || !((base.protocol === 'http:' && base.hostname === '127.0.0.1') ||
      base.protocol === 'https:')) throw Error('Library must be an SSH tunnel on 127.0.0.1 or use HTTPS');
  const draft = await (await source('/drafts/' + draftId)).json();
  const items = await Promise.all(draft.mediaIds.map(async id => (await (await source('/media/' + id)).json())));
  const privacy = options.find(value => value.startsWith('--privacy='))?.slice(10);
  if (platform === 'youtube') {
    if (items.length !== 1 || items[0].kind !== 'video' || !['private','unlisted','public'].includes(privacy) ||
        options.includes('--made-for-kids') === options.includes('--not-for-kids')) {
      throw Error('YouTube needs one MP4, explicit privacy, and either --made-for-kids or --not-for-kids');
    }
  } else if (items.length > (platform === 'x' ? 4 : 10) || items.some(item => item.kind !== 'photo')) {
    throw Error(platform + ' requires photos only in this pilot');
  }
  if (platform === 'x' && items.some(item => item.cleanSize > 5 * 1024 * 1024)) {
    throw Error('An X photo exceeds 5 MB');
  }
  if (!goLive) {
    console.log(JSON.stringify({mode:'preview', platform, draft, assetCount:items.length, privacy}, null, 2));
    return;
  }
  requireEnv({x:'X_ACCESS_TOKEN', instagram:'INSTAGRAM_ACCESS_TOKEN', youtube:'YOUTUBE_ACCESS_TOKEN'}[platform]);
  if (platform === 'instagram') {
    for (const key of ['INSTAGRAM_ACCOUNT_ID','INSTAGRAM_GRAPH_VERSION','INSTAGRAM_STAGING_ORIGIN','INSTAGRAM_IMAGE_URLS_JSON']) requireEnv(key);
  }
  const folder = resolve(env.ALBUM_STORY_POST_LOG || '.publish-log');
  await mkdir(folder, {recursive:true, mode:0o700});
  const path = join(folder, platform + '-' + draftId + '.json');
  await writeFile(path, JSON.stringify({status:'pending', platform, draftId}), {flag:'wx', mode:0o600});
  const send = {x:sendX, instagram:sendInstagram, youtube:sendYouTube}[platform];
  const id = await send(draft, items, privacy);
  await writeFile(path + '.tmp', JSON.stringify({status:'published', platform, draftId, id}), {mode:0o600});
  await rename(path + '.tmp', path);
  console.log(JSON.stringify({status:'published', platform, id}));
}

try { await main(); }
catch (error) {
  console.error(error.code === 'EEXIST' ? 'This draft already has a publish attempt. Check the platform before retrying.' : error.message);
  process.exitCode = 1;
}
