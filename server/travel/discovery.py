"""Intent-level travel tools shared by model, enrichment and explicit repair."""
from dataclasses import dataclass
import math
import re
from threading import Lock
from typing import Optional
import time
from urllib.parse import urlsplit

from atlas.common import coords, key, locality, metres, public_label
from .capabilities import Capabilities
from .approaches import requires_entry
from .localities import (AIR_ROLES, AIR_TERMINAL, GATE, HERITAGE, NUMBERED_GATE, VARIANTS, WORSHIP,
                         Area, Landmark, address, alias_key, area_for, city_code, confirmed_terminal,
                         gate_equivalent, landmark_parts, museum_pair, public, search,
                         street_point, street_request, terminal_name)
from .quota import Broker, Demand, Failure
from .roads import AGE, MODES, date_supported, road_lookup, taxi_route
from .store import fingerprint
from . import transport

DEFAULT_ORDER = {
    "poi": ("amap", "baidu_map", "tencent_map"),
    "gate": ("baidu_map", "tencent_map", "amap"),
    "address": ("amap", "baidu_map", "tencent_map"),
    "walk": ("amap", "baidu_map", "tencent_map"),
    "drive": ("amap", "baidu_map", "tencent_map"),
    "bike": ("baidu_map", "amap", "tencent_map"),
    "transit": ("baidu_map", "amap", "tencent_map"),
}
WORLD = ("heigit_ors", "geoapify")
NETWORK_ERRORS = ("timeout", "network", "throttled", "busy", "unavailable", "cooldown", "api_error")
STATION = re.compile(r"站|空港|机场|客运|码头|航站楼|港口|[駅港]$")


class Registry:
    """Snapshot configuration per leased step. Mid-call revocation is checked by Broker."""
    def __init__(self, directory="/etc/along-travel"):
        self.directory = directory
        self.lock = Lock()
        self.current = None

    def __call__(self):
        with self.lock:
            if not self.current or self.current.stamps() != self.current.fingerprints:
                self.current = Capabilities(self.directory)
            return self.current


def bounded(mapping, name, default, floor, ceiling):
    n = mapping.get(name)
    return max(floor, min(ceiling, n)) if type(n) is int else default


def compatible(p, label, kind=""):
    if not p or not coords(p) or not p.get("id") or p.get("confidence") != "high":
        return False
    if GATE.search(label):
        if p.get("role") in ("STATION","BRANCH","STREET","PARKING","VISITOR"):
            return (kind in ("BUS","BUS_STOP") and p.get("kind")=="bus_stop"
                    and gate_equivalent(label,p["name"]))
        if (NUMBERED_GATE.search(alias_key(label)) and p.get("role") not in ("ENTRANCE","GATE")
                and p.get("kind") not in ("city_gate","cave_entrance")):
            return False
        return (p.get("role") in ("ENTRANCE", "EXIT", "GATE") or
                GATE.search(p.get("name", "")) is not None) and (
                gate_equivalent(label,p["name"]) or key(p["name"]).endswith(key(label)))
    return True


def active_point(r):
    p = r.get("point")
    return p if r.get("status") == "matched" and p and p.get("confidence") == "high" else None


def public_point(p):
    return {k: p[k] for k in ("id", "name", "lat", "lon", "source", "role", "crs", "city", "district",
                                 "confidence", "kind", "parentId", "precision", "url", "provider") if k in p}


def scoped_waypoint(p):
    return {k: p.get(k) for k in ("id", "parentId", "role", "crs", "lat", "lon", "precision")}


def ordered(c, area, operation):
    if area.market != "CN":
        if not area.market:
            return ()
        if operation in ("poi", "gate"):
            return ("geoapify",)
        return WORLD if operation in ("walk", "bike", "drive") else ()
    base = DEFAULT_ORDER.get(operation, ())
    overrides = c.policy.get("order", {})
    if isinstance(overrides, dict):
        custom = overrides.get(area.city, overrides.get("*"))
        if isinstance(custom, dict) and isinstance(custom.get(operation), list):
            return tuple(dict.fromkeys(w for w in custom[operation] if w in base))[:3]
    return base


def missing(reason, mode=None, code="missing"):
    out = dict(status="schematic" if mode else "missing", reason=reason, code=code)
    if mode:
        out.update(mode=mode, evidence="unverified", geometry=[])
    return out


@dataclass(frozen=True)
class Window:
    when: str = ""
    zone: str = ""
    priority: int = 1
    preferences: str = ""
    available: Optional[int] = None


class TravelTools:
    def __init__(self, atlas, caps, store, owner, plan, revision=1, *, guard=None, routes=True,
                 reserve=0, broker=None):
        self.atlas, self.caps = atlas, caps
        config = caps.policy
        self.enhanced = routes and config.get("enabled") is True
        self.guard = guard
        self.signature = fingerprint([caps.fingerprints, config, self.enhanced])[:18]
        def permitted(d):
            if d.provider == "wikimedia":
                return routes and caps.enabled(d.provider, d.endpoint)
            return d.provider == "atlas" or self.enhanced and caps.enabled(d.provider, d.endpoint)

        self.broker = broker or Broker(store, owner, plan, revision, guard=guard, limits=caps.limits,
            allowed=permitted,
            maximum=bounded(config, "jobUnits", 560, 1, 2400),
            per_revision=bounded(config, "revisionUnits", 360, 1, 1800),
            reserve=reserve, wait=bounded(config, "queueSeconds", 5, 1, 20),
            seconds=bounded(config, "toolSeconds", 420, 5, 1800))

    def active(self, provider, op=None):
        return self.enhanced and self.caps.enabled(provider, op)

    def area(self, city):
        return area_for(self.atlas, city)

    def clock(self):
        return self.broker.clock()

    def alive(self):
        if self.guard:
            from .store import Obsolete
            try:
                with self.broker.store.db() as db:
                    self.guard(db)
            except Obsolete:
                return False
        return True

    def local(self, op, params, fn, age=86400, *, fresh=False, priority=1):
        # Old catalogue caches and the Commons host-wide limiter remain in
        # force. The job ledger covers explicit and implicit catalogue calls.
        demand = Demand("atlas", op, params, age, kind="local", priority=priority, version="atlas-8.0")
        try:
            return self.broker.run(demand, fn, fresh=fresh)
        except Failure as e:
            return dict(status="unavailable", reason="公共资料暂未核实", code=e.reason)

    def _catalogue(self, label, city, near, kind, district):
        params = dict(name=key(label), city=key(city), district=key(district), kind=kind,
                      near=scoped_waypoint(near) if coords(near) else None)
        if params["name"] in ("すみだリバーウォーク","东京ミズマチ","sumidariverwalk","tokyomizumachi",
                "青城山前山景区","青城山前山","隅田川铁路桥步道") or "アスティ京都" in label or AIR_TERMINAL.fullmatch(params["name"]):
            params["accessReview"]=85
        if NUMBERED_GATE.search(params["name"]):
            params["gateVersion"]=1
        return self.local("place", params, lambda _: self.atlas.place(label, city, near=near, kind=kind,
                          **({"district":district} if district else {})))

    def _landmark(self, label, city, kind, district, result):
        """Try named public landmarks in other writing systems before making a paid query."""
        if street_request(label,kind):
            street=result
            if not street_point(active_point(street),label) and kind in ("SHOPPING","FOOD"):
                street=self._catalogue(label,city,None,"SIGHTSEEING",district)
            p = active_point(street)
            if (street_point(p,label) and (alias_key(p["name"])==alias_key(label)
                    or p["role"]=="STREET" and street.get("code") in ("public_id","reviewed_alias"))):
                return dict(street,point=dict(p,role="STREET",precision="street"),
                            reason="已定位公共街段，未指定具体门店")
            candidates=[v for v in street.get("candidates",[]) if street_point(v,label)]
            return dict(status="ambiguous" if candidates else "missing",code="street_unconfirmed",
                        candidates=candidates,reason="尚未核对公共街段，请按现场路牌确认")
        if kind not in HERITAGE:
            return result
        exact=active_point(result)
        if exact and WORSHIP.search(alias_key(label)) and exact.get("kind") in (
                "memorial","monument","viewpoint","bus_stop","station"):
            result=dict(status="suggested",code="other_landmark",candidates=[exact],
                        reason="尚未确认寺社本体，请核对地点")
        elif exact:
            return result
        form = label.translate(VARIANTS)
        if form == label:
            return result
        other = self._catalogue(form,city,None,kind,district)
        p = active_point(other)
        if (not p or not compatible(p,form) or alias_key(p["name"])!=alias_key(label) or
                p.get("role") not in ("SUBJECT","GATE","ENTRANCE","AREA","STREET")):
            return result
        # A viewpoint or monument bearing a shrine's name is not the shrine.
        # Other conflicting siblings still need a person to disambiguate them.
        competing = [c for c in result.get("candidates",[]) if c.get("id")!=p["id"]
                     and alias_key(c.get("name",""))==alias_key(label)]
        if competing and not (WORSHIP.search(alias_key(label)) and
                p.get("kind") in ("shrine","temple","place_of_worship") and
                all(c.get("kind") in ("viewpoint","memorial","monument","station","bus_stop") for c in competing)):
            return result
        return other

    def _named_gate(self, child, label, city, district, kind):
        """Prefer a proven local alias over a second POI lookup for the same gate."""
        if (kind not in ("", "SIGHTSEEING", "ACTIVITY", "BUFFER", "FREE_TIME") or
                not GATE.search(label) or not child.get("id") or not coords(child) or
                child.get("role") not in ("GATE","SUBJECT","ENTRANCE","EXIT") or
                child.get("kind") in ("bus_stop","station","parking","hotel","restaurant","shop")):
            return
        requested, short = key(label), key(child.get("name",""))
        if not GATE.search(short) or not requested.endswith(short) or len(requested)<len(short)+2:
            return
        site=requested[:-len(short)]
        if not public(site):
            return
        result=self._catalogue(site,city,None,"SIGHTSEEING",district)
        parent=active_point(result)
        if (not parent or not coords(parent) or key(parent["name"])!=site or
                child.get("parentId") not in (None,parent.get("id")) or
                any(locality(p.get("city",""))!=locality(city) for p in (parent,child)) or
                metres(coords(parent),coords(child))>4800):
            return
        # Only the parent's own access list can confirm this pairing. The
        # same suffix in another district or two entrances is insufficient.
        doors=[d for d in result.get("access",[]) if key(d.get("name",""))==short]
        if len(doors)!=1:
            return
        door=doors[0]
        if (door.get("id")==child["id"] and door.get("parentId")==parent.get("id") and
                door.get("role") in ("GATE","ENTRANCE","EXIT") and door.get("confidence")=="high"
                and coords(door)==coords(child) and compatible(door,door["name"])):
            return door

    def _site(self, site, city, district, area):
        item = self._catalogue(site,city,None,"SIGHTSEEING",district)
        item = self._landmark(site,city,"SIGHTSEEING",district,item)
        return Landmark.verified(active_point(item),site,area)

    def place(self, name, city="", *, near=None, kind="", district=""):
        if not isinstance(name, str) or not isinstance(city, str):
            return missing("请确认公开地点与城市")
        label = name.strip()
        legacy = self._catalogue(label,city,near,kind,district)
        if not self.enhanced or not public(label) or not public(city, 40):
            return legacy
        area = self.area(city)
        legacy = self._landmark(label,city,kind,district,legacy)
        terminal=""
        if area.market=="CN" and kind in AIR_ROLES and AIR_TERMINAL.fullmatch(alias_key(label)):
            terminal=terminal_name(label,area)
            if not terminal:
                return missing("请核对机场全名和航站楼编号")
            # Resolve both forms against the local index first. Use one
            # canonical query for the abbreviated and full remote lookup.
            for form in dict.fromkeys((label,terminal)):
                result=legacy if form==label else self._catalogue(form,city,near,"AIR",district)
                if result.get("status")=="ambiguous":
                    hits={p["id"] for p in result.get("candidates",[]) if confirmed_terminal(p,terminal,area)}
                    if len(hits)>1:
                        return result
                pin=confirmed_terminal(active_point(result),terminal,area)
                if pin and compatible(pin,form) and area.contains(coords(pin)):
                    return dict(result,point=pin)
            legacy=missing("尚未确认指定机场的航站楼位置")
        exact = active_point(legacy)
        if exact and compatible(exact, label, kind) and area.contains(coords(exact)):
            return legacy
        if exact:
            door=self._named_gate(exact,label,city,district,kind)
            if door and area.contains(coords(door)):
                return dict(legacy,point=door,reason="已核对所属地点和同一出入口")
            legacy = dict(status="suggested", candidates=[exact], reason="区域或出入口需核对")
        landmark, query = None, terminal or label
        pair = museum_pair(label,kind)
        if pair and area.market:
            museum, site = pair
            extent = self._site(site,city,district,area)
            if extent:
                item = self._catalogue(museum,city,None,"SIGHTSEEING",district)
                p = active_point(item)
                if (extent.covers(p,museum,area,250) and p.get("kind") in ("museum","gallery") and
                        extent.district and p.get("district")):
                    return dict(item,point=dict(p, siteId=extent.identifier),
                                reason="已核对场馆与所在景点，入口需另行确认")
        parts = landmark_parts(label,kind)
        if parts and area.market:
            site, feature = parts
            extent = self._site(site,city,district,area)
            if extent:
                if (alias_key(feature).endswith(("殿","堂"))
                        and callable(getattr(type(self.atlas),"scoped_hall",None))):
                    identity=dict(site=extent.identifier,hall=key(feature),district=locality(district))
                    item=self.local("place",identity,lambda _:self.atlas.scoped_hall(extent.identifier,feature,district))
                else:
                    item = self._catalogue(feature,city,None,kind,district)
                    item = self._landmark(feature,city,kind,district,item)
                p = active_point(item)
                if extent.covers(p,feature,area):
                    detail = dict(p,siteId=extent.identifier)
                    if GATE.search(feature) and p["role"]=="SUBJECT":
                        detail.update(role="GATE")
                    return dict(item,point=detail,reason="已核对景点范围内的具名位置，开放情况请留意现场指引")
                if area.market=="INT":
                    landmark, query = extent, feature
        # Street numbers alone cannot resolve a stop. They may corroborate
        # its area but never satisfy the matched/high gate.
        street = bool(re.search(r"[街路巷道弄桥].{0,9}号$", label))
        op = "address" if street else "gate" if GATE.search(label) else "poi"
        priority = "address" if street else "poi"
        candidate = legacy
        end = self.clock() + 12.
        options = [w for w in ordered(self.caps, area, op) if self.active(w, priority)]
        for only in (True, False):
            for who in options:
                if self.clock() > end:
                    return candidate
                try:
                    hit = (address(self.caps,self.broker,who,label,area,deadline=end,cache_only=only) if street else
                           search(self.caps, self.broker, who, query, area, kind=kind, district=district,
                                  near=near, deadline=end, cache_only=only, landmark=landmark))
                except Failure:
                    continue
                point = active_point(hit)
                if landmark and point and not landmark.covers(point,query,area):
                    continue
                if point and compatible(point, query, kind):
                    # Distinct local siblings with the same exact name must not be
                    # merged just because one upstream returned the first sibling.
                    others = [p for p in legacy.get("candidates", []) if coords(p)
                              and key(p.get("name", "")) == key(label)
                              and (not NUMBERED_GATE.search(alias_key(label)) or p.get("role") in ("ENTRANCE","GATE"))
                              and (not WORSHIP.search(alias_key(label)) or p.get("kind") not in (
                                  "viewpoint","memorial","monument","station","bus_stop"))]
                    if len(others) > 1 and kind not in ("RAIL", "METRO", "BUS"):
                        return legacy
                    return hit
                if street or hit.get("status") == "ambiguous":
                    return hit
                if not candidate.get("candidates"):
                    candidate = hit
        return candidate

    def regions(self, a, b):
        areas = [self.area(p.get("city") or p.get("district") or "") for p in (a, b)]
        default = next((ar for ar in areas if ar.market), Area(""))
        for i, (ar, p) in enumerate(zip(areas, (a, b))):
            if not ar.market and default.market and locality(p.get("city", "")) == default.name:
                areas[i] = ar = default
            if (not ar.market or not ar.contains(coords(p)) or (p.get("market") and p["market"] != ar.market)):
                return ()
        if areas[0].market != areas[1].market:
            return ()
        return tuple(areas)

    def taxi(self,a,b,ctx,fresh=False):
        if not coords(a) or not coords(b) or a["id"]==b["id"] or metres(coords(a),coords(b))<4:
            return missing("请确认上下车点","taxi","invalid")
        fare=None
        areas=self.regions(a,b) if self.enhanced and not any(map(requires_entry,(a,b))) else ()
        if areas and areas[0].market=="CN":
            zone=ctx.zone or areas[0].zone
            # Baidu includes a separate, metered-taxi estimate in the
            # transit response. Both modes share one dispatch and receipt.
            if self.active("baidu_map","transit") and self.active("baidu_map","taxi"):
                for only in ([False] if fresh else [True,False]):
                    try:
                        source=road_lookup(self.caps,self.broker,"baidu_map",a,b,"transit","CN",
                            at=ctx.when,zone=zone,priority=ctx.priority,preferences=ctx.preferences,
                            cache_only=only,fresh=fresh,for_taxi=True)
                        offer=source.get("taxiEstimate") or {}
                        if offer.get("fares") and offer.get("validUntil",0)>self.clock():
                            fare=offer
                        taxi=taxi_route(source,a,b)
                        if taxi and taxi["validUntil"]>self.clock():
                            return taxi
                        break
                    except Failure as exc:
                        if exc.reason!="empty" or not only:
                            break
        drive=self.route(a,b,"drive",window=ctx,fresh=fresh)
        if drive.get("status")!="routed":
            return missing("请向当地核对上车点和车程","taxi",drive.get("code","missing"))
        if fare and fare["validUntil"]>self.clock():
            drive=dict(drive,taxiEstimate=fare,validUntil=min(drive["validUntil"],fare["validUntil"]))
        return dict(drive,mode="taxi",basedOn="drive",evidence="driving_estimate",
                    hint="按驾车路网估算车上时间，不含叫车和等候。费用以实际计价为准。")

    def route(self, a, b, mode="walk", *, avoid_steps=False, window=None, fresh=False):
        street_node = any(isinstance(p,dict) and p.get("precision")=="street_node" for p in (a,b))
        if street_node and (mode!="walk" or not self.enhanced):
            return missing("街道步行点仅支持增强步行接驳，请另选可通行的位置",mode,"need_entry")
        if mode!="walk" and any(isinstance(p,dict) and p.get("pedestrianOnly") for p in (a,b)):
            return missing("只核实了步道，请另选可乘车位置",mode,"need_entry")
        if mode=="taxi":
            return self.taxi(a,b,window or Window(),fresh)
        if mode not in MODES or not coords(a) or not coords(b):
            return missing("缺少可确认的起终点", mode, "invalid")
        if a.get("id") == b.get("id") or metres(coords(a), coords(b)) < 4:
            return missing("同一地点内移动，按现场指引通行", mode, "same_site")
        ctx = window or Window()
        avoid = bool(avoid_steps and mode in ("walk", "bike"))
        # Atlas has independent street nodes and indoor gate references.
        # Never send an unresolved area centroid to a street router.
        coarse = requires_entry(a) or requires_entry(b)
        regional = self.regions(a,b) if self.enhanced and not coarse else ()
        last = "need_entry" if coarse else "missing"
        # Local pedestrian segments with two verified OSM endpoints do not
        # need a paid provider. Keep the original fallback if coverage ends,
        # precision is poor, or a fresh comparison was explicitly requested.
        local = None
        if (not fresh and mode=="walk" and not street_node and self.enhanced and
                self.caps.policy.get("localWalk",True) is True and
                all(p.get("confidence")=="high" and p.get("crs")=="WGS84" and
                    p.get("provider") in (None,"atlas") and p.get("source","").startswith("© OpenStreetMap") and
                    re.fullmatch(r"[nwr][1-9][0-9]{0,17}",str(p.get("id",""))) for p in (a,b)) and
                metres(coords(a),coords(b))<=5000):
            local = self._graph(a,b,mode,avoid,ctx,False)
            if (local.get("status")=="routed" and local.get("durationMinutes",0)>0 and
                    max(local.get("startOffsetM",1000),local.get("endOffsetM",1000))<=30):
                return local
        if regional:
            start, finish = regional
            zone = ctx.zone or start.zone
            options = [w for w in ordered(self.caps, start, mode) if self.active(w, mode)]
            if mode=="transit" and "amap" in options and self.active("amap","transit_day") and date_supported(ctx.when,zone,self.clock()):
                options.remove("amap")
                options.insert(0,"amap")
            end = self.clock() + 15.
            # First look for an authorized result across all providers. Never
            # query a primary again just because a backup supplied the result.
            for only in ([True, False] if not fresh else [False]):
                for who in options:
                    if self.clock() >= end:
                        break
                    p, q = a, b
                    try:
                        if who == "amap" and mode == "transit":
                            def tag(pt, ar):
                                if pt.get("cityCode"):
                                    return pt
                                code = city_code(self.caps, self.broker, ar, deadline=end, cache_only=only)
                                return dict(pt, cityCode=code)
                            p = tag(a, start)
                            q = (dict(b, cityCode=p["cityCode"]) if start.city==finish.city else tag(b, finish))
                        route = road_lookup(self.caps, self.broker, who, p, q, mode, start.market,
                                            avoid=avoid, at=ctx.when, zone=zone, priority=ctx.priority,
                                            fresh=fresh, deadline=end, preferences=ctx.preferences, cache_only=only,
                                            available=ctx.available)
                        return route
                    except Failure as e:
                        if not only:
                            last = e.reason
        if street_node:
            # This node is offered only after the original native way failed.
            # Repeating that graph request would spend a second local slot.
            return missing("街道步行接驳暂未核实，请在地图中确认实际走法", mode, last)
        if mode == "transit" and coarse:
            return missing("当前位置只确定到区域，请确认可通行的门、街口或集合点",mode,"need_entry")
        if mode == "transit":
            return missing("尚未取得可核对的换乘，请向运营方确认当日班次与站口", mode, last)
        if local is not None:
            return local
        return self._graph(a,b,mode,avoid,ctx,fresh)

    def _graph(self,a,b,mode,avoid,ctx,fresh):
        identity = dict(a=scoped_waypoint(a), b=scoped_waypoint(b), mode=mode, avoid=avoid)
        if mode=="walk" and any(p.get("precision")=="street" or p.get("id")=="w195061277" for p in (a,b)):
            identity["walkAccess"] = [1, *[[p.get(k) for k in ("city","district","name","kind")] for p in (a,b)]]
        def calculate(limit):
            return self.atlas.route(a,b,mode,avoid_steps=avoid)
        r = self.local("route", identity, calculate, AGE[mode], fresh=fresh, priority=ctx.priority)
        if r.get("status") == "routed":
            r.setdefault("provider", "atlas")
            r.setdefault("crs", "WGS84")
            r.setdefault("sourceCrs", "WGS84")
            r.setdefault("evidence", "network_estimate")
            r.setdefault("fromPointId", a["id"])
            r.setdefault("toPointId", b["id"])
            r.setdefault("checkedAt", int(self.clock()))
            r.setdefault("validUntil", r["checkedAt"] + AGE[mode])
        else:
            r.setdefault("mode", mode)
            r.setdefault("evidence", "unverified")
        return r

    def inside(self, point, minutes=90, *, avoid_steps=False):
        return self.local("inside", dict(p=scoped_waypoint(point), minutes=minutes, avoid=avoid_steps),
                          lambda _: self.atlas.inside(point, minutes, avoid_steps=avoid_steps), priority=2)

    def facts(self, point, when="", *, fresh=False):
        fallback = missing("待核实开放时间和预约要求")
        if not hasattr(self.atlas, "facts"):
            return fallback
        return self.local("facts", dict(p=point["id"], date=when),
                          lambda _: self.atlas.facts(point, when), 21600, fresh=fresh, priority=2)

    def _media_request(self, url, image, deadline):
        """One physical Wiki request per reservation, leaving storage to Atlas."""
        from atlas import commons
        commons.validate(url, image)
        host = urlsplit(url).hostname
        endpoint = "thumbnail" if image else "entity" if host == "www.wikidata.org" else "metadata"
        demand = Demand("wikimedia", endpoint, {"url":url}, priority=3, coalesce=False, version="public-1")
        remaining = deadline - time.monotonic()
        if remaining < .2:
            raise commons.Unavailable("timeout", 0)
        data = None

        def send(timeout):
            nonlocal data
            try:
                payload = transport.fetch(url, timeout, hosts={host}, raw=True,
                    headers={"User-Agent": commons.USER_AGENT}, limit=2_000_000 if image else 1_600_000,
                    media_type="image/jpeg" if image else "application/json")
                data = commons.decode(payload, image)
            except commons.Unavailable as exc:
                code = "limited" if exc.code == "throttled" else "protocol"
                raise Failure(code, after=exc.retry, shared=True) from None
            except (TypeError, ValueError, RecursionError):
                raise Failure("protocol", after=180, shared=True) from None
            except Failure as exc:
                # Preserve the existing reader's minimum backoff across hosts.
                minimum = {"limited":1200, "credentials":1200, "denied":1200,
                           "unavailable":120, "offline":60, "timeout":30}.get(exc.reason, 0)
                raise Failure(exc.reason, sent=exc.sent, after=max(minimum, exc.after),
                              shared=bool(minimum) or exc.shared) from None
            # Only a completion marker goes through the no-storage dispatcher.
            # Raw photos and metadata never enter the travel result journal.
            return True

        try:
            self.broker.run(demand, send, deadline=self.clock() + remaining)
        except Failure as exc:
            if not exc.sent and (exc.reason in commons.DEFERRED or exc.reason == "busy"):
                raise commons.Unavailable(exc.reason, 0) from None
            code = {"limited": "throttled", "timeout": "timeout", "protocol": "api_error",
                    "offline": "network"}.get(exc.reason, "upstream")
            raise commons.Unavailable(code, math.ceil(exc.after)) from None
        return data

    def photos(self, point, limit=3, *, fresh=False):
        from atlas import commons
        def calculate(_):
            with commons.dispatched_by(self._media_request):
                return self.atlas.photos(point, limit=limit)

        # Atlas owns the public image cache and performs withdrawal checks on
        # each read. Only coalesce concurrent work in the task journal.
        return self.local("photos", dict(p=point["id"], precision=point.get("precision"), limit=limit),
                          calculate, 0, fresh=True, priority=3)
