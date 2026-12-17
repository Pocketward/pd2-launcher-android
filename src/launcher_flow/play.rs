//! Engine decisions for the check and update that can precede Play.

use serde::{Deserialize, Serialize};

use crate::{
    InstallationStatus, UpdateStatus,
    persistence::{DEFAULT_GAME_PROGRAM, DEFAULT_LAUNCHER_PROGRAM},
    presentation::{ActiveJobView, GameView, HostView, OperationStatusView, UiSnapshot},
};

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub(crate) struct Play {
    pub(crate) check_before_play: bool,
    pub(crate) auditing: bool,
    pub(crate) offer_still_available: bool,
    pub(crate) check: Check,
    pub(crate) update: Update,
}

impl Play {
    pub(crate) fn project(snapshot: &UiSnapshot) -> Self {
        let settings = snapshot.settings();
        let check_before_play = settings.update_checks()
            && settings.game_program() == DEFAULT_GAME_PROGRAM
            && settings.launcher_program() == DEFAULT_LAUNCHER_PROGRAM;
        let auditing = super::CheckRoute::project(snapshot) == super::CheckRoute::Waiting;
        let ready = snapshot.host() == HostView::Supported
            && snapshot.installation() == InstallationStatus::Ready
            && !snapshot.unresolved_journal();
        let check = if auditing {
            Check::default()
        } else if !ready {
            Check {
                after_audit: CheckOutcome::Drop,
                after_answer: CheckOutcome::Drop,
                ..Check::default()
            }
        } else {
            match snapshot.update() {
                UpdateStatus::Available => Check {
                    unobserved: CheckOutcome::OfferUpdate,
                    ..Check::default()
                },
                UpdateStatus::Unknown if !check_before_play => Check {
                    after_audit: CheckOutcome::Play,
                    ..Check::default()
                },
                UpdateStatus::UpToDate => Check {
                    after_answer: CheckOutcome::Play,
                    ..Check::default()
                },
                UpdateStatus::CheckFailed => Check {
                    after_answer: CheckOutcome::PlayAfterFailedCheck,
                    ..Check::default()
                },
                _ => Check::default(),
            }
        };
        let update_operation = snapshot
            .operation()
            .filter(|op| op.job() == Some(ActiveJobView::Update));
        let update = if snapshot.active_job() == Some(ActiveJobView::Update)
            || update_operation.is_some_and(|op| !op.status().is_terminal())
        {
            Update::Running
        } else {
            match update_operation.map(|op| op.status()) {
                None => Update::Waiting,
                Some(OperationStatusView::Succeeded) if ready => Update::Succeeded,
                Some(_) => Update::Stopped,
            }
        };
        Self {
            check_before_play,
            auditing,
            offer_still_available: ready
                && matches!(
                    snapshot.update(),
                    UpdateStatus::Available | UpdateStatus::Checking
                )
                && snapshot.active_job().is_none()
                && snapshot.game() == GameView::Idle,
            check,
            update,
        }
    }
}

/// Check outcomes by the evidence the host has observed since sending Check again.
#[derive(Clone, Copy, Debug, Default, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub(crate) struct Check {
    pub(crate) unobserved: CheckOutcome,
    pub(crate) after_audit: CheckOutcome,
    pub(crate) after_answer: CheckOutcome,
}

impl Check {
    #[cfg(any(feature = "desktop-nsh", test))]
    pub(crate) fn resolve(self, audit_seen: bool, answered: bool) -> CheckOutcome {
        if answered && self.after_answer != CheckOutcome::Wait {
            self.after_answer
        } else if audit_seen && self.after_audit != CheckOutcome::Wait {
            self.after_audit
        } else {
            self.unobserved
        }
    }
}

#[derive(Clone, Copy, Debug, Default, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum CheckOutcome {
    #[default]
    Wait,
    OfferUpdate,
    Play,
    PlayAfterFailedCheck,
    Drop,
}

/// The update in this snapshot. A host must establish freshness against its command before acting.
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum Update {
    Waiting,
    Running,
    Succeeded,
    Stopped,
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::presentation::{LaunchSettingsView, OperationPhase, OperationView};

    fn ready(update: UpdateStatus) -> UiSnapshot {
        UiSnapshot::initial()
            .with_host(HostView::Supported)
            .with_installation(InstallationStatus::Ready)
            .with_operation(None)
            .with_update(update)
    }

    #[test]
    fn check_outcomes_follow_the_audit_and_the_answer() {
        let up_to_date = ready(UpdateStatus::UpToDate);
        let play = Play::project(&up_to_date);
        assert!(play.check_before_play);
        assert_eq!(play.check.resolve(false, false), CheckOutcome::Wait);
        assert_eq!(play.check.resolve(true, false), CheckOutcome::Wait);
        assert_eq!(play.check.resolve(true, true), CheckOutcome::Play);

        let failed = Play::project(&ready(UpdateStatus::CheckFailed));
        assert_eq!(
            failed.check.resolve(false, true),
            CheckOutcome::PlayAfterFailedCheck
        );
        let found = ready(UpdateStatus::Available);
        let play = Play::project(&found);
        assert_eq!(play.check.resolve(false, false), CheckOutcome::OfferUpdate);
        assert!(play.offer_still_available);
        let auditing = found.clone().with_operation(Some(OperationView::read_only(
            OperationPhase::HostAudit,
            OperationStatusView::Running,
            "Checking the device",
        )));
        assert_eq!(
            Play::project(&auditing).check.resolve(true, true),
            CheckOutcome::Wait
        );
        let unready = found.with_installation(InstallationStatus::NeedsClient);
        assert_eq!(
            Play::project(&unready).check.resolve(true, true),
            CheckOutcome::Drop
        );

        let off = ready(UpdateStatus::Unknown)
            .with_settings(LaunchSettingsView::default().with_update_checks(false));
        let play = Play::project(&off);
        assert!(!play.check_before_play);
        assert_eq!(play.check.resolve(false, false), CheckOutcome::Wait);
        assert_eq!(play.check.resolve(true, false), CheckOutcome::Play);
    }

    #[test]
    fn custom_game_or_launcher_skips_the_pd2_update_check() {
        for settings in [
            LaunchSettingsView::default().with_game_program("Other/Game.exe".to_owned()),
            LaunchSettingsView::default().with_launcher_program("Other/Launcher.exe".to_owned()),
        ] {
            assert!(
                !Play::project(&ready(UpdateStatus::Unknown).with_settings(settings))
                    .check_before_play
            );
        }
    }

    #[test]
    fn only_the_successful_update_of_a_ready_installation_can_continue_play() {
        let ready = ready(UpdateStatus::Available);
        let operation = |status, job| {
            OperationView::mutating(OperationPhase::ClientDownload, status, "Update").with_job(job)
        };
        let terminal = ready.clone().with_operation(Some(operation(
            OperationStatusView::Succeeded,
            ActiveJobView::Update,
        )));
        assert_eq!(Play::project(&terminal).update, Update::Succeeded);
        let needs_client = terminal.with_installation(InstallationStatus::NeedsClient);
        assert_eq!(Play::project(&needs_client).update, Update::Stopped);
        let verifying = ready.clone().with_operation(Some(operation(
            OperationStatusView::Verifying,
            ActiveJobView::Update,
        )));
        assert_eq!(Play::project(&verifying).update, Update::Running);
        let failed = ready.clone().with_operation(Some(operation(
            OperationStatusView::Failed,
            ActiveJobView::Update,
        )));
        assert_eq!(Play::project(&failed).update, Update::Stopped);
        let checking_files = ready.with_operation(Some(operation(
            OperationStatusView::Succeeded,
            ActiveJobView::InstallProjectDiablo,
        )));
        assert_eq!(Play::project(&checking_files).update, Update::Waiting);
    }
}
