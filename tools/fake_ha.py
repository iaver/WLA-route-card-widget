#!/usr/bin/env python3
"""A fake Home Assistant for developing the widget without a real instance.

Serves the parts of HA the widget uses, with data shaped like the Wiener Linien
Austria integration's (route sensor attributes, `wiener_linien_austria/stops`,
`wiener_linien_austria/plan`), generated relative to the current time:

    python3 tools/fake_ha.py --port 8123 --token eyJhbGciOiJIUzI1NiJ9.ZmFrZS1oYQ.dGVzdC10b2tlbg

From the Android emulator the host is http://10.0.2.2:8123.

Route sensor: sensor.westbahnhof_praterstern_next_connection
  - best connection: U3 running 2 min late, a change at Stephansplatz that no
    longer fits (at risk) with a broken lift, then U1;
  - alternatives: one tight, one fine, one with a NightLine;
  - a U3 disruption notice and a lift outage.
The plan command answers any two stops from the stop list the same way and
counts down a request budget (5, refilling one per 60 s) like the real one.
"""

import argparse
import json
import time
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo

from aiohttp import WSMsgType, web

VIENNA = ZoneInfo("Europe/Vienna")
ROUTE = "sensor.westbahnhof_praterstern_next_connection"

LINE_COLORS = {
    "U1": {"bg": "E3000F", "fg": "FFFFFF"},
    "U3": {"bg": "EF7C00", "fg": "FFFFFF"},
    "U6": {"bg": "9D6830", "fg": "FFFFFF"},
    "5": {"bg": "C3002F", "fg": "FFFFFF"},
    "13A": {"bg": "0A295D", "fg": "FFFFFF"},
}

STOPS = [
    ("60201468", "Westbahnhof (Wien) — 350 m", 48.1967, 16.3385),
    ("60201040", "Praterstern (Wien) — 3.4 km", 48.2185, 16.3925),
    ("60201012", "Stephansplatz (Wien) — 2.1 km", 48.2085, 16.3731),
    ("60200956", "Neubaugasse (Wien) — 900 m", 48.1990, 16.3520),
    ("60201349", "Hauptbahnhof (Wien) — 2.6 km", 48.1852, 16.3768),
    ("60200421", "Gregorygasse (Wien) — 4.0 km", 48.1560, 16.3470),
    ("60201190", "Schottentor (Wien) — 2.0 km", 48.2147, 16.3618),
    ("60200642", "Klinik Penzing (Wien) — 4.8 km", 48.2070, 16.2840),
    ("60201095", "Volkstheater (Wien) — 1.3 km", 48.2053, 16.3590),
    ("60200629", "Karlsplatz (Wien) — 2.0 km", 48.2006, 16.3700),
]
NAMES = {s[0]: s[1].split(" — ")[0].replace(" (Wien)", "") for s in STOPS}
COORDS = {s[0]: (s[2], s[3]) for s in STOPS}


def iso(dt: datetime) -> str:
    return dt.astimezone(VIENNA).replace(microsecond=0).isoformat()


def stop(name, dt, platform=None, stop_id=None, delay=0):
    s = {
        "name": name,
        "stop_id": stop_id,
        "platform": platform,
        "planned": iso(dt),
        "estimated": iso(dt + timedelta(minutes=delay)),
        "delay_minutes": delay,
    }
    if stop_id in COORDS:
        s["latitude"], s["longitude"] = COORDS[stop_id]
    return s


def ride(line, typ, towards, origin, o_dt, dest, d_dt, between, *, platform=None, o_id=None, d_id=None,
         delay=0, realtime=False, headway=None, next_deps=None, access=None, direction="H"):
    leg = {
        "walk": False,
        "line": line,
        "type": typ,
        "product": None,
        "towards": towards,
        "direction": direction,
        "origin": stop(origin, o_dt, platform, o_id, delay),
        "destination": stop(dest, d_dt, None, d_id, delay),
        "realtime": realtime,
        "stop_count": len(between) + 1,
        "duration_minutes": int((d_dt - o_dt).total_seconds() // 60),
        "walk_after_minutes": 0,
        "cancelled": False,
        "headway_minutes": headway,
        "next_departures": [iso(x) for x in (next_deps or [])],
        "stops": [
            {"name": n, "stop_id": None, "time": iso(o_dt + timedelta(minutes=i + 1, seconds=delay * 60 + (40 if delay else 0)))}
            for i, n in enumerate(between)
        ],
        "low_floor": typ != "ptMetro",
    }
    if access:
        leg["access"] = access
    return leg


def walk(minutes, at, access=None):
    """A walk ending at `at` (the trip planner times walks like rides)."""
    return {"walk": True, "line": None, "type": None, "product": None, "towards": None,
            "origin": stop("", at - timedelta(minutes=minutes)), "destination": stop("", at),
            "realtime": False, "stop_count": 0, "duration_minutes": minutes, "walk_after_minutes": 0,
            "cancelled": False, "access": access or []}


def make_trips(origin: str, destination: str, base: datetime):
    """Four connections from `base`, the first one late with a broken change."""
    o_id = next((k for k, v in NAMES.items() if v == origin), None)
    d_id = next((k for k, v in NAMES.items() if v == destination), None)
    trips = []

    # 1: U3 late by 2 → Stephansplatz (change at risk, lift down out of service) → U1.
    t0 = base + timedelta(minutes=4)
    u3 = ride("U3", "ptMetro", "Simmering", origin, t0, "Stephansplatz", t0 + timedelta(minutes=7),
              ["Zieglergasse", "Neubaugasse", "Volkstheater", "Herrengasse"], platform="1",
              o_id=o_id, d_id="60201012", delay=2, realtime=True, headway=4)
    u1_dep = t0 + timedelta(minutes=12)
    u1 = ride("U1", "ptMetro", "Leopoldau", "Stephansplatz", u1_dep, destination, u1_dep + timedelta(minutes=4),
              ["Schwedenplatz", "Nestroyplatz"], platform="2", o_id="60201012", d_id=d_id,
              realtime=True, headway=8,
              next_deps=[u1_dep + timedelta(minutes=8), u1_dep + timedelta(minutes=16)])
    trips.append({
        "departure": u3["origin"]["estimated"], "arrival": u1["destination"]["planned"],
        "duration_minutes": 16, "interchanges": 1, "risk": "at_risk", "cancelled": False,
        "legs": [walk(2, t0, [{"kind": "stairs", "level": "down", "stop_id": o_id}]), u3, u1],
        "transfers": [{"at": "Stephansplatz", "walk_minutes": 4, "slack_minutes": -1, "risk": "at_risk",
                       "access": [{"kind": "elevator", "level": "down", "stop_id": "60201012"},
                                  {"kind": "escalator", "level": "up", "stop_id": "60201012"}]}],
    })

    # 2: U6 → tram 5, tight.
    t1 = base + timedelta(minutes=9)
    u6 = ride("U6", "ptMetro", "Floridsdorf", origin, t1, "Nußdorfer Straße", t1 + timedelta(minutes=8),
              ["Burggasse-Stadthalle", "Thaliastraße", "Josefstädter Straße", "Alser Straße", "Michelbeuern-AKH", "Währinger Straße-Volksoper"],
              platform="2", o_id=o_id, realtime=True, headway=5)
    t5 = t1 + timedelta(minutes=10)
    tram = ride("5", "ptTram", "Praterstern", "Nußdorfer Straße", t5, destination, t5 + timedelta(minutes=14),
                ["Fuchsthallergasse", "Franz-Josefs-Bahnhof", "Wallensteinplatz", "Rauscherstraße", "Am Tabor"],
                platform="B", d_id=d_id, headway=10, next_deps=[t5 + timedelta(minutes=10), t5 + timedelta(minutes=20)])
    trips.append({
        "departure": u6["origin"]["planned"], "arrival": tram["destination"]["planned"],
        "duration_minutes": 24, "interchanges": 1, "risk": "tight", "cancelled": False,
        "legs": [u6, tram],
        "transfers": [{"at": "Nußdorfer Straße", "walk_minutes": 2, "slack_minutes": 0, "risk": "tight",
                       "access": [{"kind": "stairs", "level": "down", "stop_id": None}]}],
    })

    # 3: direct-ish U3 → U1, fine.
    t2 = base + timedelta(minutes=13)
    a = ride("U3", "ptMetro", "Simmering", origin, t2, "Stephansplatz", t2 + timedelta(minutes=7),
             ["Zieglergasse", "Neubaugasse", "Volkstheater", "Herrengasse"], platform="1", o_id=o_id, d_id="60201012")
    b = ride("U1", "ptMetro", "Leopoldau", "Stephansplatz", t2 + timedelta(minutes=12), destination, t2 + timedelta(minutes=16),
             ["Schwedenplatz", "Nestroyplatz"], platform="2", o_id="60201012", d_id=d_id)
    trips.append({
        "departure": a["origin"]["planned"], "arrival": b["destination"]["planned"], "duration_minutes": 16,
        "interchanges": 1, "risk": "ok", "cancelled": False, "legs": [a, b],
        "transfers": [{"at": "Stephansplatz", "walk_minutes": 4, "slack_minutes": 1, "risk": "ok"}],
    })

    # 4: bus 13A + NightLine N31.
    t3 = base + timedelta(minutes=20)
    bus = ride("13A", "ptBusCity", "Skodagasse", origin, t3, "Neubaugasse", t3 + timedelta(minutes=5),
               ["Kaiserstraße", "Siebensterngasse"], platform="A", o_id=o_id)
    night = ride("N31", "ptBusNight", "Leopoldau", "Neubaugasse", t3 + timedelta(minutes=9), destination, t3 + timedelta(minutes=31),
                 ["Ring/Volkstheater", "Schwedenplatz", "Taborstraße"])
    trips.append({
        "departure": bus["origin"]["planned"], "arrival": night["destination"]["planned"], "duration_minutes": 31,
        "interchanges": 1, "risk": "ok", "cancelled": False, "legs": [bus, night],
        "transfers": [{"at": "Neubaugasse", "walk_minutes": 1, "slack_minutes": 3, "risk": "ok"}],
    })
    return trips


def route_attrs(origin="Westbahnhof", destination="Praterstern", base=None, **extra):
    now = datetime.now(VIENNA)
    # Timetable times are whole minutes.
    base = (base or now).replace(second=0, microsecond=0)
    attrs = {
        "origin": origin,
        "destination": destination,
        "active": True,
        "active_window": {"from": None, "to": None, "days": None},
        "fetched_at": datetime.now(ZoneInfo("UTC")).replace(microsecond=0).isoformat(),
        "min_transfer_minutes": 2,
        "step_free": False,
        "trips": make_trips(origin, destination, base),
        "line_colors": LINE_COLORS,
        "traffic_info": [{"title": "U3: Unregelmäßige Intervalle wegen eines Rettungseinsatzes", "related_lines": ["U3"]}],
        "elevator_info": [{"station": "Stephansplatz", "description": "Bahnsteig U1 Richtung Leopoldau - Zwischengeschoss",
                           "reason": "Reparatur bis 20.12.", "stop_ids": ["60201012"]}],
        "escalator_info": [],
        "last_connection": None,
        "attribution": "Datenquelle: Wiener Linien (data.wien.gv.at), CC BY 4.0",
        "friendly_name": "Westbahnhof → Praterstern Next connection",
    }
    if now.hour >= 22 or now.hour < 3:
        last = make_trips(origin, destination, now + timedelta(minutes=40))[2]
        attrs["last_connection"] = last
    attrs.update(extra)
    return attrs


class Budget:
    """5 requests, one back every 60 s (the real one: 5 burst, 60/h)."""

    def __init__(self):
        self.tokens = 5.0
        self.at = time.time()

    def take(self):
        now = time.time()
        self.tokens = min(5.0, self.tokens + (now - self.at) / 60)
        self.at = now
        if self.tokens < 1:
            return False, int((1 - self.tokens) * 60) + 1
        self.tokens -= 1
        return True, None

    def state(self):
        left = int(self.tokens)
        return {"requests_left": left, "requests_next_in": None if left >= 5 else int((1 - self.tokens % 1) * 60) + 1,
                "requests_max": 5, "requests_refill_s": 60}


def make_app(token: str, first_plan_after: float = 0):
    budget = Budget()
    started = time.monotonic()

    def authorised(request):
        return request.headers.get("Authorization") == f"Bearer {token}"

    async def api_root(request):
        if not authorised(request):
            return web.Response(status=401, text="401: Unauthorized")
        return web.json_response({"message": "API running."})

    async def api_config(request):
        if not authorised(request):
            return web.Response(status=401, text="401: Unauthorized")
        return web.json_response({"version": "2026.12.0 (fake)"})

    def route_state():
        a = route_attrs()
        state = a["trips"][0]["departure"]
        if time.monotonic() - started < first_plan_after:
            # What the integration shows between a restart and its first plan.
            a = {**a, "trips": [], "fetched_at": None}
            state = "unknown"
        return {"entity_id": ROUTE, "state": state, "attributes": a,
                "last_updated": datetime.now(ZoneInfo("UTC")).isoformat()}

    async def api_states(request):
        if not authorised(request):
            return web.Response(status=401, text="401: Unauthorized")
        return web.json_response([
            route_state(),
            {"entity_id": "sensor.stephansplatz_departures", "state": "2",
             "attributes": {"departures": [], "stop_name": "Stephansplatz"}},
        ])

    async def api_state(request):
        if not authorised(request):
            return web.Response(status=401, text="401: Unauthorized")
        if request.match_info["entity"] != ROUTE:
            return web.json_response({"message": "Entity not found."}, status=404)
        return web.json_response(route_state())

    async def websocket(request):
        ws = web.WebSocketResponse()
        await ws.prepare(request)
        await ws.send_json({"type": "auth_required", "ha_version": "2026.12.0"})
        authed = False
        async for msg in ws:
            if msg.type != WSMsgType.TEXT:
                continue
            data = json.loads(msg.data)
            if not authed:
                if data.get("type") == "auth" and data.get("access_token") == token:
                    authed = True
                    await ws.send_json({"type": "auth_ok", "ha_version": "2026.12.0"})
                else:
                    await ws.send_json({"type": "auth_invalid", "message": "Invalid access token or password"})
                    await ws.close()
                continue
            mid = data.get("id")
            kind = data.get("type")
            print("WS", json.dumps(data), flush=True)
            if kind == "wiener_linien_austria/stops":
                await ws.send_json({"id": mid, "type": "result", "success": True,
                                    "result": {"stops": [{"value": s[0], "label": s[1]} for s in STOPS]}})
            elif kind == "wiener_linien_austria/plan":
                o, d = str(data.get("origin")), str(data.get("destination"))
                if o not in NAMES or d not in NAMES:
                    await ws.send_json({"id": mid, "type": "result", "success": False, "error": {
                        "code": "invalid_stop", "message": "Unknown stop.", "translation_key": "adhoc_invalid_stop"}})
                    continue
                if o == d:
                    await ws.send_json({"id": mid, "type": "result", "success": False, "error": {
                        "code": "same_stop", "message": "Same stop.", "translation_key": "adhoc_same_stop"}})
                    continue
                ok, retry = budget.take()
                if not ok:
                    await ws.send_json({"id": mid, "type": "result", "success": False, "error": {
                        "code": "rate_limited", "message": f"Too many requests. Try again in {retry} s.",
                        "translation_key": "adhoc_rate_limited", "translation_placeholders": {"retry_after": str(retry)}}})
                    continue
                when = data.get("datetime")
                base = datetime.fromisoformat(when).replace(tzinfo=VIENNA) if when else None
                if base and data.get("arrive_by"):
                    base = base - timedelta(minutes=35)
                attrs = route_attrs(NAMES[o], NAMES[d], base,
                                    planned_for=iso(datetime.fromisoformat(when).replace(tzinfo=VIENNA)) if when else None,
                                    arrive_by=bool(data.get("arrive_by")), stale=False, retry_after=None,
                                    **budget.state())
                await ws.send_json({"id": mid, "type": "result", "success": True, "result": attrs})
            else:
                await ws.send_json({"id": mid, "type": "result", "success": False,
                                    "error": {"code": "unknown_command", "message": "Unknown command."}})
        return ws

    app = web.Application()
    app.router.add_get("/api/", api_root)
    app.router.add_get("/api/config", api_config)
    app.router.add_get("/api/states", api_states)
    app.router.add_get("/api/states/{entity}", api_state)
    app.router.add_get("/api/websocket", websocket)
    return app


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--port", type=int, default=8123)
    parser.add_argument("--token", default="eyJhbGciOiJIUzI1NiJ9.ZmFrZS1oYQ.dGVzdC10b2tlbg")
    parser.add_argument("--host", default="127.0.0.1",
                        help="interface to listen on (the emulator reaches the host's loopback as 10.0.2.2)")
    parser.add_argument("--first-plan-after", type=float, default=0, metavar="SECONDS",
                        help="show the route without a plan for this long, as after a Home Assistant restart")
    args = parser.parse_args()
    web.run_app(make_app(args.token, args.first_plan_after), host=args.host, port=args.port)
