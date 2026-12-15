"""Generate the three published report figures from measured data."""
import json
from pathlib import Path

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
from matplotlib.ticker import PercentFormatter

HERE = Path(__file__).resolve().parent
STYLES = {
    "M1": ("#4c576d", "X", "--"),
    "M2": ("#ca6721", "s", ":"),
    "M3": ("#297aab", "o", "--"),
    "M4": ("#537b42", "^", "-"),
}


def read(name):
    return json.loads((HERE / f"{name}.json").read_text())


def privacycut():
    titles = (("oracle", "Эталонные признаки"), ("real", "Реальный детектор"))
    fig, axes = plt.subplots(1, 2, figsize=(11, 4.5), sharex=True, sharey=True, layout="constrained")
    fig.suptitle("Остаточные утечки и сохранённая полезность · 48 сцен")
    for ax, (mode, title) in zip(axes, titles):
        rows = [r for r in read(mode)["summary"] if r["group"] == "all"]
        for method, (color, marker, linestyle) in STYLES.items():
            points = sorted({(r["leak_rate"], r["utility"]) for r in rows if r["method"] == method})
            ax.plot(*zip(*points), color=color, marker=marker, linestyle=linestyle, label=method, alpha=.9)
        ax.set(title=title, xlabel="Доля открытых эталонных признаков")
        ax.xaxis.set_major_formatter(PercentFormatter(1))
        ax.yaxis.set_major_formatter(PercentFormatter(1))
        ax.grid(alpha=.22)
    axes[0].set_ylabel("Сохранённая взвешенная площадь")
    axes[0].legend(loc="lower right")
    fig.savefig(HERE / "leakage-utility.png", dpi=170)
    plt.close(fig)

    fig, axes = plt.subplots(1, 2, figsize=(11, 4.5), sharex=True, sharey=True, layout="constrained")
    fig.suptitle("Доля сцен, прошедших полную модель риска и проверку критичных признаков")
    for ax, (mode, title) in zip(axes, titles):
        rows = [r for r in read(mode)["summary"] if r["group"] == "all"]
        for method, (color, marker, linestyle) in STYLES.items():
            points = [(r["threshold"], r["protected"]) for r in rows if r["method"] == method]
            ax.plot(*zip(*points), color=color, marker=marker, linestyle=linestyle, label=method, alpha=.9)
        ax.set(title=title, xlabel="Порог оптимизатора", ylim=(-.035, 1.075))
        ax.yaxis.set_major_formatter(PercentFormatter(1))
        ax.grid(alpha=.22)
    axes[0].set_ylabel("Доля сцен в допустимом риске")
    axes[1].legend(loc="lower right")
    fig.savefig(HERE / "risk-thresholds.png", dpi=170)
    plt.close(fig)


def idspace():
    scans = read("idspace")["scans"]
    fig, ax = plt.subplots(figsize=(11, 4.2), layout="constrained")
    for key, title, color, marker in (("baseline", "До правки", "#4c576d", "o"),
                                       ("current", "После правки", "#297aab", "^")):
        rows = scans[key]["rows"]
        ratios = [r["measurements"][0]["covered"] for r in rows]
        ax.plot(range(len(rows)), ratios, color=color, marker=marker, label=title, linewidth=1.1, markersize=4, alpha=.83)
    ax.set(title="IDSpace · покрытие рамки документа всеми масками M1",
           xlabel="Номер изображения", ylabel="Закрытая часть эталонной рамки", ylim=(-.045, 1.055))
    ax.yaxis.set_major_formatter(PercentFormatter(1))
    ax.grid(alpha=.22)
    ax.legend(loc="upper left")
    fig.savefig(HERE / "idspace-coverage.png", dpi=170)
    plt.close(fig)


if __name__ == "__main__":
    privacycut()
    idspace()
