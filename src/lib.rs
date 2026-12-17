//! PD2 Launcher modular-monolith interface.

#![forbid(unsafe_code)]
// The Android engine exposes a subset of the operations available to the
// desktop controller.
#![cfg_attr(not(feature = "desktop-nsh"), allow(dead_code))]

mod activity;
#[cfg(feature = "desktop-nsh")]
#[path = "desktop/app_menu.rs"]
mod app_menu;
pub mod audit;
mod automation;
mod blizzard;
mod box64;
mod composition;
mod control_channel;
mod coordinator;
#[cfg(feature = "desktop-nsh")]
#[path = "desktop/desktop_cli.rs"]
mod desktop_cli;
#[cfg(feature = "desktop-nsh")]
#[path = "desktop/desktop_controller/mod.rs"]
pub mod desktop_controller;
#[cfg(feature = "desktop-nsh")]
#[path = "desktop/desktop_play_stats.rs"]
mod desktop_play_stats;
mod dev_build;
mod diagnostics;
mod display_preferences;
mod domain;
mod downloads;
mod game_file_check;
mod game_folder;
mod game_language;
mod in_place_drive;
mod install;
#[cfg(feature = "desktop-nsh")]
#[path = "desktop/installer_cleanup.rs"]
mod installer_cleanup;
mod launcher_flow;
#[cfg(feature = "desktop-nsh")]
#[path = "desktop/launcher_update/mod.rs"]
pub mod launcher_update;
mod location;
#[cfg(feature = "desktop-nsh")]
#[path = "desktop/loot_filters/mod.rs"]
mod loot_filters;
#[cfg(feature = "desktop-nsh")]
#[path = "desktop/managed_runtime.rs"]
mod managed_runtime;
mod manifest;
mod network;
mod operation;
mod orphaned_wine;
mod persistence;
mod phone_fonts;
mod presentation;
mod process;
mod product;
#[cfg(feature = "desktop-nsh")]
pub use product::set_desktop_version;
mod redact;
#[cfg(test)]
mod release_verification;
mod relocation;
mod report;
mod runtime;
mod safe_fs;
mod save_keeper;
#[cfg(feature = "desktop-nsh")]
#[path = "desktop/save_sync/mod.rs"]
mod save_sync;
mod session_preferences;
mod sources;
mod stage_marker;
mod startup_credentials;
#[cfg(feature = "desktop-nsh")]
#[path = "desktop/startup_failure.rs"]
mod startup_failure;
mod transaction;
mod update;
mod wine_environment;

pub mod host_execution;

/// Set once by the Launcher engine on the Android host, before its first
/// lookup; never on the desktop.
static ANDROID_HOST: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// The Launcher engine runs on the Android host: [`safe_fs`] avoids
/// `openat2` and opens `home`'s ancestors search-only, Wine's guests also
/// keep the Android values and load the XInput bridge, and a missing D2GL
/// configuration is written before the first Glide launch (an existing one
/// is made full screen with the cursor unlocked), and the DLLs it names are
/// set to PD2's own before D2GL can start.
pub(crate) fn use_android_host(home: Option<&std::path::Path>) {
    safe_fs::use_android_host(home);
    ANDROID_HOST.store(true, std::sync::atomic::Ordering::Relaxed);
}

/// Whether the Launcher engine runs on the Android host.
pub(crate) fn android_host() -> bool {
    ANDROID_HOST.load(std::sync::atomic::Ordering::Relaxed)
}

pub use domain::{
    InstallationStatus, InterruptedStage, InvalidRelativeGamePath, LaunchPreflight,
    RelativeGamePath, UpdateStatus,
};

pub use automation::ArgumentError;
pub use composition::package_identity_probe;
#[cfg(feature = "desktop-nsh")]
pub use desktop_cli::run_desktop_cli;
#[cfg(feature = "desktop-nsh")]
pub use startup_failure::report_startup_failure;

/// Exit status of the standalone engine command most recently run.
pub fn exit_status() -> u8 {
    automation::unattended_exit_status()
}

/// Entry point for the standalone engine shipped in the Android app. The
/// portable desktop executable links this crate and opens its NSH host.
pub fn run_with_arguments(
    arguments: impl IntoIterator<Item = std::ffi::OsString>,
) -> Result<(), ArgumentError> {
    match automation::parse_arguments(arguments)? {
        automation::ArgumentMode::Help => println!("{}", automation::USAGE),
        automation::ArgumentMode::Interactive
        | automation::ArgumentMode::SaveReport
        | automation::ArgumentMode::Unattended(_) => return Err(automation::WINDOW_UNAVAILABLE),
        // No desktop: a failure goes to standard error and the Control
        // channel, never to a dialog.
        automation::ArgumentMode::Engine => {
            automation::set_unattended_exit_status(composition::run_engine());
        }
        automation::ArgumentMode::StopWine => {
            automation::set_unattended_exit_status(composition::stop_wine());
        }
        automation::ArgumentMode::RemoveDownloads => {
            automation::set_unattended_exit_status(composition::remove_downloads());
        }
    }
    Ok(())
}
