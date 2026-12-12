# PrivacyLens

Настольное приложение для локального обезличивания изображений. Разработано для конференции «Инженеры будущего». Поддерживает PNG, JPEG, WebP, BMP и однокадровый TIFF.

## Установка из исходников

Нужны Node.js 22 или новее, Rust stable и 64-битный Python 3.12. Первичная установка зависимостей и моделей требует доступа к интернету.

**Arch Linux**

```bash
sudo pacman -S --needed base-devel pkgconf webkit2gtk-4.1 libappindicator-gtk3 perl-image-exiftool ttf-dejavu
python3.12 -m venv .venv
.venv/bin/python -m pip install -r requirements.txt
.venv/bin/python scripts/models.py
.venv/bin/python -m engine.bench --generate-only
npm ci
npm run desktop
./src-tauri/target/release/privacy-lens
```

Для Python 3.12 на Arch можно использовать `uv python install 3.12` и заменить команду создания окружения на `uv venv --python 3.12 .venv`.

**Windows x64, PowerShell**

Установите Python 3.12, Rust с целью MSVC, Visual Studio Build Tools с компонентом «Разработка классических приложений на C++», Node.js, WebView2 и ExifTool. Добавьте ExifTool в `PATH` или укажите полный путь в `PRIVACYLENS_EXIFTOOL`.

```powershell
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
.\.venv\Scripts\python.exe scripts\models.py
.\.venv\Scripts\python.exe -m engine.bench --generate-only
npm ci
npm run desktop
.\src-tauri\target\release\privacy-lens.exe
```

## Работа с изображением

1. Откройте изображение или учебный пример. Выберите сценарий публикации и порог в баллах.
2. Нажмите «Рассчитать маски». Изучите рамки, признаки и группы в разделе «Гиперграф». Можно включить отдельные маски, а также нарисовать, уточнить координаты или удалить ручную маску.
3. Сравните исходник с результатом. Правки масок обновляют результат без распознавания. Если хотите заново проверить обработанные пиксели, нажмите «Сканировать результат».
4. Экспортируйте PNG или ZIP с изображением и JSON-отчётом. Отчёт содержит баллы, количество признаков, площадь скрытия, режим проверки и SHA-256 экспортированных байтов.

Модели работают на CPU. React вызывает Python через Tauri и приватный канал стандартного ввода и вывода. Обработка и проверка идут локально. При отсутствии ExifTool Pillow создаёт свежий RGB PNG, а верификатор дополнительно проверяет отсутствие вспомогательных блоков PNG. Распознавание способно пропустить данные, особенно мелкий и повёрнутый текст. Осмотрите результат перед публикацией.

## Проверка и PrivacyBench

```bash
.venv/bin/python -m pytest -q
.venv/bin/python -m engine.bench --count 400 --split all --scenario conference --threshold 16 --output benchmark-400.json --checkpoint benchmark-400.partial.json
```

[Результаты прогона на 400 изображениях](docs/results.md) · [Модель риска и методика сравнения](docs/methodology.md).
