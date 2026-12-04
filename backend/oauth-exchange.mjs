// Runs in its own process so only OAuth and publishing use the social proxy.
const parts = [];
for await (const part of process.stdin) parts.push(part);
const {platform, endpoint, params, basic, configId, method = 'POST'} = JSON.parse(Buffer.concat(parts).toString());
const headers = {'Accept':'application/json'};
if (basic) headers.Authorization = 'Basic ' + Buffer.from(basic).toString('base64');
async function request(url, opts) {
  const response = await fetch(url, {...opts, redirect:'error', signal:AbortSignal.timeout(20_000)});
  if (!response.ok) throw Error('Token endpoint HTTP ' + response.status);
  return response.json();
}
try {
  const destination = new URL(endpoint);
  if (method === 'GET') destination.search = new URLSearchParams(params);
  const instagramCodeExchange = method === 'POST' && platform === 'instagram';
  let fields = new URLSearchParams(params);
  if (instagramCodeExchange) {
    fields = new FormData();
    for (const [name, value] of Object.entries(params)) fields.set(name, value);
  }
  let result = await request(destination, {method, headers,
    ...(method === 'POST' ? {body:fields} : {})});
  if (instagramCodeExchange) {
    // Instagram's current Business Login response wraps the token in data.
    result = Array.isArray(result.data) ? result.data[0] : result;
    if (!result?.access_token || !result.user_id) throw Error('Instagram token or account missing');
    const long = new URL('https://graph.instagram.com/access_token');
    long.search = new URLSearchParams({grant_type:'ig_exchange_token',
      client_secret:params.client_secret, access_token:result.access_token});
    const extended = await request(long, {});
    result = {...result, ...extended};
  }
  if (!result.access_token) throw Error('Token missing');
  if (configId) {
    const graph = new URL('../', destination);
    const options = {headers:{...headers, Authorization:'Bearer ' + result.access_token}};
    const [business, accounts] = await Promise.all([
      request(new URL('me?fields=client_business_id', graph), options),
      request(new URL('me/assigned_instagram_accounts?fields=id&limit=2', graph), options),
    ]);
    if (!business.client_business_id || accounts.data?.length !== 1 || accounts.paging?.next ||
        typeof accounts.data[0].id !== 'string' || !/^\d+$/.test(accounts.data[0].id)) {
      throw Error('Select exactly one Instagram professional account');
    }
    result = {...result, configId, business:business.client_business_id, user_id:accounts.data[0].id};
  }
  process.stdout.write(JSON.stringify(result));
} catch { process.exitCode = 1; }
