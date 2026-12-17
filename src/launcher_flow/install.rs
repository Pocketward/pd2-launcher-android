use serde::{Deserialize, Serialize};

use crate::{
    InstallationStatus,
    presentation::{
        ActiveJobView, AuthorizationView, OperationStatusView, SetupStep, UiSnapshot, standing_step,
    },
};

use super::download::Download;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum Page {
    Keys,
    Progress,
    Repair,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum StartAction {
    ProjectDiablo,
    Import,
    HeldKeys,
    KeyPage,
    DownloadAgain,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum InstallJob {
    InstallBaseGame,
    InstallProjectDiablo,
}

#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) struct Install {
    pub(crate) page: Option<Page>,
    pub(crate) page_for_import: Option<Page>,
    pub(crate) start: StartAction,
    pub(crate) start_with_held_keys: StartAction,
    pub(crate) start_for_import: StartAction,
    pub(crate) start_without_connection: StartAction,
    pub(crate) import_can_start: bool,
    pub(crate) active_install_job: Option<InstallJob>,
    pub(crate) settled: bool,
    pub(crate) continues_base_game_to_pd2: bool,
}

impl Install {
    pub(crate) fn project(snapshot: &UiSnapshot) -> Self {
        use ActiveJobView as Job;
        use InstallationStatus as Status;
        use OperationStatusView as Operation;

        let job = snapshot.active_job();
        let active_install_job = match job {
            Some(Job::InstallBaseGame) => Some(InstallJob::InstallBaseGame),
            Some(Job::InstallProjectDiablo) => Some(InstallJob::InstallProjectDiablo),
            _ => None,
        };
        let authorized = snapshot.authorization() == AuthorizationView::Authorized;
        let install_owns = |job| {
            matches!(job, Some(Job::InstallBaseGame | Job::InstallProjectDiablo))
                || (job == Some(Job::Download) && authorized)
        };
        let step = standing_step(snapshot);
        let installation = snapshot.installation();
        let audited = super::CheckRoute::project(snapshot) != super::CheckRoute::Waiting;
        let idle = job.is_none();
        let settled = idle
            && snapshot
                .operation()
                .is_none_or(|operation| operation.status().is_terminal());

        let page = if install_owns(job) {
            Some(Page::Progress)
        } else if matches!(installation, Status::StageInterrupted(_))
            || (idle
                && audited
                && matches!(installation, Status::RepairRequired | Status::Indeterminate))
        {
            Some(Page::Repair)
        } else {
            match step {
                SetupStep::InstallD2 => Some(Page::Keys),
                SetupStep::InstallPd2 => Some(Page::Progress),
                _ => None,
            }
        };
        let importing_blocks_pd2 = step == SetupStep::InstallPd2 && idle && audited;
        let page_for_import = if importing_blocks_pd2 {
            Some(Page::Repair)
        } else {
            page
        };

        let operation = snapshot
            .operation()
            .filter(|operation| install_owns(operation.job()));
        let operation_status = operation.map(|operation| operation.status());
        let waiting = !audited;
        let running = operation_status.is_some_and(|status| !status.is_terminal());
        let done = installation == Status::Ready;
        let cancelled =
            operation_status == Some(Operation::Cancelled) || snapshot.stop_result().is_some();
        let failure = matches!(
            operation_status,
            Some(Operation::Failed | Operation::Indeterminate)
        );
        let paused = step == SetupStep::InstallD2
            && idle
            && (snapshot.environment_ready() || installation == Status::NeedsExpansion);
        let stopped = !waiting && !running && !done && (cancelled || (!failure && paused));
        let failed = !waiting && !running && !done && !cancelled && failure;
        let ready = !waiting && !running && !done && !stopped && !failed;

        let start = if step == SetupStep::InstallPd2 {
            StartAction::ProjectDiablo
        } else if authorized
            && idle
            && operation.is_some_and(|op| op.job() == Some(Job::Download))
            && (stopped || failed)
        {
            StartAction::DownloadAgain
        } else {
            StartAction::KeyPage
        };
        let start_with_held_keys = if stopped && start == StartAction::KeyPage {
            StartAction::HeldKeys
        } else {
            start
        };
        let start_for_import = if step == SetupStep::InstallPd2 {
            StartAction::ProjectDiablo
        } else {
            StartAction::Import
        };
        let start_without_connection = if step == SetupStep::InstallPd2 {
            StartAction::ProjectDiablo
        } else {
            StartAction::KeyPage
        };
        let import_can_start = ready
            && super::CheckRoute::project(snapshot) == super::CheckRoute::Continue
            && !snapshot.unresolved_journal()
            && settled
            // Cache verification can finish just before cancellation or failure.
            && snapshot.operation().is_none_or(|op| {
                op.job() != Some(Job::Download) || op.status() == Operation::Succeeded
            })
            && step != SetupStep::InstallPd2
            && page != Some(Page::Repair)
            && snapshot
                .installer_media()
                .existing()
                .is_some_and(|media| media.problem.is_none())
            && Download::project(snapshot) == Download::Done;

        Self {
            page,
            page_for_import,
            start,
            start_with_held_keys,
            start_for_import,
            start_without_connection,
            import_can_start,
            active_install_job,
            settled,
            continues_base_game_to_pd2: settled
                && step == SetupStep::InstallPd2
                && !snapshot.unresolved_journal()
                && snapshot.stop_result().is_none()
                && operation.is_some_and(|op| {
                    op.job() == Some(Job::InstallBaseGame) && op.status() == Operation::Succeeded
                }),
        }
    }

    pub(crate) fn page(&self, imported: bool) -> Option<Page> {
        if imported {
            self.page_for_import
        } else {
            self.page
        }
    }

    pub(crate) fn start_action(&self, imports_existing: bool, keys_held: bool) -> StartAction {
        if imports_existing {
            self.start_for_import
        } else if keys_held {
            self.start_with_held_keys
        } else {
            self.start
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::presentation::{HostView, OperationPhase};
    use crate::{
        InterruptedStage,
        presentation::{DownloadsView, ExistingInstallView, InstallerMediaView, OperationView},
    };

    fn audited() -> UiSnapshot {
        UiSnapshot::initial()
            .with_host(HostView::Supported)
            .with_operation(None)
    }

    fn downloaded() -> UiSnapshot {
        audited().with_downloads(DownloadsView {
            complete: true,
            installers: true,
            ..DownloadsView::default()
        })
    }

    fn operation(job: ActiveJobView, status: OperationStatusView) -> Option<OperationView> {
        Some(
            OperationView::mutating(OperationPhase::Verification, status, "Checking").with_job(job),
        )
    }

    #[test]
    fn verified_download_opens_keys_then_install_owns_progress() {
        use ActiveJobView as Job;

        assert_eq!(Install::project(&audited()).page(false), None);
        let snapshot = downloaded();
        assert_eq!(Install::project(&snapshot).page(false), Some(Page::Keys));
        assert_eq!(
            Install::project(&snapshot.clone().with_active_job(Some(Job::InstallBaseGame)))
                .page(false),
            Some(Page::Progress)
        );
        let download = snapshot.with_active_job(Some(Job::Download));
        assert_eq!(Install::project(&download).page(false), Some(Page::Keys));
        assert_eq!(
            Install::project(&download.with_authorization(AuthorizationView::Authorized))
                .page(false),
            Some(Page::Progress)
        );
    }

    #[test]
    fn repair_precedes_keys_and_import_may_preclude_pd2() {
        use ActiveJobView as Job;

        let interrupted = downloaded().with_installation(InstallationStatus::StageInterrupted(
            InterruptedStage::Prefix,
        ));
        assert_eq!(
            Install::project(&interrupted).page(false),
            Some(Page::Repair)
        );
        assert_eq!(
            Install::project(&interrupted.with_active_job(Some(Job::Reset))).page(false),
            Some(Page::Repair)
        );
        for verdict in [
            InstallationStatus::Indeterminate,
            InstallationStatus::RepairRequired,
        ] {
            let damaged = downloaded().with_installation(verdict);
            assert_eq!(Install::project(&damaged).page(false), Some(Page::Repair));
            assert_eq!(
                Install::project(&damaged.clone().with_active_job(Some(Job::Reset))).page(false),
                Some(Page::Keys)
            );
            assert_eq!(
                Install::project(&damaged.with_active_job(Some(Job::InstallBaseGame))).page(false),
                Some(Page::Progress)
            );
        }
        let pd2 = Install::project(&audited().with_installation(InstallationStatus::NeedsClient));
        assert_eq!(pd2.page(false), Some(Page::Progress));
        assert_eq!(pd2.page(true), Some(Page::Repair));
        assert_eq!(pd2.start_action(true, true), StartAction::ProjectDiablo);
    }

    #[test]
    fn resume_reuses_held_keys_and_failed_install_requests_keys() {
        use ActiveJobView as Job;
        use OperationStatusView as Status;

        let initial = downloaded();
        assert_eq!(
            Install::project(&initial).start_action(false, true),
            StartAction::KeyPage
        );
        let paused = initial.with_environment_ready(true);
        let resume = Install::project(&paused);
        assert_eq!(resume.start_action(false, true), StartAction::HeldKeys);
        assert_eq!(resume.start_action(false, false), StartAction::KeyPage);
        assert_eq!(resume.start_action(true, true), StartAction::Import);
        assert_eq!(resume.start_without_connection, StartAction::KeyPage);
        let failed = paused.with_operation(operation(Job::InstallBaseGame, Status::Failed));
        assert_eq!(
            Install::project(&failed).start_action(false, true),
            StartAction::KeyPage
        );
        for status in [Status::Failed, Status::Cancelled] {
            let download = audited().with_operation(operation(Job::Download, status));
            assert_eq!(
                Install::project(&download).start_action(false, true),
                StartAction::KeyPage
            );
            let retry =
                Install::project(&download.with_authorization(AuthorizationView::Authorized));
            assert_eq!(retry.start_action(false, false), StartAction::DownloadAgain);
            assert_eq!(retry.start_action(false, true), StartAction::DownloadAgain);
        }
    }

    #[test]
    fn auto_import_requires_idle_ready_download_and_valid_source() {
        let source = InstallerMediaView::Existing(ExistingInstallView {
            path: "/existing".into(),
            problem: None,
            copy_bytes: 0,
            in_place_possible: true,
            project_diablo: false,
        });
        assert!(!Install::project(&downloaded()).import_can_start);
        assert!(
            !Install::project(&audited().with_installer_media(source.clone())).import_can_start
        );
        let ready = downloaded().with_installer_media(source);
        assert!(Install::project(&ready).import_can_start);
        for status in [
            OperationStatusView::Cancelled,
            OperationStatusView::Failed,
            OperationStatusView::Indeterminate,
        ] {
            let ended = ready
                .clone()
                .with_operation(operation(ActiveJobView::Download, status));
            assert!(!Install::project(&ended).import_can_start);
        }
        assert!(!Install::project(&ready.clone().with_journal(true)).import_can_start);
        let verified = ready.clone().with_operation(operation(
            ActiveJobView::Download,
            OperationStatusView::Succeeded,
        ));
        assert!(Install::project(&verified).import_can_start);
        assert!(
            !Install::project(&ready.clone().with_active_job(Some(ActiveJobView::Download)))
                .import_can_start
        );
        assert!(!Install::project(&ready.clone().with_environment_ready(true)).import_can_start);
        assert!(
            !Install::project(&ready.clone().with_operation(operation(
                ActiveJobView::InstallBaseGame,
                OperationStatusView::Failed
            )))
            .import_can_start
        );
        assert!(
            !Install::project(&ready.with_installation(InstallationStatus::NeedsClient))
                .import_can_start
        );
    }

    #[test]
    fn install_end_waits_for_the_job_and_its_final_status() {
        use ActiveJobView as Job;
        use OperationStatusView as Status;

        let at_pd2 = audited().with_installation(InstallationStatus::NeedsClient);
        let base_active =
            Install::project(&at_pd2.clone().with_active_job(Some(Job::InstallBaseGame)));
        assert_eq!(
            base_active.active_install_job,
            Some(InstallJob::InstallBaseGame)
        );
        assert!(!base_active.settled);
        let verifying = Install::project(
            &at_pd2
                .clone()
                .with_operation(operation(Job::InstallBaseGame, Status::Verifying)),
        );
        assert!(verifying.active_install_job.is_none());
        assert!(!verifying.settled);
        assert!(!verifying.continues_base_game_to_pd2);
        for status in [Status::Failed, Status::Cancelled, Status::Indeterminate] {
            let stopped = at_pd2
                .clone()
                .with_operation(operation(Job::InstallBaseGame, status));
            assert!(!Install::project(&stopped).continues_base_game_to_pd2);
        }
        let finished = Install::project(
            &at_pd2.with_operation(operation(Job::InstallBaseGame, Status::Succeeded)),
        );
        assert!(finished.settled);
        assert!(finished.continues_base_game_to_pd2);
        let failed = Install::project(
            &downloaded().with_operation(operation(Job::InstallBaseGame, Status::Failed)),
        );
        assert!(failed.settled);
        assert!(!failed.continues_base_game_to_pd2);
    }
}
