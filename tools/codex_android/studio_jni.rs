// Android-only entry. The service owns the OS isolation and process lifetime.
// This boundary accepts only private anonymous pipes. Never parse Android args.
use super::*;
use std::fs::File;
use std::os::fd::FromRawFd;
use std::sync::atomic::{AtomicBool, Ordering};

static STARTED: AtomicBool = AtomicBool::new(false);

/// # Safety
/// Called once from Studio's non-exported isolated service, with four distinct
/// detached pipe fds. This process has no editor instance or other stdio users.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_dev_vklab_lab_CodexIsolation_start(
    _env: *mut std::ffi::c_void, _class: *mut std::ffi::c_void,
    input: i32, output: i32, request: i32, response: i32,
) -> i32 {
    let fds = [input, output, request, response];
    if STARTED.swap(true, Ordering::AcqRel)
        || fds.iter().enumerate().any(|(i, fd)| *fd <= 2 || fds[..i].contains(fd)) {
        return 1;
    }
    // Use the official stdio listener. The process is discarded on any error.
    unsafe {
        if libc::dup2(input, 0) != 0 || libc::dup2(output, 1) != 1 {
            return 2;
        }
        libc::close(input);
        libc::close(output);
        if !codex_http_client::studio_pipe::install(
            File::from_raw_fd(request), File::from_raw_fd(response),
        ) {
            return 3;
        }
    }
    std::thread::Builder::new().name("studio-codex".to_owned())
        .stack_size(16 << 20).spawn(run).ok().and_then(|t| t.join().ok()).unwrap_or(4)
}

fn run() -> i32 {
    let Ok(runtime) = tokio::runtime::Builder::new_multi_thread()
        .worker_threads(2).thread_stack_size(16 << 20).enable_all().build()
    else { return 5; };
    let config = [
        "model_provider=\"studio\"",
        "model_providers.studio.name=\"Studio\"",
        "model_providers.studio.base_url=\"https://vicofun.invalid/v1\"",
        "model_providers.studio.wire_api=\"responses\"",
        "model_providers.studio.request_max_retries=0",
        "model_providers.studio.stream_max_retries=0",
        "model_providers.studio.supports_websockets=false",
        "model_providers.studio.requires_openai_auth=false",
        "analytics.enabled=false", "feedback.enabled=false", "check_for_update_on_startup=false",
        "features.plugins=false", "features.apps=false", "features.shell_tool=false",
        "features.multi_agent=false", "features.code_mode=false", "features.js_repl=false",
        "features.hooks=false", "features.plugin_hooks=false", "features.remote_plugin=false",
        "features.statsig_gates=false", "features.analytics_plan_history=false",
        "features.mcp_refresh_reason_telemetry=false", "features.remote_models=false",
        "features.remote_control=false", "web_search=\"disabled\"",
        "history.persistence=\"none\"", "sandbox_mode=\"read-only\"",
        "cli_auth_credentials_store=\"ephemeral\"",
        "mcp_oauth_credentials_store=\"disabled\"",
    ];
    let result = runtime.block_on(run_main_with_transport_options(
        Arg0DispatchPaths {
            // The API requires an absolute path. The APK includes no executable.
            codex_self_exe: Some("/system/vicofun-no-exec".into()),
            ..Default::default()
        },
        CliConfigOverrides { raw_overrides: config.iter().map(|s| s.to_string()).collect() },
        LoaderOverrides {
            ignore_user_config: true, ignore_project_config: true,
            ignore_user_and_project_exec_policy_rules: true,
            use_memories: Some(false),
            ..Default::default()
        },
        true, false, AppServerTransport::Stdio, SessionSource::VSCode,
        WebsocketAuthSettings::default(),
        AppServerRuntimeOptions {
            install_shutdown_signal_handler: false,
            plugin_startup_tasks: PluginStartupTasks::Skip,
            remote_control_startup_mode: RemoteControlStartupMode::DisabledEphemeral,
            ..Default::default()
        },
    ));
    runtime.shutdown_background();
    match result {
        Ok(AppServerExit::Graceful) => 0,
        Ok(AppServerExit::Forced) => 6,
        Err(e) => match e.kind() {
            ErrorKind::InvalidInput => 7,
            ErrorKind::PermissionDenied => 8,
            ErrorKind::NotFound => 9,
            _ => 10,
        },
    }
}
