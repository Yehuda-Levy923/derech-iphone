// Passes two public live feeds on to Derech for iPhone.
//
// Web pages may only read a feed from another site if that site allows it, and these two don't. The relay
// adds that permission and nothing else. It keeps no records. It answers:
//
//   /positions?after=<snapshot>   where every bus is, or 204 if there is nothing newer
//   /arrivals?stops=<codes>       predicted arrivals at up to 30 stops
//
// It runs on Supabase Edge Functions, Deno Deploy and Cloudflare Workers.

const POSITIONS = 'https://open-bus-siri-requester.hasadna.org.il/';
const ARRIVALS = 'https://curlbus.app/';
const SNAPSHOT = /^\d{4}\/\d{2}\/\d{2}\/\d{2}\/\d{2}$/;
const ARRIVALS_KEPT = 15_000;
const STATUS_KEPT = 10_000;
// curlbus.app turns away anyone who asks more than five times in ten seconds.
const MOST_ASKS = 4;
const ASKS_WINDOW = 11_000;

const HEADERS = {
  'access-control-allow-origin': '*',
  'access-control-expose-headers': 'x-snapshot',
  'cache-control': 'no-store',
};

let latest: { id: string; bytes: ArrayBuffer } | null = null;
let status: { id: string; at: number } | null = null;
const arrivals = new Map<string, { at: number; visits: unknown[] }>();
let asks: number[] = [];
// It also turns away many servers altogether. Then there's no use asking again soon.
let restUntil = 0;
const REST = 600_000;

async function get(url: string, accept: string): Promise<Response> {
  const response = await fetch(url, { headers: { accept, 'user-agent': 'Derech (personal public transport app)' }, signal: AbortSignal.timeout(12_000) });
  if (!response.ok) throw new Error(`the feed answered ${response.status}`);
  return response;
}

async function positions(after: string | null): Promise<Response> {
  if (!status || Date.now() - status.at > STATUS_KEPT) {
    const { last_snapshot_id: id } = await (await get(`${POSITIONS}daemon_status.json`, 'application/json')).json();
    if (!SNAPSHOT.test(id)) throw new Error('the feed is not answering properly');
    status = { id, at: Date.now() };
  }
  const { id } = status;
  if (after === id) return new Response(null, { status: 204, headers: HEADERS });
  if (latest?.id !== id) latest = { id, bytes: await (await get(`${POSITIONS}${id}.br`, '*/*')).arrayBuffer() };
  return new Response(latest.bytes, { headers: { ...HEADERS, 'content-type': 'application/octet-stream', 'x-snapshot': id } });
}

type Visit = { route_id: unknown; departed: unknown; eta: unknown; timestamp: unknown };

async function predictions(stops: string): Promise<Response> {
  const codes = [...new Set(stops.split(','))].filter((code) => /^\d{1,6}$/.test(code)).slice(0, 30);
  const now = Date.now();
  const missing = codes.filter((code) => now - (arrivals.get(code)?.at ?? 0) > ARRIVALS_KEPT);
  asks = asks.filter((at) => now - at < ASKS_WINDOW);
  if (missing.length && asks.length < MOST_ASKS && now > restUntil) {
    asks.push(now);
    let visits: Record<string, Visit[]> | undefined;
    try {
      ({ visits } = await (await get(ARRIVALS + missing.join('+'), 'application/json')).json());
    } catch (error) {
      restUntil = now + REST;
      throw error;
    }
    for (const code of missing) {
      // Only what Derech reads, a small part of the answer.
      const kept = (visits?.[code] ?? [])
        .map(({ route_id, departed, eta, timestamp }) => ({ route_id, departed, eta, timestamp }));
      arrivals.set(code, { at: now, visits: kept });
    }
  }
  if (arrivals.size > 3000) arrivals.clear();
  return Response.json({ visits: Object.fromEntries(codes.map((code) => [code, arrivals.get(code)?.visits ?? []])) }, { headers: HEADERS });
}

export async function answer(request: Request): Promise<Response> {
  if (request.method === 'OPTIONS') return new Response(null, { status: 204, headers: { ...HEADERS, 'access-control-allow-headers': '*' } });
  const { pathname, searchParams } = new URL(request.url);
  try {
    if (pathname.endsWith('/positions')) return await positions(searchParams.get('after'));
    if (pathname.endsWith('/arrivals')) return await predictions(searchParams.get('stops') ?? '');
    return new Response('Not here', { status: 404, headers: HEADERS });
  } catch (error) {
    return new Response(error instanceof Error ? error.message : 'the feed failed', { status: 502, headers: HEADERS });
  }
}

export default { fetch: answer };

// deno-lint-ignore no-explicit-any
(globalThis as any).Deno?.serve(answer);
