import {createServer} from 'node:http';
import {createReadStream, createWriteStream} from 'node:fs';
import {link, mkdir, mkdtemp, readdir, readFile, rename, rm, stat, writeFile} from 'node:fs/promises';
import {createHash, createHmac, randomUUID, timingSafeEqual} from 'node:crypto';
import {execFile} from 'node:child_process';
import {pipeline} from 'node:stream/promises';
import {promisify} from 'node:util';
import {fileURLToPath} from 'node:url';
import {join, resolve} from 'node:path';
import {recognizePhotos, visionEnabled} from './vision.mjs';
import {openSocialAuth, publicOrigin} from './oauth.mjs';
import {findAttraction, placesConfigured} from './places.mjs';
import {gptConfigured, writeCaption} from './gpt.mjs';

const run = promisify(execFile);
const token = process.env.ALBUM_STORY_TOKEN;
if (!token || token.length < 32) throw Error('ALBUM_STORY_TOKEN must contain at least 32 characters');
const tokenHash = createHash('sha256').update('Bearer ' + token).digest();
const port = Number(process.env.PORT || 4191);
const root = resolve(process.env.ALBUM_STORY_DATA || fileURLToPath(new URL('./data/', import.meta.url)));
const mediaRoot = join(root, 'media');
const draftRoot = join(root, 'drafts');
const jobRoot = join(root, 'jobs');
const updateRoot = join(root, 'updates');
const autoRoot = join(root, 'auto-publish');
await Promise.all([mediaRoot, draftRoot, jobRoot, autoRoot].map(dir => mkdir(dir, {recursive:true, mode:0o700})));
const social = await openSocialAuth(root);
const maintainSocial = () => social.maintain().catch(() => console.error('Instagram token maintenance did not complete'));
void maintainSocial();
setInterval(maintainSocial, 6 * 3_600_000).unref();
const sanitize = fileURLToPath(new URL('./sanitize.py', import.meta.url));
const uuid = /^[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}$/;
const mb = 1024 * 1024;
const types = new Map([['image/jpeg','photo'], ['image/png','photo'], ['image/webp','photo'], ['video/mp4','video']]);
let uploading = false;
let recognizing = false;

function bad(status, message) { throw Object.assign(new Error(message), {status}); }
function json(res, status, value) {
  res.writeHead(status, {'Content-Type':'application/json; charset=utf-8'}).end(JSON.stringify(value));
}
function authorized(req) {
  const provided = createHash('sha256').update(req.headers.authorization ?? '').digest();
  return timingSafeEqual(provided, tokenHash);
}
async function currentUpdate() {
  try {
    const entry = JSON.parse(await readFile(join(updateRoot, 'latest.json'), 'utf8'));
    const {versionCode, versionName, size, sha256} = entry;
    if (!Number.isSafeInteger(versionCode) || versionCode < 1 || versionCode > 2_100_000_000 ||
        typeof versionName !== 'string' || !/^[\w.-]{1,32}$/.test(versionName) ||
        !Number.isSafeInteger(size) || size < 1 || size > 128 * mb ||
        typeof sha256 !== 'string' || !/^[a-f0-9]{64}$/.test(sha256)) throw Error();
    const file = join(updateRoot, versionCode + '.apk');
    const info = await stat(file);
    if (!info.isFile() || info.size !== size) throw Error();
    return {metadata:{versionCode, versionName, size, sha256}, file};
  } catch { bad(503, '暂时没有可用的安装包。'); }
}
async function body(req) {
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > 32_768) bad(413, '请求内容过长。');
    chunks.push(chunk);
  }
  try {
    const parsed = JSON.parse(Buffer.concat(chunks).toString('utf8'));
    if (!parsed || Array.isArray(parsed) || typeof parsed !== 'object') throw Error();
    return parsed;
  } catch { bad(400, '需要 JSON 对象。'); }
}
async function load(dir, id, name) {
  if (typeof id !== 'string' || !uuid.test(id)) bad(400, 'ID 无效。');
  try { return JSON.parse(await readFile(join(dir, id, name), 'utf8')); }
  catch (error) { if (error.code === 'ENOENT') bad(404, '没有找到记录。'); throw error; }
}
async function getMedia(ids, max) {
  if (!Array.isArray(ids) || ids.length < 1 || ids.length > max || new Set(ids).size !== ids.length) {
    bad(400, '素材数量或 ID 重复。');
  }
  return Promise.all(ids.map(id => load(mediaRoot, id, 'item.json')));
}

async function upload(req) {
  const mime = req.headers['content-type']?.split(';')[0]?.toLowerCase();
  const kind = types.get(mime);
  if (!kind) bad(415, '支持 JPEG、PNG、WebP 和 MP4。');
  if (uploading) bad(429, '已有素材正在导入，请稍后重试。');
  const size = Number(req.headers['content-length']);
  const max = (kind === 'photo' ? 12 : 64) * mb;
  if (!Number.isSafeInteger(size) || size < 1 || size > max) bad(413, '文件大小不符合试点上限。');
  uploading = true;
  let work;
  try {
    const existing = (await readdir(mediaRoot)).filter(name => uuid.test(name));
    if (existing.length >= 200) bad(507, '试点素材库已满。');
    let occupied = 0;
    for (const id of existing) {
      const record = await load(mediaRoot, id, 'item.json');
      occupied += record.size + record.cleanSize;
    }
    if (occupied + size * 2 > 1024 * mb) bad(507, '试点素材空间不足。');
    work = await mkdtemp(join(mediaRoot, '.upload-'));
    const original = join(work, 'original');
    await pipeline(req, createWriteStream(original, {mode:0o600, flags:'wx'}));
    const cleanName = kind === 'photo' ? 'clean.jpg' : 'clean.mp4';
    const cleanPath = join(work, cleanName);
    try {
      await run(process.env.ALBUM_STORY_PYTHON || 'python3', [sanitize, original, cleanPath, kind], {timeout:75_000});
    } catch { bad(422, '素材无法解码或转换，请换一份文件。'); }
    const cleanSize = (await stat(cleanPath)).size;
    if (occupied + size + cleanSize > 1024 * mb) bad(507, '试点素材空间不足。');
    const id = randomUUID();
    const item = {id, kind, mime, size, cleanName, cleanSize, createdAt:new Date().toISOString()};
    await writeFile(join(work, 'item.json'), JSON.stringify(item), {mode:0o600});
    await rename(work, join(mediaRoot, id));
    work = null;
    return item;
  } finally {
    if (work) await rm(work, {recursive:true, force:true});
    uploading = false;
  }
}

async function draft(input) {
  const assets = await getMedia(input.mediaIds, 30);
  const text = typeof input.text === 'string' ? input.text.trim() : '';
  const title = typeof input.title === 'string' ? input.title.trim() : '';
  if (!title || !text) bad(400, '请填写草稿标题和正文。');
  if (text.length > 2200 || title.length > 100) bad(400, '标题最多 100 字符，正文最多 2200 字符。');
  const mediaIds = assets.map(item => item.id);
  const fingerprint = createHmac('sha256', token).update(JSON.stringify([title,text,mediaIds])).digest('hex');
  const id = fingerprint.slice(0,8) + '-' + fingerprint.slice(8,12) + '-' + fingerprint.slice(12,16) + '-' +
    fingerprint.slice(16,20) + '-' + fingerprint.slice(20,32);
  const value = {id, mediaIds, title, text};
  const directory = join(draftRoot, id);
  await mkdir(directory, {mode:0o700,recursive:true});
  const temp = join(directory, randomUUID() + '.part');
  await writeFile(temp, JSON.stringify(value), {mode:0o600,flag:'wx'});
  await rename(temp, join(directory, 'draft.json'));
  return value;
}

const makeSignature = (id, expires) => createHmac('sha256', token).update('instagram:' + id + ':' + expires).digest('hex');
const platforms = /^(instagram|youtube|x)$/;
const signerTtl = 30 * 60;
const runningJobs = new Set();
function callback(res, status, description) {
  res.setHeader('Content-Security-Policy',"default-src 'none'; frame-ancestors 'none'; base-uri 'none'");
  res.setHeader('Referrer-Policy','no-referrer');
  res.writeHead(status, {'Content-Type':'text/html; charset=utf-8'}).end(
    '<!doctype html><html lang="zh"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>相册日记</title><h1>' +
    (status === 200 ? '授权成功' : '授权未完成') + '</h1><p>' + description + '</p>');
}
async function cleanResponse(res, item, attachment) {
  res.writeHead(200, {'Content-Type':item.kind === 'photo' ? 'image/jpeg' : 'video/mp4',
    'Content-Length':item.cleanSize, ...(attachment ? {'Content-Disposition':'attachment'} : {})});
  return pipeline(createReadStream(join(mediaRoot, item.id, item.cleanName)), res);
}
async function queuePublish(platform, input, expectedConnection = null) {
  if (input.confirm !== true) bad(400, '请先确认发布内容和目标平台。');
  const wrapper = process.env.ALBUM_STORY_PUBLISHER;
  if (!wrapper) bad(503, '发布进程还没配置。');
  if (runningJobs.size) bad(429, '已有发布任务正在运行。');
  const saved = await load(draftRoot, input.draftId, 'draft.json');
  const assets = await getMedia(saved.mediaIds, 4);
  const args = [platform, saved.id, '--publish'];
  if (platform === 'youtube') {
    if (assets.length !== 1 || assets[0].kind !== 'video' ||
        !['private','unlisted','public'].includes(input.privacy) || typeof input.madeForKids !== 'boolean') {
      bad(400, 'YouTube 需要一段视频，并确认可见范围和儿童受众。');
    }
    args.push('--privacy=' + input.privacy, input.madeForKids ? '--made-for-kids' : '--not-for-kids');
  } else if (assets.some(asset => asset.kind !== 'photo')) bad(400, '该平台的试用版本仅发布照片。');
  const access = await social.access(platform);
  if (expectedConnection && access.connectionId !== expectedConnection) bad(409, '授权账号已变更，请重新确认发布。');
  const env = {...process.env, ALBUM_STORY_TOKEN:token};
  delete env.OPENAI_API_KEY;
  const accessName = {x:'X_ACCESS_TOKEN', instagram:'INSTAGRAM_ACCESS_TOKEN', youtube:'YOUTUBE_ACCESS_TOKEN'}[platform];
  env[accessName] = access.access;
  if (platform === 'instagram') {
    if (!publicOrigin || !access.account) bad(503, 'Instagram 需要 HTTPS 素材地址和专业账号。');
    env.INSTAGRAM_ACCOUNT_ID = access.account;
    env.INSTAGRAM_UNIFIED_LOGIN = access.configId ? '1' : '0';
    env.INSTAGRAM_STAGING_ORIGIN = publicOrigin;
    const expires = Math.floor(Date.now() / 1000) + signerTtl;
    env.INSTAGRAM_IMAGE_URLS_JSON = JSON.stringify(assets.map(({id}) =>
      publicOrigin + '/share/' + id + '?expires=' + expires + '&signature=' + makeSignature(id, expires)));
    // The staging copy is on this server. Let its verification bypass the social proxy.
    env.ALBUM_STORY_STAGE_HOST = new URL(publicOrigin).hostname;
  }
  const path = join(jobRoot, platform + '-' + saved.id + '.json');
  const info = {status:'running', platform, draftId:saved.id};
  if (runningJobs.size) bad(429, '已有发布任务正在运行。');
  runningJobs.add(path);
  try { await writeFile(path, JSON.stringify(info), {mode:0o600,flag:'wx'}); }
  catch (err) {
    runningJobs.delete(path);
    if (err.code === 'EEXIST') bad(409, '该草稿已有一次发布任务，请先查看结果。');
    throw err;
  }
  void (async () => {
    try {
      const {stdout} = await run(wrapper, args, {env, timeout:20 * 60_000, maxBuffer:16_384});
      const result = JSON.parse(stdout);
      if (typeof result.id !== 'string' || result.status !== 'published') throw Error();
      info.status = 'published';
      info.id = result.id;
    } catch { info.status = 'needs_check'; }
    try {
      await writeFile(path + '.tmp', JSON.stringify(info), {mode:0o600});
      await rename(path + '.tmp', path);
    } catch (err) { console.error('Publish result storage failed', err.code); }
    finally { runningJobs.delete(path); }
  })();
  return info;
}

async function readPublish(platform, draftId) {
  const file = join(jobRoot, platform + '-' + draftId + '.json');
  try {
    const info = JSON.parse(await readFile(file, 'utf8'));
    if (info.status === 'running' && !runningJobs.has(file)) info.status = 'needs_check';
    return info;
  } catch (err) { if (err.code === 'ENOENT') return null; throw err; }
}

async function autoRecord(file, value, create = false) {
  const temp = file + '.' + randomUUID() + '.part';
  try {
    await writeFile(temp, JSON.stringify(value), {mode:0o600, flag:'wx'});
    if (create) await link(temp, file);
    else await rename(temp, file);
  } finally { await rm(temp, {force:true}); }
}

function autoPath(id) {
  if (typeof id !== 'string' || !uuid.test(id)) bad(400, '任务编号无效。');
  return join(autoRoot, id + '.json');
}
async function autoRead(file) {
  try { return JSON.parse(await readFile(file, 'utf8')); }
  catch (err) { if (err.code === 'ENOENT') return null; throw err; }
}
async function autoStatus(job) {
  const published = job.draftId && await readPublish(job.platform, job.draftId);
  return {status:published?.status ?? job.status, id:job.id, platform:job.platform,
    ...(published?.id ? {publishedId:published.id} : {}), ...(job.error ? {error:job.error} : {})};
}
async function enqueueAuto(input) {
  const file = autoPath(input.id);
  if (input.confirm !== true || !platforms.test(input.platform ?? '')) bad(400, '请先确认 GPT 处理和自动发布的平台。');
  const options = {platform:input.platform, mediaIds:input.mediaIds};
  if (input.platform === 'youtube') {
    if (!['private','unlisted','public'].includes(input.privacy) || typeof input.madeForKids !== 'boolean')
      bad(400, '请确认 YouTube 可见范围和受众。');
    Object.assign(options, {privacy:input.privacy, madeForKids:input.madeForKids});
  }
  const existing = await autoRead(file);
  if (existing) {
    if (JSON.stringify(existing.options) !== JSON.stringify(options)) bad(409, '该任务已绑定其他素材或发布设置。');
    return autoStatus(existing);
  }
  if (!gptConfigured) bad(503, '素材库尚未配置 GPT。');
  if (!process.env.ALBUM_STORY_PUBLISHER) bad(503, '发布进程还没配置。');
  const assets = await getMedia(input.mediaIds, 5);
  const photos = assets.filter(item => item.kind === 'photo');
  const videos = assets.filter(item => item.kind === 'video');
  if (photos.length < 1 || photos.length > 4 ||
      (input.platform === 'youtube' && videos.length !== 1)) bad(400, '需要一至四张照片。YouTube 还需要一段视频。');
  const access = await social.access(input.platform);
  if (input.platform === 'instagram' && (!publicOrigin || !access.account)) bad(503, 'Instagram 需要 HTTPS 素材地址和专业账号。');
  const job = {id:input.id, platform:input.platform, options, status:'queued', connectionId:access.connectionId,
    photos:photos.map(item => item.id), publishIds:(input.platform === 'youtube' ? videos : photos).map(item => item.id)};
  try { await autoRecord(file, job, true); }
  catch (err) { if (err.code === 'EEXIST') return enqueueAuto(input); throw err; }
  void runAutoJobs();
  return autoStatus(job);
}

let autoBusy = false;
async function runAutoJobs() {
  if (!gptConfigured || autoBusy) return;
  autoBusy = true;
  try {
    for (const name of await readdir(autoRoot)) {
      if (!name.endsWith('.json')) continue;
      const file = join(autoRoot, name);
      const job = await autoRead(file);
      if (!job || !['queued','ready'].includes(job.status)) continue;
      try {
        if (!job.draftId) {
          const photos = await getMedia(job.photos, 4);
          const caption = await writeCaption(photos.map(item => join(mediaRoot, item.id, item.cleanName)), job.platform);
          const saved = await draft({...caption, mediaIds:job.publishIds});
          job.draftId = saved.id;
          job.status = 'ready';
          await autoRecord(file, job);
        }
        if (!await readPublish(job.platform, job.draftId)) {
          if (runningJobs.size) break;
          await queuePublish(job.platform, {...job.options, draftId:job.draftId, confirm:true}, job.connectionId);
        }
        job.status = 'submitted';
        await autoRecord(file, job);
      } catch (err) {
        if (err.status === 429) break;
        if (job.draftId && await readPublish(job.platform, job.draftId)) continue;
        job.status = 'failed';
        job.error = err.status ? err.message : '生成文案或提交发布失败。';
        await autoRecord(file, job);
      }
    }
  } catch (err) { console.error('Auto publish worker failed:', err.code ?? err.name); }
  finally { autoBusy = false; }
}
setInterval(() => void runAutoJobs(), 4000).unref();

const server = createServer(async (req, res) => {
  res.setHeader('Cache-Control','no-store');
  res.setHeader('X-Content-Type-Options','nosniff');
  const url = new URL(req.url, 'http://localhost');
  const path = url.pathname;
  try {
    if (req.method === 'GET' && path === '/health')
      return json(res, 200, {ready:true, visionConfigured:visionEnabled, placesConfigured});
    const oauth = path.match(/^\/oauth\/(instagram|youtube|x)\/(start|callback|disconnect)$/);
    if (req.method === 'GET' && oauth?.[2] === 'callback') {
      try {
        await social.complete(oauth[1], url.searchParams);
        return callback(res, 200, '返回相册日记查看账号状态。');
      } catch (err) {
        return callback(res, err.status ?? 502, '请返回相册日记，从 App 重新开始授权。');
      }
    }
    const share = path.match(/^\/share\/([a-f0-9-]+)$/);
    if (req.method === 'GET' && share && publicOrigin) {
      const expires = url.searchParams.get('expires');
      const signature = url.searchParams.get('signature');
      const now = Math.floor(Date.now() / 1000);
      if (!uuid.test(share[1]) || !/^\d{10}$/.test(expires ?? '') || Number(expires) < now ||
          Number(expires) > now + signerTtl || !/^[a-f0-9]{64}$/.test(signature ?? '') ||
          !timingSafeEqual(Buffer.from(signature, 'hex'), Buffer.from(makeSignature(share[1], expires), 'hex'))) {
        return json(res, 404, {error:'链接不可用。'});
      }
      const item = await load(mediaRoot, share[1], 'item.json');
      if (item.kind !== 'photo') bad(404, '链接不可用。');
      return await cleanResponse(res, item, false);
    }
    if (!authorized(req)) return json(res, 401, {error:'需要访问密钥。'});
    if (req.method === 'POST' && path === '/auto-publish') return json(res, 202, await enqueueAuto(await body(req)));
    if (req.method === 'GET' && path.startsWith('/auto-publish/')) {
      const job = await autoRead(autoPath(path.slice('/auto-publish/'.length)));
      if (!job) bad(404, '还没有自动发布任务。');
      return json(res, 200, await autoStatus(job));
    }
    if (req.method === 'GET' && path === '/auto-publish') return json(res, 200, {gptConfigured});
    if (req.method === 'GET' && path === '/updates/latest')
      return json(res, 200, (await currentUpdate()).metadata);
    if (req.method === 'GET' && path === '/updates/apk') {
      const {metadata, file} = await currentUpdate();
      if (url.searchParams.get('v') !== String(metadata.versionCode)) bad(409, '版本已变动，请重新检查更新。');
      res.writeHead(200, {'Content-Type':'application/vnd.android.package-archive', 'Content-Length':metadata.size});
      return await pipeline(createReadStream(file), res);
    }
    if (req.method === 'POST' && path === '/places/nearby') {
      const {latitude, longitude} = await body(req);
      if (!Number.isFinite(latitude) || Math.abs(latitude) > 90 ||
          !Number.isFinite(longitude) || Math.abs(longitude) > 180) bad(400, '拍摄位置无效。');
      try {
        return json(res, 200, {attraction:await findAttraction(Number(latitude.toFixed(3)), Number(longitude.toFixed(3)))});
      } catch { bad(503, '景点服务暂时不可用。'); }
    }
    if (req.method === 'GET' && path === '/oauth/status') return json(res, 200, await social.status());
    if (req.method === 'POST' && oauth?.[2] === 'start') return json(res, 200, {url:social.start(oauth[1])});
    if (req.method === 'POST' && oauth?.[2] === 'disconnect') {
      await social.disconnect(oauth[1]);
      return json(res, 200, {connected:false});
    }
    const publish = path.match(/^\/publish\/([^/]+)(?:\/([^/]+))?$/);
    if (publish && platforms.test(publish[1])) {
      if (req.method === 'POST' && !publish[2]) return json(res, 202, await queuePublish(publish[1], await body(req)));
      if (req.method === 'GET' && uuid.test(publish[2] ?? '')) {
        const info = await readPublish(publish[1], publish[2]);
        if (!info) bad(404, '还没有发布任务。');
        return json(res, 200, info);
      }
    }
    if (req.method === 'POST' && path === '/media') return json(res, 201, await upload(req));
    if (req.method === 'POST' && path === '/drafts') return json(res, 201, await draft(await body(req)));
    if (req.method === 'POST' && path === '/vision') {
      if (recognizing) bad(429, '已有识别任务正在运行。');
      recognizing = true;
      try {
        const input = await body(req);
        if (input.allowProvider !== true) bad(400, '请先确认将发布副本交给百炼分析。');
        const assets = await getMedia(input.mediaIds, 4);
        if (assets.some(item => item.kind !== 'photo')) bad(400, '当前只识别照片。');
        return json(res, 200, await recognizePhotos(assets.map(item => join(mediaRoot, item.id, item.cleanName))));
      } finally { recognizing = false; }
    }
    const asset = path.match(/^\/media\/([^/]+)(\/clean)?$/);
    if (req.method === 'GET' && asset) {
      const item = await load(mediaRoot, asset[1], 'item.json');
      if (!asset[2]) return json(res, 200, item);
      return await cleanResponse(res, item, true);
    }
    const saved = path.match(/^\/drafts\/([^/]+)$/);
    if (req.method === 'GET' && saved) return json(res, 200, await load(draftRoot, saved[1], 'draft.json'));
    return json(res, 404, {error:'找不到资源。'});
  } catch (err) {
    if (res.headersSent || res.destroyed) return;
    if (!err.status) console.error('Album Story request failed:', err.code ?? err.name);
    json(res, err.status ?? 502, {error:err.status ? err.message : '请求未完成。'});
  }
});
server.requestTimeout = 120_000;
server.listen(port, '127.0.0.1', () => console.log('Album Story listening on loopback port ' + port));
