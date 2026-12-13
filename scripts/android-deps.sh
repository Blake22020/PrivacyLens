#!/usr/bin/env bash
# Sourced by build-android.sh. Only the build host downloads dependencies.
deps="$root/artifacts/android-deps"
mkdir -p "$deps"
fetch_android_library() {
    local target="$deps/$1" path=$2 sha=$3
    if ! echo "$sha  $target" | sha256sum --check --status 2>/dev/null; then
        curl --fail --location --retry 3 "https://repo.maven.apache.org/maven2/$path" -o "$work/$1"
        echo "$sha  $work/$1" | sha256sum --check
        mv "$work/$1" "$target"
    fi
}
fetch_android_library ort.aar com/microsoft/onnxruntime/onnxruntime-android/1.22.0/onnxruntime-android-1.22.0.aar 04a4617a9c797cf49225595e45b5546081cb34c86ac817581141577d3b7dbfe2
fetch_android_library zxing.jar com/google/zxing/core/3.5.3/core-3.5.3.jar 8d8064c1636fdaef7189dd9055c7d59950a8940a12f2293956446ec3c109fd82
unzip -q "$deps/ort.aar" classes.jar 'jni/*/*.so' -d "$work"
mv "$work/jni" "$work/lib"

cd "$root"
python_bin=${PYTHON:-python3}
if [[ -x .venv/bin/python && -z ${PYTHON:-} ]]; then python_bin=.venv/bin/python; fi
if [[ ! -s models/yunet.onnx || ! -s models/android/alphabet.json || ! -s models/android/rec.onnx || ! -s models/android/det.onnx ]]; then
    "$python_bin" scripts/models.py
    "$python_bin" scripts/android-models.py
fi
# Never bundle the user's own working dataset.
if [[ ! -s "$deps/corpus/manifest.json" ]]; then
    "$python_bin" -m engine.bench --generate-only --dataset "$deps/corpus"
fi
mkdir "$work/assets/bench"
cp "$deps"/corpus/{manifest.json,sample-???.png} "$work/assets/bench/"
cp config/risk.json models/yunet.onnx models/android/{rec.onnx,det.onnx,alphabet.json} \
    docs/licenses/{Android,ONNXRuntime-MIT,ONNXRuntime-Notices,PaddleOCR-Apache-2.0,YuNet-MIT}.txt "$work/assets/"
