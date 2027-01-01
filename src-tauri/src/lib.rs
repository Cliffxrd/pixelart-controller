use std::fs::OpenOptions;
use std::path::PathBuf;
use std::process::{Child, Command, Stdio};
use std::sync::Mutex;
use tauri::{AppHandle, Manager, RunEvent, Runtime};

#[cfg(windows)]
use std::os::windows::process::CommandExt;

/// Windows creation flag to prevent flashing a console window for backend.exe
#[cfg(windows)]
const CREATE_NO_WINDOW: u32 = 0x0800_0000;

/// Backend process wrapper for lifecycle management
struct BackendProcess(Mutex<Option<Child>>);

/// Locate the bundled backend executable inside the Tauri resource directory
fn resolve_backend_path<R: Runtime>(app: &AppHandle<R>) -> Result<PathBuf, String> {
    let resource_dir = app
        .path()
        .resource_dir()
        .map_err(|e| format!("Failed to get resource directory: {}", e))?;

    let candidates = if cfg!(windows) {
        vec![
            resource_dir.join("resources").join("backend.exe"),
            resource_dir.join("backend.exe"),
        ]
    } else {
        vec![
            resource_dir.join("resources").join("backend"),
            resource_dir.join("backend"),
        ]
    };

    for path in &candidates {
        if path.exists() {
            return Ok(path.clone());
        }
    }

    Err(format!(
        "Backend executable not found. Checked: {}",
        candidates
            .iter()
            .map(|p| p.display().to_string())
            .collect::<Vec<_>>()
            .join(", ")
    ))
}

/// Resolve the backend log file path
fn backend_log_path<R: Runtime>(app: &AppHandle<R>) -> PathBuf {
    let dir = app
        .path()
        .app_log_dir()
        .unwrap_or_else(|_| std::env::temp_dir());
    let _ = std::fs::create_dir_all(&dir);
    dir.join("pixelart-backend.log")
}

/// Start the Python backend executable from the resources directory
fn start_backend<R: Runtime>(app: &AppHandle<R>) -> Result<(Child, PathBuf), String> {
    let backend_path = resolve_backend_path(app)?;
    let log_path = backend_log_path(app);

    println!(
        "Starting backend from: {} (log: {})",
        backend_path.display(),
        log_path.display()
    );

    let mut cmd = Command::new(&backend_path);
    cmd.env("PIXELART_OFFLINE_ONLY", "1");

    if let Ok(log_file) = OpenOptions::new().create(true).append(true).open(&log_path) {
        if let Ok(err_file) = log_file.try_clone() {
            cmd.stdout(Stdio::from(log_file));
            cmd.stderr(Stdio::from(err_file));
        }
    }

    #[cfg(windows)]
    cmd.creation_flags(CREATE_NO_WINDOW);

    let child = cmd
        .spawn()
        .map_err(|e| format!("Failed to spawn backend process: {}", e))?;

    println!("Backend process started with PID: {:?}", child.id());
    Ok((child, log_path))
}

/// Wait for the backend to become ready, detecting early crashes immediately
fn wait_for_backend(backend_process: &BackendProcess, log_path: &PathBuf) -> Result<(), String> {
    let backend_url = "http://127.0.0.1:8000/";
    let max_retries = 80; // 40 seconds total for cold PyInstaller startup on Windows
    let retry_delay = std::time::Duration::from_millis(500);

    println!("Waiting for backend to be ready at {}", backend_url);

    for attempt in 1..=max_retries {
        // Check whether the child process exited prematurely
        if let Ok(mut guard) = backend_process.0.lock() {
            if let Some(child) = guard.as_mut() {
                match child.try_wait() {
                    Ok(Some(status)) => {
                        return Err(format!(
                            "Backend exited early with status {}. See log at: {}",
                            status,
                            log_path.display()
                        ));
                    }
                    Ok(None) => {}
                    Err(e) => {
                        eprintln!("Failed to check backend status: {}", e);
                    }
                }
            }
        }

        match ureq::get(backend_url).call() {
            Ok(_) => {
                println!("Backend is ready!");
                return Ok(());
            }
            Err(e) => {
                if attempt == max_retries {
                    return Err(format!(
                        "Backend failed to start after {} attempts: {}. See log at: {}",
                        max_retries,
                        e,
                        log_path.display()
                    ));
                }
                std::thread::sleep(retry_delay);
            }
        }
    }

    Err(format!(
        "Backend startup timeout. See log at: {}",
        log_path.display()
    ))
}

/// Cleanup the backend process on app shutdown
fn cleanup_backend(backend_process: &BackendProcess) {
    if let Ok(mut child_opt) = backend_process.0.lock() {
        if let Some(mut child) = child_opt.take() {
            println!("Stopping backend process...");
            match child.kill() {
                Ok(_) => {
                    let _ = child.wait();
                    println!("Backend process terminated");
                }
                Err(e) => eprintln!("Failed to kill backend process: {}", e),
            }
        }
    }
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    let app = tauri::Builder::default()
        .plugin(tauri_plugin_opener::init())
        .setup(|app| {
            let (child, log_path) = start_backend(&app.handle())?;
            app.manage(BackendProcess(Mutex::new(Some(child))));

            let state = app.state::<BackendProcess>();
            wait_for_backend(&state, &log_path)?;
            Ok(())
        })
        .on_window_event(|window, event| {
            if let tauri::WindowEvent::Destroyed = event {
                let backend_process = window.state::<BackendProcess>();
                cleanup_backend(&backend_process);
            }
        })
        .build(tauri::generate_context!())
        .expect("error while building tauri application");

    app.run(|app_handle, event| {
        if matches!(event, RunEvent::Exit) {
            let backend_process = app_handle.state::<BackendProcess>();
            cleanup_backend(&backend_process);
        }
    });
}
