// Built with BFB.AI
const CORS = {
  "access-control-allow-origin": "*",
  "access-control-allow-methods": "GET,POST,OPTIONS",
  "access-control-allow-headers": "content-type",
};

const json = (o, s = 200) =>
  new Response(JSON.stringify(o), {
    status: s,
    headers: { "content-type": "application/json", ...CORS },
  });

// غرفة واحدة لكل زوج أجهزة: بتحفظ آخر رسائل مشفّرة (السيرفر ما بيقراش محتواها)
export class Room {
  constructor(state) {
    this.state = state;
  }

  async fetch(req) {
    const url = new URL(req.url);
    let list = (await this.state.storage.get("list")) || [];
    const now = Date.now();

    if (url.pathname === "/push") {
      const body = await req.text();
      if (body.length > 100000) return json({ ok: false, error: "too big" }, 413);
      const last = list.length ? list[list.length - 1].ts : 0;
      const ts = Math.max(now, last + 1);
      list.push({ ts, v: body });
      list = list.filter((x) => now - x.ts < 86400000).slice(-60);
      while (list.length > 1 && JSON.stringify(list).length > 1500000) list.shift();
      await this.state.storage.put("list", list);
      return json({ ok: true, ts });
    }

    const since = Number(url.searchParams.get("since") || 0);
    return json({ items: list.filter((x) => x.ts > since), now });
  }
}

export default {
  async fetch(req, env) {
    if (req.method === "OPTIONS") return new Response(null, { headers: CORS });
    const url = new URL(req.url);
    const [op, room] = url.pathname.split("/").filter(Boolean);
    if (!op) return new Response("hubsync relay ok", { headers: CORS });
    if (!room || !/^[0-9a-f]{32}$/.test(room) || (op !== "push" && op !== "pull")) {
      return json({ ok: false }, 400);
    }
    const stub = env.ROOM.get(env.ROOM.idFromName(room));
    const body = req.method === "POST" ? await req.text() : undefined;
    const res = await stub.fetch(
      new Request("https://room/" + op + url.search, { method: req.method, body })
    );
    return new Response(res.body, {
      status: res.status,
      headers: { "content-type": "application/json", ...CORS },
    });
  },
};
