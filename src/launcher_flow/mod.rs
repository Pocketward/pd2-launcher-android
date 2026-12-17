//! Launcher decisions for the native hosts. The Android control channel sends
//! this projection with the observations it belongs to. The desktop host calls
//! the same functions in-process. Projecting a snapshot never starts work.

pub(crate) mod check;
pub(crate) mod download;
pub(crate) mod install;
pub(crate) mod keys;
pub(crate) mod landing;
pub(crate) mod navigation;
pub(crate) mod play;
pub(crate) mod source;

use crate::{
    InstallationStatus,
    presentation::{HostView, OperationPhase, UiSnapshot},
};
use serde::{Deserialize, Serialize};

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub(crate) struct LauncherFlow {
    pub(crate) check: CheckRoute,
    /// The four parts of the installation check and the next legal step.
    pub(crate) installation: check::InstallationCheck,
    pub(crate) screens: navigation::Screens,
    pub(crate) installed: landing::Installed,
    pub(crate) download: download::Download,
    pub(crate) install: install::Install,
    pub(crate) keys: keys::Keys,
    pub(crate) sources: source::Sources,
    pub(crate) play: play::Play,
}

impl LauncherFlow {
    pub(crate) fn project(snapshot: &UiSnapshot) -> Self {
        Self {
            check: CheckRoute::project(snapshot),
            installation: check::InstallationCheck::project(snapshot),
            screens: navigation::Screens::project(snapshot),
            installed: landing::Installed::project(snapshot),
            download: download::Download::project(snapshot),
            install: install::Install::project(snapshot),
            keys: keys::Keys::project(snapshot),
            sources: source::Sources::project(snapshot),
            play: play::Play::project(snapshot),
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum CheckRoute {
    Waiting,
    Continue,
    CheckAgain,
    Repair,
}

impl CheckRoute {
    pub(crate) fn project(snapshot: &UiSnapshot) -> Self {
        // Host findings arrive in several events. Never advance on the
        // placeholder host while its audit is still collecting findings.
        if snapshot
            .operation()
            .is_some_and(|op| op.phase() == OperationPhase::HostAudit && !op.status().is_terminal())
        {
            return Self::Waiting;
        }
        match snapshot.host() {
            HostView::Checking => Self::Waiting,
            HostView::Supported => Self::Continue,
            HostView::Unsupported if snapshot.game_folder_unavailable() => Self::Repair,
            HostView::Unsupported => Self::CheckAgain,
        }
    }
}

pub(crate) fn needs_base_game(snapshot: &UiSnapshot) -> bool {
    matches!(
        snapshot.installation(),
        InstallationStatus::NeedsBaseGame | InstallationStatus::NeedsExpansion
    )
}

#[cfg(test)]
mod tests;
