#!/usr/bin/env bash
# The release builder substitutes the version and the SHA-256 of its Linux archive.
set -euo pipefail

install_privacylens() (
    local tag='@RELEASE@' digest='@ARCHIVE_SHA256@'
    local file=PrivacyLens-linux-x86_64.tar.gz
    local url="https://github.com/Blake22020/PrivacyLens/releases/download/$tag"
    local data_home=${XDG_DATA_HOME:-"$HOME/.local/share"}
    local base="$data_home/privacylens" apps="$data_home/applications"
    local archive=""
    if [[ -n ${1:-} ]]; then
        [[ -f $1 ]] || { echo "Архив не найден: $1" >&2; exit 1; }
        archive=$(realpath -- "$1")
    fi
    local stage='' tmp='' entry='' installed=false

    if [[ $(uname -sm) != "Linux x86_64" ]] || ! getconf GNU_LIBC_VERSION >/dev/null 2>&1; then
        echo 'Требуется Linux x86_64 с glibc.' >&2
        exit 1
    fi
    if (( EUID == 0 )); then
        echo 'Запустите установку от обычного пользователя без sudo.' >&2
        exit 1
    fi
    [[ $tag != @* ]] || { echo 'Используйте install-linux.sh из GitHub Releases.' >&2; exit 1; }
    for tool in curl sha256sum tar ldd; do
        command -v "$tool" >/dev/null || { echo "Не найдена команда $tool." >&2; exit 1; }
    done
    cleanup() {
        if [[ -n $entry ]]; then rm -f -- "$entry"; fi
        if [[ -n $tmp ]]; then rm -rf -- "$tmp"; fi
        if ! $installed && [[ -n $stage ]]; then rm -rf -- "$stage"; fi
    }
    trap cleanup EXIT
    mkdir -p -- "$base" "$apps"
    tmp=$(mktemp -d "$base/.download.XXXXXXXX")
    stage=$(mktemp -d "$base/install.XXXXXXXX")
    cd "$tmp"
    if [[ -n $archive ]]; then
        cp -- "$archive" "$file"
    else
        echo "Загружаем PrivacyLens $tag…"
        curl -fsSL --retry 3 "$url/$file" -o "$file"
    fi
    printf '%s  %s\n' "$digest" "$file" | sha256sum --check
    tar -xzf "$file" -C "$stage" --no-same-owner
    chmod 755 "$stage/privacy-lens"

    if ! LC_ALL=C ldd "$stage/privacy-lens" > libraries 2>&1 || grep -q 'not found' libraries; then
        cat libraries >&2
        echo 'Не хватает библиотек. Установите WebKitGTK 4.1, GTK 3, libGL и libgomp. Для старых версий glibc используйте сборку из исходников из README.' >&2
        exit 1
    fi
    local runner
    if command -v uv >/dev/null; then
        runner=$(command -v uv)
    else
        local bundle=uv-x86_64-unknown-linux-musl
        curl -fsSL --retry 3 "https://github.com/astral-sh/uv/releases/download/0.8.22/$bundle.tar.gz" -o uv.tar.gz
        echo '06b891ef144bd8390fecb150838f0ff8a34ccaeecf9d744d97945d02ec7389c0  uv.tar.gz' | sha256sum --check
        tar -xzf uv.tar.gz "$bundle/uv"
        runner="$tmp/$bundle/uv"
    fi
    echo 'Устанавливаем Python 3.12 и библиотеки распознавания…'
    "$runner" venv --python 3.12 "$stage/.venv"
    "$runner" pip install --python "$stage/.venv/bin/python" -r "$stage/requirements.txt"
    cd "$stage"
    .venv/bin/python -c 'from engine.service import Workspace; import paddleocr, onnxruntime, natasha, presidio_analyzer'

    local launch icon
    launch=$(printf '%s' "$stage/privacy-lens" | sed -e 's/[%]/%%/g' -e 's/[\\"$`]/\\&/g' -e 's/\\/\\\\/g')
    icon=$(printf '%s' "$stage/icon.png" | sed -e 's/\\/\\\\/g')
    entry=$(mktemp "$apps/.privacylens.XXXXXXXX")
    cat > "$entry" <<DESKTOP
[Desktop Entry]
Type=Application
Name=PrivacyLens
Comment=Redact personal data in images
Comment[ru]=Скрытие личных данных на изображениях
Exec="$launch"
Icon=$icon
Terminal=false
Categories=Graphics;
DESKTOP
    chmod 644 "$entry"
    mv -f -- "$entry" "$apps/org.privacylens.desktop.desktop"
    installed=true
    echo "Готово. Запустите PrivacyLens из меню приложений."
)

# Keep the invocation last so a truncated download cannot start installation.
install_privacylens "$@"
