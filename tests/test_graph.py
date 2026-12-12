from itertools import combinations

import pytest

from engine.graph import CONFIG, evaluate, graph, optimize, risk


def feature(key, kind, box, confidence=1):
    return dict(id=key, kind=kind, box=box, confidence=confidence)


def test_publication_presets_have_valid_defaults():
    expected = {"public", "conference", "internal", "social", "press", "education", "archive"}
    assert expected <= CONFIG["scenarios"].keys()
    assert all(float(item["multiplier"]) > 0 and float(item["threshold"]) >= 0
               for item in CONFIG["scenarios"].values())


def test_joint_risk_uses_all_visible_members_and_scenario_weights():
    features = [
        feature("n", "name", [0, 0, 2, 2], .8),
        feature("s", "school", [3, 0, 5, 2], .5),
        feature("c", "city", [6, 0, 8, 2], .5),
    ]
    terms = graph(features, "conference")
    assert float(risk(terms)) == pytest.approx(15.5)
    assert float(risk(terms, ["s"])) == pytest.approx(4.2)
    assert float(risk(graph(features, "public"))) == pytest.approx(16.5 * 1.25)
    assert float(risk(graph(features, "conference", order=2))) == pytest.approx(10.5)


def test_union_counts_shared_pixels_once_and_covers_critical_region():
    features = [
        feature("a", "name", [0, 0, 8, 10]),
        feature("b", "address", [5, 0, 12, 10]),
        feature("p", "phone", [3, 1, 10, 9]),
    ]
    result = evaluate(features, ["a", "b"], "conference", 0, [
        dict(box=[2, 0, 10, 10], value=2), dict(box=[4, 0, 6, 10], value=3),
    ])
    assert result["area"] == 120
    assert result["cost"] == 220
    assert result["hidden"] == ["a", "b", "p"]
    assert result["feasible"]


@pytest.mark.parametrize("threshold", [0, 3.00001, 10, 22, 100])
def test_cp_sat_matches_exhaustive_search(threshold):
    features = [
        feature("n", "name", [0, 0, 12, 8], .81349),
        feature("s", "school", [8, 4, 15, 11], .93461),
        feature("c", "city", [14, 2, 19, 8], .82637),
        feature("q", "qr", [20, 1, 26, 6]),
        feature("m", "manual", [3, 1, 5, 7]),
        feature("e", "metadata", None),
    ]
    utility = [dict(box=[8, 3, 14, 14], value=3)]
    options = [
        evaluate(features, picked, "conference", threshold, utility)
        for size in range(len(features) + 1)
        for picked in combinations([f["id"] for f in features], size)
        if "m" in picked
    ]
    exact = optimize(features, "conference", threshold, utility=utility)
    greedy = optimize(features, "conference", threshold, "greedy", utility)
    assert exact["status"] == "OPTIMAL"
    assert exact["feasible"] and greedy["feasible"]
    assert exact["cost"] == min(item["cost"] for item in options if item["feasible"])
    assert greedy["cost"] >= exact["cost"]


def test_exact_can_keep_noninteger_risk_equal_to_threshold():
    features = [feature("n", "name", [0, 0, 2, 2], .12345)]
    result = optimize(features, "public", ".61725")
    assert result["selected"] == []
    assert result["feasible"]
