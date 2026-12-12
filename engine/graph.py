"""Scenario-specific risk and exact rectangle-union optimization."""
import json
import os
from collections import defaultdict
from decimal import Decimal, ROUND_CEILING, ROUND_FLOOR
from itertools import product
from pathlib import Path

from ortools.sat.python import cp_model

ROOT = Path(__file__).resolve().parents[1]
CONFIG = json.loads(
    Path(os.environ.get("PRIVACYLENS_POLICY", ROOT / "config/risk.json")).read_text(encoding="utf-8"),
    parse_float=Decimal,
)
SCALE = 100_000


def decimal(value):
    return Decimal(str(value))


def graph(features, scenario, order=3):
    policy = CONFIG["scenarios"][scenario]
    multiplier = decimal(policy["multiplier"])
    grouped = defaultdict(list)
    confidence = {}
    terms = []
    for feature in features:
        key, kind = feature["id"], feature["kind"]
        confidence[key] = decimal(feature["confidence"])
        grouped[kind].append(key)
        weight = policy.get("weights", {}).get(kind, CONFIG["weights"][kind])
        terms.append(dict(ids=[key], score=multiplier * decimal(weight) * confidence[key], label=kind))
    for rule in CONFIG["edges"]:
        if len(rule["types"]) > order:
            continue
        seen = set()
        for ids in product(*(grouped[kind] for kind in rule["types"])):
            if len(set(ids)) != len(ids) or tuple(sorted(ids)) in seen:
                continue
            seen.add(tuple(sorted(ids)))
            score = multiplier * decimal(rule.get("scenarios", {}).get(scenario, rule["weight"]))
            for key in ids:
                score *= confidence[key]
            terms.append(dict(ids=list(ids), score=score, label=rule["label"]))
    return terms


def risk(terms, hidden=()):
    hidden = set(hidden)
    return sum((term["score"] for term in terms if hidden.isdisjoint(term["ids"])), Decimal(0))


def integer_constraint(terms, threshold):
    precision = max((max(0, -t["score"].normalize().as_tuple().exponent) for t in terms), default=0)
    scale = Decimal(10) ** precision
    weights = [int(t["score"] * scale) for t in terms]
    if sum(weights) >= 2**62:
        scale = SCALE
        weights = [int((t["score"] * scale).to_integral_value(rounding=ROUND_CEILING)) for t in terms]
    limit = min(sum(weights), int((threshold * scale).to_integral_value(rounding=ROUND_FLOOR)))
    return weights, limit


def cells(rectangles, utility=()):
    """Group disjoint cells with the same set of covering mask candidates."""
    tiles = defaultdict(lambda: [0, 0])
    boundaries = list(rectangles.values()) + [region["box"] for region in utility]
    xs = sorted({x for l, _, r, _ in boundaries for x in (l, r)})
    for left, right in zip(xs, xs[1:]):
        active = {key: b for key, b in rectangles.items() if b[0] <= left < b[2]}
        if not active:
            continue
        valued = [u for u in utility if u["box"][0] <= left < u["box"][2]]
        ys = sorted({y for _, t, _, b in [*active.values(), *(u["box"] for u in valued)] for y in (t, b)})
        for top, bottom in zip(ys, ys[1:]):
            covering = frozenset(key for key, b in active.items() if b[1] <= top < b[3])
            if covering:
                area = (right - left) * (bottom - top)
                weight = max([1, *(u["value"] for u in valued if u["box"][1] <= top < u["box"][3])])
                tiles[covering][0] += area
                tiles[covering][1] += area * weight
    return tiles


def utility_regions(features):
    return [dict(box=f["box"], value=3) for f in features
            if f["box"] and f["kind"] in {"school", "city"}]


def evaluate(features, selected, scenario, threshold, utility=(), order=3):
    selected = set(selected)
    boxes = {f["id"]: f["box"] for f in features if f["box"]}
    tiles = cells(boxes, utility)
    visible = set().union(*(ids for ids in tiles if ids.isdisjoint(selected)))
    hidden = (set(boxes) - visible) | selected
    terms = graph(features, scenario, order)
    remaining = risk(terms, hidden)
    covered = [v for ids, v in tiles.items() if not ids.isdisjoint(selected)]
    mandatory = {f["id"] for f in features if f["kind"] in CONFIG["critical"] or f["kind"] == "manual"}
    return dict(selected=sorted(selected), hidden=sorted(hidden), initial=float(risk(terms)),
                residual=float(remaining), feasible=remaining <= decimal(threshold) and mandatory <= hidden,
                area=sum(a for a, _ in covered), cost=sum(c for _, c in covered),
                edges=[{**t, "score": float(t["score"])} for t in terms])


def optimize(features, scenario, threshold, method="exact", utility=(), order=3):
    boxes = {f["id"]: f["box"] for f in features if f["box"]}
    terms = graph(features, scenario, order)
    tiles = cells(boxes, utility)
    mandatory = {f["id"] for f in features if f["kind"] in CONFIG["critical"] or f["kind"] == "manual"}
    threshold = decimal(threshold)
    status = method
    if method == "all":
        selected = {f["id"] for f in features}
    elif method == "greedy":
        selected = set(mandatory)
        def state(keys):
            uncovered = [ids for ids in tiles if ids.isdisjoint(keys)]
            hidden = (set(boxes) - set().union(*uncovered)) | keys
            return risk(terms, hidden), sum(cost for ids, (_, cost) in tiles.items() if not ids.isdisjoint(keys))
        candidates = sorted(f["id"] for f in features)
        while (before := state(selected))[0] > threshold:
            ranked = []
            for key in candidates:
                if key not in selected:
                    after, cost = state(selected | {key})
                    gain = before[0] - after
                    if gain > 0:
                        marginal = cost - before[1]
                        ranked.append((gain / marginal if marginal else Decimal("Infinity"), gain, key))
            if not ranked:
                break
            selected.add(max(ranked)[2])
    elif method == "exact":
        model = cp_model.CpModel()
        decision = {f["id"]: model.new_bool_var("mask_" + f["id"]) for f in features}
        covered = {}
        for ids in tiles:
            cell = model.new_bool_var("covered")
            model.add_max_equality(cell, [decision[key] for key in ids])
            covered[ids] = cell
        hidden = {}
        coverage_by_feature = defaultdict(list)
        for ids, cell in covered.items():
            for key in ids:
                coverage_by_feature[key].append(cell)
        for key in decision:
            if key in boxes:
                hidden[key] = model.new_bool_var("hidden_" + key)
                model.add_min_equality(hidden[key], coverage_by_feature[key])
            else:
                hidden[key] = decision[key]
        manual = {f["id"] for f in features if f["kind"] == "manual"}
        for key in mandatory:
            model.add((decision if key in manual else hidden)[key] == 1)
        weights, limit = integer_constraint(terms, threshold)
        coefficients = []
        for term, weight in zip(terms, weights):
            if not weight:
                continue
            available = model.new_bool_var("available")
            model.add_min_equality(available, [hidden[key].Not() for key in term["ids"]])
            coefficients.append(weight * available)
        model.add(sum(coefficients) <= limit)
        tie_scale = len(decision) + 1
        model.minimize(tie_scale * sum(tiles[ids][1] * cell for ids, cell in covered.items()) + sum(decision.values()))
        solver = cp_model.CpSolver()
        solver.parameters.max_time_in_seconds = 15
        solver.parameters.num_search_workers = 1
        result = solver.solve(model)
        status = solver.status_name(result)
        selected = {key for key, var in decision.items() if solver.value(var)} if result in (cp_model.OPTIMAL, cp_model.FEASIBLE) else set()
    else:
        raise ValueError("Неизвестный метод оптимизации")
    return {**evaluate(features, selected, scenario, threshold, utility, order), "status": status}
