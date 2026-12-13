#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use serde_json::{json, Value};
use std::io::{BufRead, BufReader, Write};
use std::path::PathBuf;
use std::process::{Child, ChildStdout, Command, Stdio};
use std::sync::{Arc, Mutex};
use tauri::{Emitter, Manager};

struct Engine {
    child: Child,
    output: BufReader<ChildStdout>,
}

impl Engine {
    fn new(root: PathBuf, data: PathBuf) -> Result<Self, String> {
        let venv = if cfg!(windows) {
            ".venv/Scripts/python.exe"
        } else {
            ".venv/bin/python"
        };
        let python = std::env::var_os("PRIVACYLENS_PYTHON")
            .map(PathBuf::from)
            .unwrap_or_else(|| {
                cfg!(windows)
                    .then(|| root.join("python/python.exe"))
                    .into_iter()
                    .chain([root.join(venv), data.join(venv)])
                    .find(|path| path.is_file())
                    .unwrap_or_else(|| {
                        PathBuf::from(if cfg!(windows) { "python" } else { "python3" })
                    })
            });
        let mut command = Command::new(python);
        command
            .args(["-X", "utf8", "-u", "-m", "engine.service"])
            .current_dir(root)
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::inherit());
        #[cfg(windows)]
        {
            use std::os::windows::process::CommandExt;
            command.creation_flags(0x08000000);
        }
        let mut child = command.spawn().map_err(|e| format!("Запуск Python: {e}"))?;
        let output = BufReader::new(child.stdout.take().ok_or("Нет канала ответа Python")?);
        Ok(Self { child, output })
    }

    fn call(
        &mut self,
        action: String,
        args: Value,
        window: &tauri::WebviewWindow,
    ) -> Result<Value, String> {
        let input = self
            .child
            .stdin
            .as_mut()
            .ok_or("Нет канала команд Python")?;
        writeln!(input, "{}", json!({"action":action,"args":args})).map_err(|e| e.to_string())?;
        let mut line = String::new();
        loop {
            line.clear();
            if self
                .output
                .read_line(&mut line)
                .map_err(|e| e.to_string())?
                == 0
            {
                return Err(
                    "Ядро Python завершилось. Проверьте окружение и перезапустите приложение."
                        .into(),
                );
            }
            if let Some(payload) = line.strip_prefix("PRIVACYLENS:") {
                let response: Value = serde_json::from_str(payload).map_err(|e| e.to_string())?;
                return match response.get("error").and_then(Value::as_str) {
                    Some(error) => Err(error.to_owned()),
                    None => Ok(response["ok"].clone()),
                };
            }
            if let Some(payload) = line.strip_prefix("PRIVACYLENS_PROGRESS:") {
                if let Ok(progress) = serde_json::from_str::<Value>(payload) {
                    let _ = window.emit("benchmark-progress", progress);
                }
            }
        }
    }
}

impl Drop for Engine {
    fn drop(&mut self) {
        drop(self.child.stdin.take());
        let _ = self.child.wait();
    }
}

struct State {
    root: PathBuf,
    data: PathBuf,
    engine: Arc<Mutex<Option<Engine>>>,
}

#[tauri::command]
async fn engine(
    action: String,
    args: Value,
    window: tauri::WebviewWindow,
    state: tauri::State<'_, State>,
) -> Result<Value, String> {
    let mutex = Arc::clone(&state.engine);
    let root = state.root.clone();
    let data = state.data.clone();
    tauri::async_runtime::spawn_blocking(move || {
        let mut guard = mutex.lock().map_err(|e| e.to_string())?;
        if guard.is_none() {
            *guard = Some(Engine::new(root, data)?);
        }
        guard
            .as_mut()
            .ok_or("Ядро недоступно")?
            .call(action, args, &window)
    })
    .await
    .map_err(|e| e.to_string())?
}

fn main() {
    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .setup(|app| {
            let resource = app.path().resource_dir()?;
            let source = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("..");
            let adjacent = std::env::current_exe()?
                .parent()
                .map(|path| path.to_path_buf());
            let root = std::iter::once(resource)
                .chain(adjacent)
                .find(|path| path.join("engine/service.py").is_file())
                .unwrap_or(source);
            app.manage(State {
                root,
                data: app.path().app_local_data_dir()?,
                engine: Arc::new(Mutex::new(None)),
            });
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![engine])
        .run(tauri::generate_context!())
        .expect("Ошибка запуска PrivacyLens");
}
