package org.privacylens.mobile;

import android.graphics.Rect;
import java.util.*;

final class Hit {
    static final String[] KEYS = {"face", "document", "name", "address", "phone", "plate", "qr", "secret",
            "metadata", "school", "city", "manual", "automatic"};
    static final String[] LABELS = {"Лицо", "Документ", "Имя", "Адрес", "Телефон", "Номер авто", "QR-код",
            "Конфиденциальные данные", "Метаданные", "Учебное заведение", "Город", "Ручная маска",
            "Автоматическая маска"};
    final String kind;
    final Rect box;
    final double confidence;
    boolean selected;
    Hit(String kind, Rect box, double confidence) {
        this.kind = kind;
        this.box = box;
        this.confidence = confidence;
        selected = box == null || kind.equals("manual") || kind.equals("automatic");
    }
    String label() {
        int i = Arrays.asList(KEYS).indexOf(kind);
        return i < 0 ? kind : LABELS[i];
    }
    static double iou(Rect a, Rect b) {
        if (a == null || b == null)
            return a == b ? 1 : 0;
        Rect intersection = new Rect(a);
        if (!intersection.intersect(b))
            return 0;
        double area = intersection.width() * intersection.height();
        return area / (a.width() * a.height() + b.width() * b.height() - area);
    }
}
