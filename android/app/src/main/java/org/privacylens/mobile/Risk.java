package org.privacylens.mobile;

import android.content.res.AssetManager;
import android.graphics.*;
import java.util.*;
import org.json.*;

final class Risk {
    final JSONObject policy, scenarios, weights;
    final JSONArray rules;
    final Set<String> critical = new HashSet<>();
    final List<String> keys = new ArrayList<>();
    final List<String> labels = new ArrayList<>();
    Risk(AssetManager assets) {
        try {
            policy = new JSONObject(Detector.asset(assets, "risk.json"));
            scenarios = policy.getJSONObject("scenarios");
            weights = policy.getJSONObject("weights");
            rules = policy.getJSONArray("edges");
            JSONArray list = policy.getJSONArray("critical");
            for (int i = 0; i < list.length(); i++) critical.add(list.getString(i));
            for (Iterator<String> it = scenarios.keys(); it.hasNext();) {
                String key = it.next();
                keys.add(key);
                labels.add(scenarios.getJSONObject(key).getString("label"));
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
    int threshold(String key) {
        return scenarios.optJSONObject(key).optInt("threshold");
    }
    static class Settings {
        String scenario = "conference", method = "exact", effect = "solid";
        int limit = 16;
        Settings copy() {
            Settings s = new Settings();
            s.scenario = scenario;
            s.method = method;
            s.effect = effect;
            s.limit = limit;
            return s;
        }
    }
    static class Score {
        double risk;
        int hidden;
        boolean feasible = true;
        long area, cost;
        final List<String> edges = new ArrayList<>();
    }
    static long area(Region region) {
        RegionIterator it = new RegionIterator(region);
        Rect r = new Rect();
        long pixels = 0;
        while (it.next(r)) pixels += (long) r.width() * r.height();
        return pixels;
    }
    static Region masks(List<Hit> hits) {
        Region r = new Region();
        for (Hit f : hits)
            if (f.selected && f.box != null)
                r.union(f.box);
        return r;
    }
    static boolean covered(Region masks, Rect box) {
        if (box == null)
            return true;
        if (masks.quickReject(box))
            return false;
        Region remainder = new Region(box);
        return !remainder.op(masks, Region.Op.DIFFERENCE);
    }
    Score score(List<Hit> hits, Settings s, boolean initial) {
        return evaluate(hits, s, initial ? new Region() : masks(hits), 3, initial, true);
    }
    Score evaluate(List<Hit> hits, Settings s, Region masks, int order, boolean initial, boolean details) {
        Score result = new Score();
        JSONObject scenario = scenarios.optJSONObject(s.scenario);
        double multiplier = scenario.optDouble("multiplier");
        HashMap<String, Double> totals = new HashMap<>();
        Region valued = new Region();
        for (Hit f : hits) {
            if (f.kind.equals("school") || f.kind.equals("city"))
                valued.union(f.box);
            if (!initial && covered(masks, f.box)) {
                result.hidden++;
                continue;
            }
            if (critical.contains(f.kind))
                result.feasible = false;
            result.risk += weights.optDouble(f.kind, 0) * multiplier * f.confidence;
            totals.put(f.kind, totals.getOrDefault(f.kind, 0d) + f.confidence);
        }
        // Every rule contains distinct kinds, so the product of confidence sums
        // is the sum over all individual combinations, without materializing them.
        for (int i = 0; i < rules.length(); i++) {
            JSONObject rule = rules.optJSONObject(i);
            JSONArray types = rule.optJSONArray("types");
            if (types.length() > order)
                continue;
            JSONObject overrides = rule.optJSONObject("scenarios");
            double factor = rule.optDouble("weight");
            if (overrides != null)
                factor = overrides.optDouble(s.scenario, factor);
            factor *= multiplier;
            for (int j = 0; j < types.length(); j++) factor *= totals.getOrDefault(types.optString(j), 0d);
            result.risk += factor;
            if (details && factor > 0)
                result.edges.add(rule.optString("label") + "  ·  " + format(factor));
        }
        result.feasible &= result.risk <= s.limit + 1e-8;
        result.area = area(masks);
        valued.op(masks, Region.Op.INTERSECT);
        result.cost = result.area + 2 * area(valued);
        return result;
    }
    static String format(double value) {
        return String.format(Locale.ROOT, "%.1f", value).replace('.', ',');
    }

    private static boolean fixed(Hit hit) {
        return hit.kind.equals("manual") || hit.kind.equals("automatic");
    }

    // Exact subset search for small pages. Bound runtime on dense scans and retain
    // the best feasible solution, starting from the greedy upper bound.
    String optimize(List<Hit> hits, Settings s, int order) {
        boolean all = s.method.equals("all");
        for (Hit f : hits) f.selected = all || critical.contains(f.kind) || fixed(f);
        if (all)
            return "ALL";
        // Dense scans also use threshold-driven greedy selection; never switch
        // implicitly to the mask-all baseline.
        Score best = evaluate(hits, s, masks(hits), order, false, false);
        while (!best.feasible) {
            Hit next = null;
            double rank = -1;
            for (Hit f : hits)
                if (!f.selected) {
                    f.selected = true;
                    Score after = evaluate(hits, s, masks(hits), order, false, false);
                    f.selected = false;
                    double delta = (best.risk - after.risk) / Math.max(1, after.cost - best.cost);
                    if (delta > rank) {
                        rank = delta;
                        next = f;
                    }
                }
            if (next == null)
                break;
            next.selected = true;
            best = evaluate(hits, s, masks(hits), order, false, false);
        }
        if (s.method.equals("greedy"))
            return "GREEDY";
        List<Hit> choices = new ArrayList<>();
        for (Hit f : hits)
            if (f.box != null && !fixed(f))
                choices.add(f);
        if (choices.size() > 16)
            return "GREEDY_FALLBACK";
        long deadline = System.nanoTime() + 750_000_000L;
        int winner = 0;
        for (int j = 0; j < choices.size(); j++)
            if (choices.get(j).selected)
                winner |= 1 << j;
        boolean timedOut = false;
        for (int bits = 0; bits < (1 << choices.size()); bits++) {
            if ((bits & 31) == 0 && System.nanoTime() > deadline) {
                timedOut = true;
                break;
            }
            for (int j = 0; j < choices.size(); j++) choices.get(j).selected = (bits & (1 << j)) != 0;
            Score test = evaluate(hits, s, masks(hits), order, false, false);
            if (test.feasible
                    && (test.cost < best.cost
                            || (test.cost == best.cost
                                    && Integer.bitCount(bits) < Integer.bitCount(winner)))) {
                best = test;
                winner = bits;
            }
        }
        for (int j = 0; j < choices.size(); j++) choices.get(j).selected = (winner & (1 << j)) != 0;
        return timedOut ? "FEASIBLE" : "OPTIMAL";
    }
}
