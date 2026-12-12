<div align="center">
  <img src="src/assets/privacylens-mark.png" width="72" height="72" alt="">
  <h1>PrivacyLens</h1>
  <p><strong>Скрывайте личные данные на изображениях перед публикацией.</strong></p>
  <p>Обработка на компьютере · Linux и Windows · PNG или ZIP с отчётом</p>
  <p><a href="#быстрый-запуск">Быстрый запуск</a> · <a href="#как-это-работает">Как это работает</a> · <a href="#privacybench">Результаты PrivacyBench</a></p>
</div>

| Исходник | После обработки |
| :---: | :---: |
| <img src="docs/media/sample-before.png" width="440" alt="Синтетическая карточка с именем, названием школы, городом и QR-кодом"> | <img src="docs/media/sample-after.png" width="440" alt="После обработки имя, школа, город и QR-код закрыты заливкой в цвет фона, диаграмма видна"> |

*Синтетический пример из PrivacyBench, обработанный в PrivacyLens. Выбран режим «Сплошная маска».*

## Как это работает

1. **Откройте изображение.** PrivacyLens ищет лица, личные данные в тексте, QR-коды и метаданные.
2. **Выберите сценарий публикации и рассчитайте маски.** Проверьте предложение, измените область или добавьте ручную маску. Правки сразу обновляют предпросмотр.
3. **Сравните «До» и «После».** При необходимости запустите «Сканировать результат», затем сохраните PNG или ZIP с JSON-отчётом.

Распознавание и обработка работают локально на CPU. Доступны заливка в цвет фона, пикселизация, размытие и автоматический выбор эффекта. Распознавание может пропустить детали, поэтому осмотрите результат перед публикацией.

## Быстрый запуск

Сборка из исходников требует Node.js 22+, Rust stable и 64-битного Python 3.12. Интернет нужен для установки зависимостей и загрузки моделей.

**Arch Linux**

```bash
git clone https://github.com/Blake22020/PrivacyLens.git
cd PrivacyLens
sudo pacman -S --needed base-devel pkgconf webkit2gtk-4.1 libappindicator-gtk3 perl-image-exiftool ttf-dejavu
python3.12 -m venv .venv
.venv/bin/python -m pip install -r requirements.txt
.venv/bin/python scripts/models.py
.venv/bin/python -m engine.bench --generate-only
npm ci
npm run desktop
./src-tauri/target/release/privacy-lens
```

Если Python 3.12 установлен через uv, создайте окружение командой `uv venv --python 3.12 .venv`.

<details>
<summary><strong>Windows x64 · PowerShell</strong></summary>

Установите Python 3.12, Rust с целью MSVC, Visual Studio Build Tools с компонентом «Разработка классических приложений на C++», Node.js, WebView2 и ExifTool. Добавьте ExifTool в `PATH` или укажите полный путь в `PRIVACYLENS_EXIFTOOL`.

```powershell
git clone https://github.com/Blake22020/PrivacyLens.git
cd PrivacyLens
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
.\.venv\Scripts\python.exe scripts\models.py
.\.venv\Scripts\python.exe -m engine.bench --generate-only
npm ci
npm run desktop
.\src-tauri\target\release\privacy-lens.exe
```

</details>

## PrivacyBench

Проверили четыре метода выбора масок на **400 синтетических изображениях**. Детектор показал **79,9% F1**. Гиперграф (M4) повысил долю кадров в пределах заданного риска с **60,25% до 66,25%** по сравнению с попарными связями (M3), увеличив среднюю площадь масок с **10,83% до 10,98%**. Прогон измеряет покрытие по разметке.

[Полные результаты](docs/results.md) · [Модель риска и методика](docs/methodology.md) · [Исходные измерения](benchmark-400.json)

```bash
.venv/bin/python -m pytest -q
.venv/bin/python -m engine.bench --count 400 --split all --scenario conference --threshold 16 \
  --output benchmark-400.json --checkpoint benchmark-400.partial.json
```
