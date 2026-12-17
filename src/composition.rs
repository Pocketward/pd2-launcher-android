//! Process composition root.
//!
//! This is the only module that will construct concrete adapters and connect
//! them to launcher workflows.

use std::sync::Arc;

use crate::{
    InstallationStatus,
    control_channel::HostFacts,
    coordinator::ServiceRuntime,
    host_execution::{SystemHostExecution, SystemHostProbe},
    persistence::LauncherPaths,
    presentation::{
        DomainEvent, HostView, OperationPhase, OperationStatusView, OperationView, SequencedEvent,
        ServiceEndpoint, UiSnapshot,
    },
    startup_credentials::LaunchMode,
};

mod production;

use production::ProductionBackend;

/// Start the Launcher engine (`--engine`): the Android app drives it through
/// the Control channel on standard input instead of a window. Returns the
/// process exit status.
pub(crate) fn run_engine() -> u8 {
    crate::control_channel::run_engine(|host_facts, service| {
        // Logged so a run can be matched to its device.
        eprintln!("pd2-launcher: engine started on {}", host_facts.summary());
        start_android_service(service, host_facts.clone())
    })
}

/// The variable the Android app sets to `1` for every engine process it
/// starts; the desktop never sets it.
const ANDROID_APP: &str = "PD2_ANDROID_APP";

/// Whether `environment` is the Android app's engine environment
/// ([`ANDROID_APP`]). The app-only switches below put the process on the
/// Android host, so they refuse without it, before they touch anything.
fn android_app_environment(
    environment: impl IntoIterator<Item = (std::ffi::OsString, std::ffi::OsString)>,
) -> bool {
    environment
        .into_iter()
        .any(|(name, value)| name == ANDROID_APP && value == "1")
}

/// `--stop-wine` (the Android app only): `wineserver -k` for the Managed
/// prefix with the app's Wine, as the engine runs its guests. The app
/// runs it when it stops the game environment and after an engine exit, so
/// no Wine process outlives them. Returns the process exit status: 1
/// outside the Android app's environment.
pub(crate) fn stop_wine() -> u8 {
    stop_wine_in(std::env::vars_os().collect())
}

fn stop_wine_in(environment: Vec<(std::ffi::OsString, std::ffi::OsString)>) -> u8 {
    if !android_app_environment(environment.iter().cloned()) {
        eprintln!("pd2-launcher: --stop-wine refused: only the Android app runs it");
        return 1;
    }
    let Ok(paths) = LauncherPaths::discover() else {
        eprintln!("pd2-launcher: wineserver -k not run: no Launcher home");
        return 1;
    };
    crate::use_android_host(paths.home());
    let host = SystemHostExecution::new();
    match crate::process::stop_wine(&paths.managed_root(), &host) {
        Ok(()) => 0,
        Err(error) => {
            eprintln!("pd2-launcher: wineserver -k failed: {error:?}");
            1
        }
    }
}

/// `--remove-downloads` (the Android app only): the player removes the
/// installer downloads once the game works (`downloads::INSTALLER_DOWNLOADS`).
/// Exit status 0 when they are gone (or there were none), 2 while an
/// install, repair or the game holds the installation, 1 on a failure and
/// outside the Android app's environment.
pub(crate) fn remove_downloads() -> u8 {
    remove_downloads_in(std::env::vars_os())
}

fn remove_downloads_in(
    environment: impl IntoIterator<Item = (std::ffi::OsString, std::ffi::OsString)>,
) -> u8 {
    if !android_app_environment(environment) {
        eprintln!("pd2-launcher: --remove-downloads refused: only the Android app runs it");
        return 1;
    }
    let Ok(paths) = LauncherPaths::discover() else {
        eprintln!("pd2-launcher: downloads not removed: no Launcher home");
        return 1;
    };
    crate::use_android_host(paths.home());
    remove_downloads_at(&paths.managed_root())
}

fn remove_downloads_at(managed_root: &std::path::Path) -> u8 {
    use crate::safe_fs::Directory;
    let Ok(root) = Directory::open(managed_root) else {
        eprintln!("pd2-launcher: downloads not removed: no installation");
        return 1;
    };
    // The installation lease: a running job or game holds it.
    let lock = match root.open_file(std::path::Path::new(".pd2launcher.lock")) {
        Ok(lock) if std::fs::File::try_lock(&lock).is_ok() => lock,
        _ => {
            eprintln!("pd2-launcher: downloads not removed: the installation is in use");
            return 2;
        }
    };
    let result = crate::downloads::remove_installer_downloads(&root);
    let _ = std::fs::File::unlock(&lock);
    match result {
        Ok(removed) => {
            eprintln!("pd2-launcher: installer downloads removed ({removed})");
            0
        }
        Err(error) => {
            eprintln!("pd2-launcher: downloads not removed: {error}");
            1
        }
    }
}

/// Start the service on the Android host. The app supplies ARM64 Wine, so
/// the engine runs its guests directly.
fn start_android_service(service: ServiceEndpoint, facts: HostFacts) -> Box<dyn Send> {
    let paths = LauncherPaths::discover().ok();
    // Before the backend's first lookup.
    crate::use_android_host(paths.as_ref().and_then(|paths| paths.home()));
    let backend = ProductionBackend::new(
        SystemHostProbe::new(None).with_android_host(facts),
        SystemHostExecution::new(),
        LaunchMode::Engine,
        paths,
    );
    start_backend(service, backend)
}

/// Start the same durable setup and play workflows for the portable desktop.
/// The caller supplies its own data directory, and its runtime is selected
/// before constructing any adapter that uses it.
#[cfg(feature = "desktop-nsh")]
pub(crate) fn start_portable_service(
    service: ServiceEndpoint,
    data_root: &std::path::Path,
) -> Box<dyn Send> {
    start_portable_service_in_mode(service, data_root, LaunchMode::Interactive)
}

#[cfg(feature = "desktop-nsh")]
pub(crate) fn start_portable_unattended_service(
    service: ServiceEndpoint,
    data_root: &std::path::Path,
) -> Box<dyn Send> {
    start_portable_service_in_mode(service, data_root, LaunchMode::Unattended)
}

#[cfg(feature = "desktop-nsh")]
fn start_portable_service_in_mode(
    service: ServiceEndpoint,
    data_root: &std::path::Path,
    mode: LaunchMode,
) -> Box<dyn Send> {
    let Ok(paths) = LauncherPaths::from_portable_home(data_root) else {
        return portable_unavailable(&service.event_sender, data_root, "paths-unavailable");
    };
    let Some(runtime) = crate::managed_runtime::descriptor() else {
        return portable_unavailable(
            &service.event_sender,
            data_root,
            "managed-wine-feed-unavailable",
        );
    };
    if !crate::runtime::use_portable_runtime(runtime) {
        return portable_unavailable(
            &service.event_sender,
            data_root,
            "managed-wine-mode-conflict",
        );
    }
    let backend = ProductionBackend::new(
        SystemHostProbe::new(None),
        SystemHostExecution::new(),
        mode,
        Some(paths),
    );
    let failure_events = service.event_sender.clone();
    match ServiceRuntime::start(service, Arc::new(backend)) {
        Ok(runtime) => Box::new(runtime),
        Err(error) => portable_unavailable(&failure_events, data_root, error.code()),
    }
}

fn start_backend(service: ServiceEndpoint, backend: ProductionBackend) -> Box<dyn Send> {
    let failure_events = service.event_sender.clone();
    match ServiceRuntime::start(service, Arc::new(backend)) {
        Ok(runtime) => Box::new(runtime) as Box<dyn Send>,
        Err(error) => unavailable(&failure_events, error.code()),
    }
}

fn unavailable(
    events: &std::sync::mpsc::SyncSender<SequencedEvent>,
    code: &'static str,
) -> Box<dyn Send> {
    publish_unavailable(events, unavailable_snapshot(code))
}

#[cfg(feature = "desktop-nsh")]
fn portable_unavailable(
    events: &std::sync::mpsc::SyncSender<SequencedEvent>,
    data_root: &std::path::Path,
    code: &'static str,
) -> Box<dyn Send> {
    use crate::presentation::StartupReportView;

    let details = format!("The Launcher service could not start (code: {code}).");
    let report = crate::startup_failure::write_service_startup_failure(data_root, &details)
        .map_or(StartupReportView::Failed, StartupReportView::Saved);
    publish_unavailable(
        events,
        unavailable_snapshot(code).with_startup_report(report),
    )
}

fn unavailable_snapshot(code: &'static str) -> UiSnapshot {
    UiSnapshot::initial()
        .with_host(HostView::Unsupported)
        .with_installation(InstallationStatus::Indeterminate)
        .with_operation(Some(
            OperationView::read_only(
                OperationPhase::HostAudit,
                OperationStatusView::Failed,
                "Launcher service could not start",
            )
            .with_evidence(vec![code.to_owned()])
            .with_failure(code),
        ))
}

fn publish_unavailable(
    events: &std::sync::mpsc::SyncSender<SequencedEvent>,
    snapshot: UiSnapshot,
) -> Box<dyn Send> {
    let _ = events.try_send(SequencedEvent::new(
        1,
        DomainEvent::FullSnapshot(Box::new(snapshot)),
    ));
    Box::new(())
}

/// Evaluate the same build identity used by the host audit, without
/// constructing a window or any production service. This is intentionally narrow
/// and exists only for post-build verification.
#[doc(hidden)]
pub fn package_identity_probe() -> Option<&'static str> {
    production::portable_identity(production::launcher_artifact())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[cfg(feature = "desktop-nsh")]
    #[test]
    fn an_unavailable_portable_service_publishes_the_saved_startup_error() {
        use crate::presentation::{StartupReportView, UiReducer, service_failure};

        let fixture = tempfile::tempdir().unwrap();
        let (view, endpoint) = crate::presentation::service_bridge(UiSnapshot::initial());
        let code = "managed-wine-feed-unavailable";
        let _startup = portable_unavailable(&endpoint.event_sender, fixture.path(), code);
        drop(endpoint);
        let (initial, _, events) = view.into_parts();
        let mut reducer = UiReducer::new(initial);
        reducer.reduce(events.recv().unwrap());
        let snapshot = reducer.snapshot();
        assert_eq!(service_failure(snapshot), Some(code));
        let path = fixture.path().join("logs/startup-error.txt");
        assert_eq!(
            snapshot.startup_report(),
            Some(&StartupReportView::Saved(path.clone()))
        );
        assert!(std::fs::read_to_string(path).unwrap().contains(code));
    }

    fn app_environment() -> Vec<(std::ffi::OsString, std::ffi::OsString)> {
        vec![("PD2_ANDROID_APP".into(), "1".into())]
    }

    #[test]
    fn downloads_are_removed_only_while_the_installation_is_free() {
        let fixture = tempfile::tempdir().unwrap();
        let root = fixture.path();
        let tome = root.join("cache/artifacts/d2-payload/Installer Tome.mpq");
        std::fs::create_dir_all(tome.parent().unwrap()).unwrap();
        std::fs::write(&tome, b"x").unwrap();
        std::fs::write(root.join(".pd2launcher.lock"), b"").unwrap();
        // An install, repair or the game holds the lease: refused.
        let held = std::fs::File::open(root.join(".pd2launcher.lock")).unwrap();
        held.try_lock().unwrap();
        assert_eq!(remove_downloads_at(root), 2);
        assert!(tome.is_file());
        held.unlock().unwrap();
        assert_eq!(remove_downloads_at(root), 0);
        assert!(!root.join("cache/artifacts/d2-payload").exists());
        assert_eq!(remove_downloads_at(root), 0);
        // No lock file (no installation yet) is refused like a busy one.
        let bare = tempfile::tempdir().unwrap();
        assert_eq!(remove_downloads_at(bare.path()), 2);
    }

    #[test]
    fn the_android_app_switches_refuse_outside_its_environment() {
        // The desktop's environment, and one whose PD2_ANDROID_APP is not 1.
        let refused: [Vec<(std::ffi::OsString, std::ffi::OsString)>; 2] =
            [Vec::new(), vec![("PD2_ANDROID_APP".into(), "0".into())]];
        for environment in refused {
            assert!(!android_app_environment(environment.clone()));
            assert_eq!(stop_wine_in(environment.clone()), 1);
            assert_eq!(remove_downloads_in(environment), 1);
        }
        // Refused before anything else: the process never went onto the
        // Android host.
        assert!(!crate::android_host());
        assert!(android_app_environment(app_environment()));
    }
}
