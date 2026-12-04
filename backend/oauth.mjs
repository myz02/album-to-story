import {createHash, randomBytes} from 'node:crypto';
import {mkdir, readFile, rename, rm, writeFile} from 'node:fs/promises';
import {spawn} from 'node:child_process';
import {join} from 'node:path';
import {fileURLToPath} from 'node:url';

const env = process.env;
const publicUrl = env.ALBUM_STORY_PUBLIC_URL ? new URL(env.ALBUM_STORY_PUBLIC_URL) : null;
export const publicOrigin = publicUrl?.protocol === 'https:' && !publicUrl.username && !publicUrl.password
  ? publicUrl.origin : null;
const providers = {
  instagram:{
    auth:'https://www.instagram.com/oauth/authorize',
    endpoint:'https://api.instagram.com/oauth/access_token',
    scopes:'instagram_business_basic,instagram_business_content_publish',
  },
  x:{
    auth:'https://x.com/i/oauth2/authorize',
    endpoint:'https://api.x.com/2/oauth2/token',
    scopes:'tweet.read tweet.write users.read media.write offline.access',
  },
  youtube:{
    auth:'https://accounts.google.com/o/oauth2/v2/auth',
    endpoint:'https://oauth2.googleapis.com/token',
    scopes:'https://www.googleapis.com/auth/youtube.upload',
  },
};
const ttl = 10 * 60_000;
const exchangeFile = fileURLToPath(new URL('./oauth-exchange.mjs', import.meta.url));

function config(platform) {
  const provider = providers[platform];
  if (!provider || !Object.hasOwn(providers, platform) || !publicOrigin) return null;
  const prefix = platform.toUpperCase();
  const id = env[prefix + '_CLIENT_ID'];
  const secret = env[prefix + '_CLIENT_SECRET'];
  if (!id || !secret || (platform === 'instagram' && !env.INSTAGRAM_GRAPH_VERSION)) return null;
  const redirect = publicOrigin + '/oauth/' + platform + '/callback';
  const configId = platform === 'instagram' ? env.INSTAGRAM_UNIFIED_CONFIG_ID : null;
  if (configId) {
    const version = env.INSTAGRAM_GRAPH_VERSION;
    if (!/^\d+$/.test(configId) || !/^v\d+\.\d+$/.test(version)) return null;
    return {id, secret, redirect, configId, auth:'https://www.facebook.com/dialog/oauth',
      endpoint:`https://graph.facebook.com/${version}/oauth/access_token`};
  }
  return {...provider, id, secret, redirect};
}
const hasExpired = (record, buffer = 0) =>
  !(record.configId && record.expires === null) && record.expires <= Date.now() + buffer;
function oauthError(status, message) { return Object.assign(new Error(message), {status}); }
function exchange(payload) {
  return new Promise((resolve, reject) => {
    // The file is written by the host setup and contains only local proxy settings.
    (env.ALBUM_STORY_PROXY_ENV ? readFile(env.ALBUM_STORY_PROXY_ENV, 'utf8') : Promise.resolve('')).then(raw => {
      const childEnv = {...env};
      delete childEnv.OPENAI_API_KEY;
      for (const line of raw.split(/\r?\n/)) {
        const match = /^(HTTPS_PROXY|HTTP_PROXY|NO_PROXY|NODE_USE_ENV_PROXY)=([^\r\n]*)$/.exec(line);
        if (match) childEnv[match[1]] = match[2];
      }
      const args = [...(env.ALBUM_STORY_PROXY_ENV ? ['--use-env-proxy'] : []), exchangeFile];
      const child = spawn(process.execPath, args, {env:childEnv, timeout:50_000, stdio:['pipe','pipe','ignore']});
      const output = [];
      child.stdout.on('data', part => output.push(part));
      child.stdin.on('error', () => {});
      child.on('error', () => reject(oauthError(502, '无法启动授权交换。')));
      child.on('close', code => {
        try {
          if (code !== 0) throw Error();
          resolve(JSON.parse(Buffer.concat(output).toString()));
        } catch { reject(oauthError(502, '平台授权交换未完成。请核对账号和回调配置。')); }
      });
      child.stdin.end(JSON.stringify(payload));
    }, () => reject(oauthError(503, '平台代理尚未配置。')));
  });
}

export async function openSocialAuth(dataRoot) {
  const directory = join(dataRoot, 'social-auth');
  await mkdir(directory, {recursive:true, mode:0o700});
  const pending = new Map();
  const tokenPath = platform => join(directory, platform + '.json');
  const connectionId = record => record.connectionId ?? createHash('sha256').update(record.access).digest('hex');
  const load = async platform => {
    try { return JSON.parse(await readFile(tokenPath(platform), 'utf8')); }
    catch (error) { if (error.code === 'ENOENT') return null; throw error; }
  };
  async function store(platform, response, previous = {}) {
    const result = {
      access:response.access_token, refresh:response.refresh_token ?? previous.refresh ?? null,
      account:response.user_id ? String(response.user_id) : previous.account ?? null,
      expires:response.configId && !Number(response.expires_in) ? null :
        Date.now() + 1000 * (Number(response.expires_in) || 3600),
      ...(response.configId ? {configId:response.configId, business:response.business} : {}),
      issued:Date.now(),
      connectionId:previous.access ? connectionId(previous) : randomBytes(32).toString('hex'),
    };
    const temp = tokenPath(platform) + '.' + randomBytes(8).toString('hex');
    await writeFile(temp, JSON.stringify(result), {mode:0o600, flag:'wx'});
    await rename(temp, tokenPath(platform));
    return result;
  }
  async function tokenRequest(platform, cfg, fields) {
    const basic = platform === 'x' ? cfg.id + ':' + cfg.secret : null;
    return exchange({platform, endpoint:cfg.endpoint, basic, params:{
      ...fields, client_id:cfg.id, ...(basic ? {} : {client_secret:cfg.secret}),
    }});
  }
  const refreshing = new Map();
  function refreshToken(platform, cfg, previous) {
    if (refreshing.has(platform)) return refreshing.get(platform);
    const instance = (async () => {
      const result = platform === 'instagram'
        ? await exchange({platform, endpoint:'https://graph.instagram.com/refresh_access_token', method:'GET',
            params:{grant_type:'ig_refresh_token', access_token:previous.access}})
        : await tokenRequest(platform, cfg, {grant_type:'refresh_token', refresh_token:previous.refresh});
      const current = await load(platform);
      if (current?.access !== previous.access) throw oauthError(409, '平台账号已变更，请重新检查授权。');
      return store(platform, result, previous);
    })().finally(() => refreshing.delete(platform));
    refreshing.set(platform, instance);
    return instance;
  }
  return {
    async status() {
      return Object.fromEntries(await Promise.all(Object.keys(providers).map(async platform => {
        const token = await load(platform);
        const cfg = config(platform);
        return [platform, {configured:!!cfg,
          connected:!!cfg && !!token && token.configId === cfg.configId &&
            (!hasExpired(token) || Boolean(token.refresh))}];
      })));
    },
    start(platform) {
      const cfg = config(platform);
      if (!cfg) throw oauthError(503, '此平台的开发者应用或 HTTPS 回调地址还没配置。');
      for (const [state, record] of pending) if (Date.now() - record.at > ttl) pending.delete(state);
      if (pending.size >= 12) throw oauthError(429, '授权请求过多。');
      const state = randomBytes(32).toString('base64url');
      const verifier = randomBytes(48).toString('base64url');
      pending.set(state, {platform, verifier, at:Date.now()});
      const url = new URL(cfg.auth);
      url.search = new URLSearchParams({client_id:cfg.id, response_type:'code', redirect_uri:cfg.redirect,
        state, ...(cfg.configId ? {config_id:cfg.configId, prompt:'login', override_default_response_type:'true'} : {
          scope:cfg.scopes, ...(platform === 'instagram' ? {enable_fb_login:'0', force_authentication:'1'} : {
          code_challenge_method:'S256', code_challenge:createHash('sha256').update(verifier).digest('base64url'),
          }), ...(platform === 'youtube' ? {access_type:'offline', prompt:'consent'} : {}),
        }),
      });
      return url.href;
    },
    async complete(platform, params) {
      const cfg = config(platform);
      const state = params.get('state');
      const code = params.get('code');
      const known = pending.get(state);
      if (!cfg || !known || known.platform !== platform || Date.now() - known.at > ttl) {
        throw oauthError(400, '授权请求已过期，请从 App 重新发起。');
      }
      pending.delete(state);
      if (!code || params.has('error')) throw oauthError(400, '未获得平台授权。');
      const result = cfg.configId
        ? await exchange({platform, endpoint:cfg.endpoint, configId:cfg.configId, method:'GET',
            params:{client_id:cfg.id, client_secret:cfg.secret, code, redirect_uri:cfg.redirect}})
        : await tokenRequest(platform, cfg, {grant_type:'authorization_code', code,
            redirect_uri:cfg.redirect, ...(platform === 'instagram' ? {} : {code_verifier:known.verifier})});
      await store(platform, result);
    },
    async disconnect(platform) {
      for (const [state, record] of pending) if (record.platform === platform) pending.delete(state);
      await rm(tokenPath(platform), {force:true});
    },
    async access(platform) {
      const cfg = config(platform);
      const previous = await load(platform);
      if (!cfg || !previous || previous.configId !== cfg.configId) throw oauthError(409, '请先授权此平台。');
      if (platform === 'instagram') {
        if (hasExpired(previous, 45_000)) throw oauthError(409, '授权已过期，请重新授权。');
        if (!cfg.configId && previous.expires - Date.now() < 7 * 86_400_000 &&
            Date.now() - (previous.issued || 0) >= 86_400_000) {
          try { return await refreshToken(platform, cfg, previous); } catch { }
        }
        return {...previous, connectionId:connectionId(previous)};
      }
      if (previous.expires > Date.now() + 45_000) return {...previous, connectionId:connectionId(previous)};
      if (!previous.refresh) throw oauthError(409, '授权已过期，请重新授权。');
      return refreshToken(platform, cfg, previous);
    },
    async maintain() {
      const cfg = config('instagram');
      if (!cfg || cfg.configId) return;
      const previous = await load('instagram');
      if (previous?.expires > Date.now() && previous.expires - Date.now() < 7 * 86_400_000 &&
          Date.now() - (previous.issued || 0) >= 86_400_000) {
        await refreshToken('instagram', cfg, previous);
      }
    },
  };
}
