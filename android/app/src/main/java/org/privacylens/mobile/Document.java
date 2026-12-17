package org.privacylens.mobile;

import android.graphics.*;
import java.security.*;
import java.util.*;
import org.json.*;

final class Document {
    final Risk risk;
    final Bitmap image;
    final Detector.Scan scan;
    final ArrayList<Rect> manual = new ArrayList<>();
    final ArrayList<Rect> automatic = new ArrayList<>();
    final List<Hit> hits = new ArrayList<>();
    Risk.Settings settings;
    Redaction layers;
    Detector.Scan checked;
    Risk.Score initial, current, remaining;
    String status;
    byte[] verified;
    boolean saved, dirty;

    Document(Risk risk, Risk.Settings settings, Bitmap image, Detector.Scan scan) {
        this.image = image;
        this.scan = scan;
        this.risk = risk;
        hits.addAll(scan.hits);
        apply(settings);
        dirty = false;
    }
    void apply(Risk.Settings s) {
        settings = s;
        status = risk.optimize(hits, s, 3);
        changed();
    }
    void changed() {
        hits.clear();
        hits.addAll(scan.hits);
        for (Rect r : manual) hits.add(new Hit("manual", r, 1));
        for (Rect r : automatic) hits.add(new Hit("automatic", r, 1));
        layers = new Redaction(image, hits, risk, settings.effect);
        initial = risk.score(hits, settings, true);
        current = risk.score(hits, settings, false);
        verified = null;
        remaining = null;
        checked = null;
        saved = false;
        dirty = true;
    }
    void verify(Detector detector) throws Exception {
        // A failed retry must not leave the previous PNG available for export.
        checked = null;
        remaining = null;
        verified = null;
        byte[] bytes = layers.png();
        Bitmap decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
        if (decoded == null)
            throw new java.io.IOException();
        try {
            Detector.Scan next = detector.scan(decoded, new java.io.ByteArrayInputStream(bytes));
            remaining = risk.score(next.hits, settings, true);
            checked = next;
            verified = bytes;
        } finally {
            decoded.recycle();
        }
    }
    void prepare(Detector detector) throws Exception {
        // Make the initial selection safe before examining the rendered output.
        if (!current.feasible) {
            status = risk.optimize(hits, settings, 3);
            changed();
        }
        // Every retry adds previously uncovered pixels to the solid masks.
        // If a pass cannot extend them, rendering again would produce the same PNG.
        // Bound retries even when OCR moves a box one pixel at a time.
        for (int pass = 0; ; pass++) {
            verify(detector);
            if (pass >= 3 || !checked.tags.isEmpty() || remaining.feasible)
                return;
            if (!addVerificationMasks(checked))
                return;
            changed();
        }
    }
    // Select only the additional masks needed by the actual PNG findings.
    // Previously masked regions are not credited in this new risk calculation:
    // a detector may still read a finding after blur or pixelation.
    boolean addVerificationMasks(Detector.Scan residual) {
        if (!residual.tags.isEmpty() || risk.score(residual.hits, settings, true).feasible)
            return false;
        List<Hit> candidates = new ArrayList<>();
        for (Hit hit : residual.hits)
            candidates.add(new Hit(hit.kind, hit.box, hit.confidence));
        risk.optimize(candidates, settings, 3);

        Region covered = new Region();
        for (Rect box : automatic) covered.union(box);
        boolean added = false;
        for (Hit hit : candidates) {
            if (hit.selected && hit.box != null && !hit.box.isEmpty()
                    && !Risk.covered(covered, hit.box)) {
                automatic.add(new Rect(hit.box));
                covered.union(hit.box);
                added = true;
            }
        }
        return added;
    }
    boolean canSave() {
        return current.feasible && checked != null && verified != null && checked.ready
                && checked.tags.isEmpty() && remaining.feasible;
    }
    JSONObject report(byte[] png) throws Exception {
        JSONObject summary = new JSONObject();
        for (Hit f : hits) summary.put(f.kind, summary.optInt(f.kind) + 1);
        JSONObject check =
                new JSONObject()
                        .put("mode", checked == null ? "cached_findings" : "rescan")
                        .put("passed", canSave())
                        .put("residual", checked == null ? current.risk : remaining.risk)
                        .put("findings", checked == null ? JSONObject.NULL : checked.hits.size())
                        .put("clean_metadata", checked == null || checked.tags.isEmpty())
                        .put("initial_detectors_ready", scan.ready)
                        .put("detectors_ready", checked == null ? scan.ready : checked.ready)
                        .put("sha256", Redaction.hex(MessageDigest.getInstance("SHA-256").digest(png)))
                        .put("notes",
                                new JSONArray(checked == null ? scan.notes : checked.notes)
                                        .put("Проверьте результат вручную."));
        return new JSONObject()
                .put("scenario", settings.scenario)
                .put("threshold", settings.limit)
                .put("risk_before", initial.risk)
                .put("modeled_residual", current.risk)
                .put("masked_pixels", current.area)
                .put("weighted_mask_cost", current.cost)
                .put("mask_style", settings.effect)
                .put("feature_counts", summary)
                .put("dimensions", new JSONArray().put(image.getWidth()).put(image.getHeight()))
                .put("verification", check)
                .put("algorithm", settings.method)
                .put("selection", status);
    }
}
