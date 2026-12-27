// Passes the public feed of bus positions on to Derech for iPhone.
//
// Web pages may only read a feed from another site if that site allows it, and this one doesn't. The relay
// adds that permission for Derech's own page. It reads that one feed and nothing else, needs no password
// and keeps no records. It answers:
//
//   /positions?after=<snapshot>   where every bus is, or 204 if there is nothing newer
//
// It runs on Supabase Edge Functions, Deno Deploy and Cloudflare Workers.

const FEED = 'https://open-bus-siri-requester.hasadna.org.il/';
const PAGE = 'https://yehuda-levy923.github.io';
const SNAPSHOT = /^\d{4}\/\d{2}\/\d{2}\/\d{2}\/\d{2}$/;
const STATUS_KEPT = 10_000;
// A phone asks for one snapshot a minute. Far more than that isn't Derech, and would use up the free plan.
const MOST_A_MINUTE = 20;

const HEADERS = {
  'access-control-allow-origin': PAGE,
  'access-control-expose-headers': 'x-snapshot',
  'cache-control': 'no-store',
  vary: 'origin',
};
const say = (status: number, text: string | null = null) => new Response(text, { status, headers: HEADERS });

let latest: { id: string; bytes: ArrayBuffer } | null = null;
let status: { id: string; at: number } | null = null;
let minute = 0;
let sent = 0;

async function get(path: string): Promise<Response> {
  const response = await fetch(FEED + path, { headers: { 'user-agent': 'Derech (personal public transport app)' }, signal: AbortSignal.timeout(8_000) });
  if (!response.ok) throw new Error(`the feed answered ${response.status}`);
  return response;
}

async function positions(after: string | null): Promise<Response> {
  if (!status || Date.now() - status.at > STATUS_KEPT) {
    const { last_snapshot_id: id } = await (await get('daemon_status.json')).json();
    if (!SNAPSHOT.test(id)) throw new Error('the feed is not answering properly');
    status = { id, at: Date.now() };
  }
  const { id } = status;
  if (after === id) return say(204);
  const now = Math.floor(Date.now() / 60_000);
  if (now !== minute) [minute, sent] = [now, 0];
  if (++sent > MOST_A_MINUTE) return say(429, 'too many requests');
  if (latest?.id !== id) latest = { id, bytes: await (await get(`${id}.br`)).arrayBuffer() };
  return new Response(latest.bytes, { headers: { ...HEADERS, 'content-type': 'application/octet-stream', 'x-snapshot': id } });
}

export async function answer(request: Request): Promise<Response> {
  if (request.headers.get('origin') !== PAGE) return say(403, 'only for Derech');
  if (request.method === 'OPTIONS') return say(204);
  const { pathname, searchParams } = new URL(request.url);
  if (request.method !== 'GET' || !pathname.endsWith('/positions')) return say(404, 'not here');
  try {
    return await positions(searchParams.get('after'));
  } catch (error) {
    return say(502, error instanceof Error ? error.message : 'the feed failed');
  }
}

export default { fetch: answer };

// deno-lint-ignore no-explicit-any
(globalThis as any).Deno?.serve(answer);
