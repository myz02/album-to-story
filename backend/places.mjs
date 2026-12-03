const key = process.env.AMAP_WEB_API_KEY?.trim();
export const placesConfigured = Boolean(key);
const cache = new Map();
let active;

function distance(a, b, lat, lon) {
  const radians = Math.PI / 180;
  const x = (b - lon) * Math.cos(lat * radians);
  return Math.hypot(a - lat, x) * 111_195;
}

async function amap(path, params, signal) {
  const url = new URL(path, 'https://restapi.amap.com');
  url.search = new URLSearchParams({...params, key}).toString();
  const response = await fetch(url, {redirect:'error', signal});
  if (!response.ok) throw Error('Places service unavailable');
  const data = await response.json();
  if (data.status !== '1') throw Error('Places service unavailable');
  return data;
}

function nearestName(places, latitude, longitude) {
  let attraction = '';
  let nearest = 250;
  for (const [name, lat, lon] of places) {
    if (!Number.isFinite(lat) || !Number.isFinite(lon) || typeof name !== 'string' || !name.trim()) continue;
    const gap = distance(lat, lon, latitude, longitude);
    if (gap <= nearest) { nearest = gap; attraction = name.trim().slice(0, 100); }
  }
  return attraction;
}

async function searchNearby(latitude, longitude) {
  if (!key) throw Error('Places service not configured');
  if (latitude < 18 || latitude > 54 || longitude < 73 || longitude > 135) return '';
  const signal = AbortSignal.timeout(7_000);
  const converted = await amap('/v3/assistant/coordinate/convert', {
    locations:longitude + ',' + latitude, coordsys:'gps',
  }, signal);
  if (typeof converted.locations !== 'string' ||
      !/^-?\d+(\.\d+)?,-?\d+(\.\d+)?$/.test(converted.locations)) throw Error('Invalid map coordinates');
  const [lon, lat] = converted.locations.split(',').map(Number);
  const result = await amap('/v5/place/around', {
    location:converted.locations, radius:'250', types:'110000', page_size:'15',
  }, signal);
  const points = (result.pois ?? []).filter(poi => /^11\d{4}$/.test(poi.typecode) && typeof poi.location === 'string')
    .map(poi => { const [x, y] = poi.location.split(',').map(Number); return [poi.name, y, x]; });
  return nearestName(points, lat, lon);
}

export async function findAttraction(latitude, longitude) {
  const cell = latitude + ':' + longitude;
  const stored = cache.get(cell);
  if (stored?.expires > Date.now()) return stored.attraction;
  if (active?.cell === cell) return active.result;
  if (active) throw Error('Places search busy');
  const result = searchNearby(latitude, longitude).then(attraction => {
    if (cache.size >= 300) cache.delete(cache.keys().next().value);
    cache.set(cell, {attraction, expires:Date.now() + 24 * 3_600_000});
    return attraction;
  }).finally(() => { active = null; });
  active = {cell, result};
  return result;
}
