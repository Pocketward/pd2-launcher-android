use serde::{Deserialize, Serialize};

use crate::{
    InstallationStatus,
    presentation::{ActiveJobView, HostView, OperationPhase, UiSnapshot},
};

/// What the engine can offer after auditing the game and its environment.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum Installed {
    Waiting,
    Play,
    CheckFiles,
    Repair,
    RestoreRuntime,
}

impl Installed {
    pub(crate) fn project(snapshot: &UiSnapshot) -> Self {
        Self::project_for_host(snapshot, !crate::android_host())
    }

    pub(crate) fn recovery_active(snapshot: &UiSnapshot) -> bool {
        snapshot.unresolved_journal()
            || snapshot.active_job() == Some(ActiveJobView::Reset)
            || snapshot
                .operation()
                .is_some_and(|op| op.phase() == OperationPhase::Reset && !op.status().is_terminal())
    }

    fn project_for_host(snapshot: &UiSnapshot, can_restore_runtime: bool) -> Self {
        let host = snapshot.host();
        let phase = snapshot
            .operation()
            .filter(|operation| !operation.status().is_terminal())
            .map(|operation| operation.phase());
        if host == HostView::Checking || phase == Some(OperationPhase::HostAudit) {
            return Self::Waiting;
        }
        if Self::recovery_active(snapshot)
            || host != HostView::Supported
            || snapshot.game_folder_unavailable()
            || snapshot.location_unavailable()
        {
            return Self::Repair;
        }
        match snapshot.installation() {
            InstallationStatus::Ready => Self::Play,
            InstallationStatus::NeedsClient if snapshot.environment_ready() => Self::CheckFiles,
            InstallationStatus::NeedsRuntime if can_restore_runtime => Self::RestoreRuntime,
            _ => Self::Repair,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::presentation::{GameFolderView, OperationStatusView, OperationView};

    fn audited(status: InstallationStatus) -> UiSnapshot {
        UiSnapshot::initial()
            .with_host(HostView::Supported)
            .with_operation(None)
            .with_installation(status)
    }

    #[test]
    fn installed_waits_for_the_host_and_installation_evidence() {
        let opening = UiSnapshot::initial();
        for snapshot in [
            opening.clone(),
            opening.clone().with_host(HostView::Supported),
            opening
                .with_host(HostView::Supported)
                .with_installation(InstallationStatus::Ready),
        ] {
            assert_eq!(
                Installed::project_for_host(&snapshot, false),
                Installed::Waiting
            );
        }
        assert_eq!(
            Installed::project_for_host(&audited(InstallationStatus::Ready), false),
            Installed::Play
        );
    }

    #[test]
    fn installed_repairs_when_start_over_runs_or_the_audit_reports_damage() {
        let ready = audited(InstallationStatus::Ready);
        let cases = [
            ready.clone().with_active_job(Some(ActiveJobView::Reset)),
            ready.clone().with_operation(Some(OperationView::mutating(
                OperationPhase::Reset,
                OperationStatusView::Running,
                "Starting over",
            ))),
            audited(InstallationStatus::RepairRequired),
            audited(InstallationStatus::NeedsBaseGame),
            audited(InstallationStatus::Indeterminate),
            ready.with_host(HostView::Unsupported),
        ];
        for snapshot in cases {
            assert_eq!(
                Installed::project_for_host(&snapshot, false),
                Installed::Repair
            );
        }
    }

    #[test]
    fn installed_checks_client_files_only_with_a_working_environment_and_folder() {
        let client = audited(InstallationStatus::NeedsClient);
        assert_eq!(
            Installed::project_for_host(&client, false),
            Installed::Repair
        );

        let client = client.with_environment_ready(true);
        assert_eq!(
            Installed::project_for_host(&client, false),
            Installed::CheckFiles
        );
        let checking = client
            .clone()
            .with_active_job(Some(ActiveJobView::InstallProjectDiablo));
        assert_eq!(
            Installed::project_for_host(&checking, false),
            Installed::CheckFiles
        );

        let unsafe_cases = [
            client.clone().with_journal(true),
            client.with_game_folder(Some(GameFolderView {
                path: "/games/Diablo II".into(),
                available: false,
            })),
        ];
        for snapshot in unsafe_cases {
            assert_eq!(
                Installed::project_for_host(&snapshot, false),
                Installed::Repair
            );
        }
    }

    #[test]
    fn only_a_host_that_supports_in_place_runtime_recovery_can_restore_it() {
        let runtime = audited(InstallationStatus::NeedsRuntime);
        assert_eq!(
            Installed::project_for_host(&runtime, false),
            Installed::Repair
        );
        assert_eq!(
            Installed::project_for_host(&runtime, true),
            Installed::RestoreRuntime
        );
    }
}
