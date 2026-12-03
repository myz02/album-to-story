// Runs in its own process so only OAuth and publishing use the social proxy.
const parts = [];
for await (const part of process.stdin) parts.push(part);
const {platform, endpoint, params, basic, method = 'POST'} = JSON.parse(Buffer.concat(parts).toString());
const headers = {'Accept':'application/json', 'Content-Type':'application/x-www-form-urlencoded'};
if (basic) headers.Authorization = 'Basic ' + Buffer.from(basic).toString('base64');
async function request(url, opts) {
  const response = await fetch(url, {...opts, redirect:'error', signal:AbortSignal.timeout(20_000)});
  if (!response.ok) throw Error('Token endpoint HTTP ' + response.status);
  return response.json();
}
try {
  const destination = new URL(endpoint);
  if (method === 'GET') destination.search = new URLSearchParams(params);
  let result = await request(destination, {method, headers,
    ...(method === 'POST' ? {body:new URLSearchParams(params)} : {})});
  if (method === 'POST' && platform === 'instagram' && result.access_token) {
    const long = new URL('https://graph.instagram.com/access_token');
    long.search = new URLSearchParams({grant_type:'ig_exchange_token',
      client_secret:params.client_secret, access_token:result.access_token});
    const extended = await request(long, {});
    result = {...result, ...extended};
  }
  if (!result.access_token) throw Error('Token missing');
  process.stdout.write(JSON.stringify(result));
} catch { process.exitCode = 1; }
