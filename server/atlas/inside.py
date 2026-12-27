"""Time-budgeted scenic walks using published route evidence and real OSM data."""
from __future__ import annotations

import json
import re
import time

from .common import COPYRIGHT, OSM, OSM_DATE, coords, key, metres, readonly
from .guides import GUIDE_STEPS, ORDERED, OPERATORS, REVIEWED
from .places import access, by_id, canonical, point
from .regions import local_pack
from .walk import BudgetExceeded, Graph, bounds, neighbourhood


def response(nodes=(), legs=(), facilities=(), *, reason, code, guide="", minutes=90):
    status = "routed" if legs and len(legs)+1 == len(nodes) else "suggested" if nodes or facilities else "missing"
    total = sum(p["distanceM"] for p in legs) if status == "routed" else None
    duration = sum(p["durationMinutes"] for p in legs) if status == "routed" else None
    out = dict(status=status, code=code, nodes=list(nodes), legs=list(legs), facilities=list(facilities),
               distanceM=total, durationMinutes=duration, durationEstimated=bool(legs),
               budgetMinutes=minutes, reason=reason, source=OSM, sourceUrl=COPYRIGHT,
               snapshotAt=OSM_DATE, checkedAt=int(time.time()))
    if guide:
        out.update(guideUrl=guide, guideReviewed=REVIEWED)
    if duration is not None:
        out["remainingMinutes"] = max(0, minutes-duration)
        out["scope"] = "步行时间按路长估算，未含拍照、停留、安检及排队"
    return out


def unavailable(minutes, known=None):
    guide = (known or {}).get("guideUrl", "")
    if known and known.get("id") in GUIDE_STEPS and guide:
        steps = GUIDE_STEPS[known["id"]]
        itinerary = " → ".join(v[0] for v in steps)
        result = response(reason=f"参考顺序为{itinerary}。需另核接驳与开放情况，未计算步行时间",
                          code="guide", guide=guide, minutes=minutes)
        result.update(status="suggested", source=known["operator"], sourceUrl=guide,
                      guideSteps=[dict(name=name, mode=mode, note=note) for name, mode, note in steps])
        result.pop("snapshotAt", None)
        return result
    return response(reason="暂无可核验的园内导览，未把附近地点当成园内节点", code="no_inside",
                    guide=guide, minutes=minutes)


def _island(db, root, known, graph, minutes):
    """Only retain named, still-valid references from the island route.

    One of the previous north-gate IDs is absent in the current catalogue.
    Never draw through a missing vertex. Recompute *every* leg from the current
    pedestrian graph, including the return to the actual visitor ferry.
    """
    options = json.loads((root / "island-walk.json").read_text(encoding="utf8"))
    visits = []
    for segment in options[-1][:8]:
        row = by_id(db, segment["ref"])
        if row is not None and key(row["name"]) == key(segment["end"]):
            visits.append(dict(point(row), confidence="high", parentId=known["id"]))
    if len(visits) < 2 or visits[-1]["id"] != "r9964491":
        return unavailable(minutes, known)
    ferry = visits.pop()
    nodes, legs, best, elapsed = [ferry], [], None, 0
    for visit in visits:
        leg = graph.search(coords(nodes[-1]), coords(visit), alternatives=True)
        if not leg:
            continue
        elapsed += leg["durationMinutes"] + 8
        if elapsed >= minutes:
            break
        nodes.append(visit)
        legs.append(leg)
        back = graph.search(coords(visit), coords(ferry), alternatives=True)
        if back and elapsed + back["durationMinutes"] <= minutes:
            best = response(nodes+[ferry], legs+[back], minutes=minutes,
                            code="island_ring", guide=known["guideUrl"],
                            reason="三丘田码头往返，按当前地图步道计算。游览时长不含船程、排队和返程候船时间")
    if best:
        return best
    return response([ferry], code="time_budget", guide=known["guideUrl"], minutes=minutes,
                    reason="没有符合当前条件和时长的完整往返步道，请先确认登岛码头和返程船班")


def _west_island(db, root, known, minutes, deadline, avoid_steps):
    from .guides import WEST_PIERS
    from .walk import route
    fallback = unavailable(minutes, known)
    # Reserve time for queues, check-in and a short stop. The optional
    # out-and-back walk never covers the ferry or the village itinerary.
    if minutes < 130:
        return fallback
    pier, summit = (by_id(db, ident) for ident in ("n4848404944", "n5313520049"))
    if not pier or not summit or summit["name"] != "牛王岭":
        return fallback
    nodes = [dict(point(row), confidence="high", parentId=known["id"]) for row in (pier,summit,pier)]
    legs = []
    for a, b in zip(nodes, nodes[1:]):
        leg = route(db, root, a, b, "walk", deadline=deadline, avoid_steps=avoid_steps)
        if (leg["status"] != "routed" or leg.get("network") != "RD70" or
                leg["startOffsetM"] > 12 or leg["endOffsetM"] > 12):
            return fallback
        legs.append(leg)
    if sum(leg["durationMinutes"] for leg in legs) + 50 > minutes:
        return fallback
    result = response(nodes, legs, minutes=minutes, code="west_island_ring", guide=known["guideUrl"],
                      reason="仅适用于当天确认从冬季码头往返牛王岭。请先核对返程码头和末班船，"
                             "离岛码头可能分流。图中未含渔村行程、船程和候船时间")
    result.update(guideSteps=fallback["guideSteps"], noticeUrl=WEST_PIERS)
    return result


def _ordered(db, known, graph, minutes, gates, facilities):
    nodes = []
    for ident in ORDERED[known["id"]]:
        row = by_id(db, ident)
        if row is None:
            return unavailable(minutes, known)
        nodes.append(gates.get(ident) or dict(point(row), confidence="high", parentId=known["id"]))
    guide = OPERATORS[known["id"]][1]
    legs = []
    for a, b in zip(nodes, nodes[1:]):
        route = graph.search(coords(a), coords(b), alternatives=True)
        if not route:
            return response(nodes, facilities=facilities, minutes=minutes, guide=guide, code="ordered",
                            reason="可按公开导览依次查看，部分步道未连通，未计算全程时间")
        legs.append(route)
    if sum(p["durationMinutes"] for p in legs)+5*(len(nodes)-2) > minutes:
        # Keep the real entrance and exit for short visits. If time only permits
        # a subset of the intermediate stops the last leg must be routed anew.
        for n in range(len(nodes)-2, 1, -1):
            last = graph.search(coords(nodes[n-1]), coords(nodes[-1]))
            if last:
                shortened = legs[:n-1]+[last]
                if sum(p["durationMinutes"] for p in shortened)+5*(n-1) <= minutes:
                    return response(nodes[:n]+[nodes[-1]], shortened, facilities,
                                    code="short_walk", guide=guide, minutes=minutes,
                                    reason="时间较紧，缩短游览顺序并保留出入口，安检和排队需另留时间")
        return response([nodes[0], nodes[-1]], facilities=facilities, guide=guide,
                        minutes=minutes, code="time_budget", reason="所选时长不足以完成建议参观顺序，请先核对进出口")
    reason = ("东大寺境内局部步道，南大门至二月堂。参拜、购票及返程需另留时间"
              if known["id"] in {"w1134669589", "Q460367"} else
              "按导览节点和地图步道建议顺序，留意当日开放范围、单向通行及出口")
    return response(nodes, legs, facilities, code="ordered_walk", guide=guide, minutes=minutes, reason=reason)


def _sight_walk(graph, gates, sights, facilities, minutes):
    # A gate without a known direction is never silently relabelled as an
    # entrance or exit. When no gate exists a local path stays local.
    start = [g for g in gates if g["role"] in {"ENTRANCE", "GATE"}]
    end = [g for g in gates if g["role"] in {"EXIT", "GATE"}]
    start.sort(key=lambda g: (g["role"] != "ENTRANCE", "主" not in g["name"] and "正门" not in g["name"]))
    end.sort(key=lambda g: g["role"] != "EXIT")
    interesting = [s for s in sights if s["kind"] in {"LOOKOUT", "LIFT", "WHARF", "SIGHT", "STATION"}]
    choices, network = start[:4] + interesting[:4], []
    for candidate in choices:
        selected, legs = [candidate], []
        used_names = {candidate["name"]}
        possible = min(5, int(minutes/14)+1)
        remaining = minutes
        for _ in range(possible):
            here = coords(selected[-1])
            options = sorted((p for p in interesting if p["name"] not in used_names and
                              metres(here, coords(p)) > 15), key=lambda p: metres(here, coords(p)))
            for target in options[:10]:
                leg = graph.search(here, coords(target), alternatives=True)
                if leg and leg["durationMinutes"]+8 <= remaining:
                    selected.append(target)
                    legs.append(leg)
                    used_names.add(target["name"])
                    remaining -= leg["durationMinutes"]+8
                    break
            else:
                break
        if not legs:
            continue
        finished = False
        exits = sorted(end, key=lambda p: (p["role"] != "EXIT",
                       metres(coords(selected[-1]), coords(p))))
        for gate in exits[:4]:
            leg = graph.search(coords(selected[-1]), coords(gate), alternatives=True)
            if leg and leg["durationMinutes"] <= remaining:
                selected.append(gate)
                legs.append(leg)
                finished = True
                break
        directions = (candidate["role"] == "ENTRANCE" and finished and selected[-1]["role"] == "EXIT")
        network.append(((directions, finished, candidate in start, len(legs)), selected, legs))
    if network:
        score, nodes, legs = max(network, key=lambda n: n[0])
        reason = ("已串联出入口及园内看点，具体通行以现场为准" if score[0] else
                  "园内局部步道参考，门点方向或开放状态待核对。请另留进出园时间")
        return response(nodes, legs, facilities, reason=reason, code="walk", minutes=minutes)
    if sights or facilities or gates:
        return response((gates[:3] + sights[:5]), facilities=facilities, minutes=minutes, code="sites",
                        reason="有园内节点或服务点，缺少完整步道，未估算步行时间")
    return unavailable(minutes)


def inside(db, root, supplied, minutes, *, avoid_steps=False, deadline=None):
    if type(minutes) is not int or not 1 <= minutes <= 1440:
        return response(reason="未提供有效的游览时长", code="duration", minutes=None)
    known = canonical(db, supplied)
    if not known:
        return unavailable(minutes)
    if deadline is None:
        deadline = time.monotonic() + 2.25
    if time.monotonic() >= deadline:
        return unavailable(minutes, known)
    if known["id"] == "r22578412":
        from . import corridor
        leg = corridor.route(root, inside=True)
        if leg and leg["durationMinutes"] <= minutes:
            return response([leg["fromPoint"], leg["toPoint"]], [leg], minutes=minutes,
                            code="promenade", reason=leg["assumption"], guide=corridor.PUBLIC_GUIDE)
        return unavailable(minutes, known)
    if known["id"] == "r9443829":
        return _west_island(db, root, known, minutes, deadline, avoid_steps)
    if known["id"] in GUIDE_STEPS:
        # Shuttle-based visits must not become inferred all-walking routes.
        return unavailable(minutes, known)
    island = known["id"] == "r10994474"
    if known["role"] == "STREET":
        from .streets import preview
        try:
            path = preview(root, known, minutes, deadline, avoid_steps)
        except BudgetExceeded:
            path = None
        if path:
            return response(*path, code="street_walk", minutes=minutes,
                            reason="该街道的一段连续步行路线。两端是实测路网节点，非专用进出口")
        return unavailable(minutes, known)
    if known["id"][0] != "w" and known["id"] not in ORDERED and not island:
        return unavailable(minutes, known)
    if known["role"] in {"BRANCH", "STATION", "ENTRANCE", "EXIT", "PARKING", "TICKET", "VISITOR", "GATE", "PICKUP"}:
        return unavailable(minutes, known)
    graph = Graph(deadline, avoid_steps=avoid_steps)
    origin = coords(known)
    gates = {g["id"]: g for g in access(db, known["id"]) if g["role"] in {"GATE", "ENTRANCE", "EXIT"}}
    facilities, sites = [], []
    try:
        for chunk in neighbourhood(db, root, bounds(origin, origin, 2000), deadline):
            graph.add(*chunk)
        if island:
            return _island(db, root, known, graph, minutes)
        parent = -int(known["id"][1:]) if known["id"][0] == "w" else None
        candidates = (s for s in graph.sites.values() if s.parent == parent)
        for site in sorted(candidates, key=lambda s: metres(origin, s.xy)):
            p = site.to_point(known)
            if site.kind == 1:
                if not re.search(r"通勤|员工|职工|后勤|工作|货运|专用|禁止|车辆|施工|内部|staff|private", p["name"], re.I):
                    gates.setdefault(p["id"], p)
            elif site.kind in (2, 3, 8, 9):
                facilities.append(p)
            elif site.name and key(site.name) != key(known["name"]) and p["id"] != "n14026617303":
                # The alternate-language label of 豫园 is not a second sight.
                sites.append(p)
        facilities = sorted(facilities, key=lambda s: s["kind"] == "REST")[:12]
        if known["id"] in ORDERED:
            regional = local_pack(root, origin)
            if not graph.edges and (regional / "roads.json").is_file():
                from .roads import RoadGraph
                with readonly(regional / "roads.sqlite") as routes:
                    detailed = RoadGraph(routes, deadline, "walk", avoid_steps)
                    for ident in ORDERED[known["id"]]:
                        ref = by_id(db, ident)
                        if ref:
                            detailed.around(coords(point(ref)), True)
                    return _ordered(db, known, detailed, minutes, gates, facilities)
            return _ordered(db, known, graph, minutes, gates, facilities)
        result = _sight_walk(graph, list(gates.values()), sites[:50], facilities, minutes)
        if known.get("guideUrl"):
            result.update(guideUrl=known["guideUrl"], guideReviewed=REVIEWED)
        return result
    except BudgetExceeded:
        return response((list(gates.values())[:3] + sites[:5]), facilities=facilities[:10],
                        reason="未在时限内完成园内步道核对", code="budget", minutes=minutes,
                        guide=known.get("guideUrl", ""))

