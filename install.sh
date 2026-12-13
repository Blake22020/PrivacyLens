#!/usr/bin/env bash
set -euo pipefail

root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
cd "$root"

case "${1:-}" in
    --system-deps)
        if (( EUID != 0 )); then exec sudo bash "$root/install.sh" --system-deps; fi
        if command -v apt-get >/dev/null; then
            apt-get update
            apt-get install -y build-essential pkg-config libwebkit2gtk-4.1-dev libssl-dev libgl1 libgomp1 libimage-exiftool-perl fonts-dejavu-core
        elif command -v dnf >/dev/null; then
            dnf install -y gcc gcc-c++ make pkgconf-pkg-config webkit2gtk4.1-devel openssl-devel mesa-libGL libgomp perl-Image-ExifTool dejavu-sans-fonts
        elif command -v pacman >/dev/null; then
            pacman -S --needed base-devel pkgconf webkit2gtk-4.1 openssl libglvnd gcc-libs perl-image-exiftool ttf-dejavu
        elif command -v zypper >/dev/null; then
            zypper install gcc gcc-c++ make pkg-config 'pkgconfig(webkit2gtk-4.1)' libopenssl-devel libGL1 libgomp1 perl-Image-ExifTool dejavu-fonts
        else
            echo 'Установите GCC, pkg-config, WebKitGTK 4.1 (dev), OpenSSL (dev), libGL, libgomp, ExifTool и DejaVu Sans.' >&2
            exit 1
        fi
        exit
        ;;
    '') ;;
    *) echo "Использование: $0 [--system-deps]" >&2; exit 2 ;;
esac
if (( EUID == 0 )); then
    echo 'Запустите установку от обычного пользователя.' >&2
    exit 1
fi
if [[ $(uname -m) != x86_64 ]] || ! getconf GNU_LIBC_VERSION >/dev/null 2>&1; then
    echo 'Требуется Linux x86_64 с glibc.' >&2
    exit 1
fi
for tool in node npm cargo rustc pkg-config; do
    command -v "$tool" >/dev/null || { echo "Не найдена команда $tool" >&2; exit 1; }
done
pkg-config --exists webkit2gtk-4.1 || { echo 'Установите WebKitGTK 4.1: ./install.sh --system-deps' >&2; exit 1; }

data_home=${XDG_DATA_HOME:-"$HOME/.local/share"}
base="$data_home/privacylens"
applications="$data_home/applications"
mkdir -p -- "$base" "$applications"
stage=$(mktemp -d "$base/install.XXXXXXXX")
desktop_tmp=''
installed=false
cleanup() {
    if [[ -n $desktop_tmp ]]; then rm -f -- "$desktop_tmp"; fi
    if ! $installed; then rm -rf -- "$stage"; fi
}
trap cleanup EXIT

cp -R -- engine config docs/licenses "$stage/"
mkdir -p "$stage/docs/media"
cp docs/media/sample-before.png "$stage/docs/media/"
mkdir -- "$stage/models"
cp -- requirements.txt src-tauri/icons/icon.png "$stage/"
mkdir -- "$stage/scripts"
cp -- scripts/models.py "$stage/scripts/"
if [[ -d models ]]; then cp -R -- models/. "$stage/models/"; fi

if command -v python3.12 >/dev/null; then
    python3.12 -m venv "$stage/.venv"
elif command -v uv >/dev/null; then
    uv venv --python 3.12 --seed "$stage/.venv"
else
    echo 'Установите Python 3.12 с модулем venv или uv.' >&2
    exit 1
fi
"$stage/.venv/bin/python" -m pip install -r "$stage/requirements.txt"
"$stage/.venv/bin/python" "$stage/scripts/models.py"

npm ci
# The script has already staged desktop resources next to the executable.
CARGO_TARGET_DIR="$root/src-tauri/target" npm run desktop -- --config '{"bundle":{"resources":null}}'
install -m 755 src-tauri/target/release/privacy-lens "$stage/privacy-lens"

# Desktop Entry Exec has a separate quoting layer on top of string escaping.
launch=$(printf '%s' "$stage/privacy-lens" | sed -e 's/[%]/%%/g' -e 's/[\\"$`]/\\&/g' -e 's/\\/\\\\/g')
icon=$(printf '%s' "$stage/icon.png" | sed -e 's/\\/\\\\/g')
desktop_tmp=$(mktemp "$applications/.privacylens.XXXXXXXX")
cat > "$desktop_tmp" <<DESKTOP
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
chmod 644 "$desktop_tmp"
mv -f -- "$desktop_tmp" "$applications/org.privacylens.desktop.desktop"
installed=true
printf 'PrivacyLens добавлен в меню приложений. Файлы установлены в %s\n' "$stage"
