use crate::presentation::{
    ActiveJobView, HostView, OperationStatusView, OperationView, UiSnapshot,
};

#[derive(Clone, Copy, Debug, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum Download {
    Waiting,
    Ready,
    Running,
    Stopping,
    Stopped,
    Failed,
    Done,
}

impl Download {
    pub(crate) fn project(snapshot: &UiSnapshot) -> Self {
        if snapshot.host() != HostView::Supported {
            return Self::Waiting;
        }
        match Self::operation(snapshot).map(OperationView::status) {
            Some(OperationStatusView::SafeStopping) => Self::Stopping,
            Some(status) if !status.is_terminal() => Self::Running,
            _ if snapshot.downloads_ready() => Self::Done,
            Some(OperationStatusView::Cancelled) => Self::Stopped,
            _ if snapshot.stop_result().is_some() => Self::Stopped,
            Some(OperationStatusView::Failed | OperationStatusView::Indeterminate) => Self::Failed,
            _ => Self::Ready,
        }
    }

    pub(crate) fn starts(self, source_changes: bool) -> bool {
        match self {
            Self::Ready | Self::Stopped | Self::Failed => true,
            Self::Done => source_changes,
            Self::Waiting | Self::Running | Self::Stopping => false,
        }
    }

    pub(crate) fn operation(snapshot: &UiSnapshot) -> Option<&OperationView> {
        // An installer can fail for want of a download. Its error is shown
        // when the engine brings the player back to Download.
        snapshot.operation().filter(|operation| {
            operation.job() == Some(ActiveJobView::Download)
                || matches!(
                    operation.job(),
                    Some(ActiveJobView::InstallBaseGame | ActiveJobView::InstallProjectDiablo)
                ) && matches!(
                    operation.status(),
                    OperationStatusView::Failed | OperationStatusView::Indeterminate
                )
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        InstallationStatus,
        presentation::{
            DownloadsView, ExistingInstallView, ExistingProblemView, InstallerMediaView,
            OperationPhase, StopResultView,
        },
    };

    fn ready() -> UiSnapshot {
        UiSnapshot::initial()
            .with_host(HostView::Supported)
            .with_installer_media(InstallerMediaView::BlizzardDownload)
    }

    fn operation(job: ActiveJobView, status: OperationStatusView) -> Option<OperationView> {
        Some(
            OperationView::mutating(OperationPhase::Verification, status, "Checking").with_job(job),
        )
    }

    #[test]
    fn source_continue_starts_only_when_needed_and_idle() {
        use Download::*;
        use OperationStatusView as Status;

        for (snapshot, state) in [
            (UiSnapshot::initial(), Waiting),
            (ready(), Ready),
            (
                ready().with_operation(operation(ActiveJobView::Download, Status::Queued)),
                Running,
            ),
            (
                ready().with_operation(operation(ActiveJobView::Download, Status::SafeStopping)),
                Stopping,
            ),
            (
                ready().with_operation(operation(ActiveJobView::Download, Status::Cancelled)),
                Stopped,
            ),
            (
                ready().with_operation(operation(ActiveJobView::Download, Status::Failed)),
                Failed,
            ),
            (
                ready().with_downloads(DownloadsView {
                    complete: true,
                    installers: true,
                    ..DownloadsView::default()
                }),
                Done,
            ),
        ] {
            assert_eq!(Download::project(&snapshot), state);
            assert_eq!(
                state.starts(false),
                matches!(state, Ready | Stopped | Failed)
            );
            assert_eq!(
                state.starts(true),
                matches!(state, Ready | Stopped | Failed | Done)
            );
        }
    }

    #[test]
    fn completed_downloads_must_serve_the_current_source() {
        let folder = ExistingInstallView {
            path: "/games/Diablo II".into(),
            problem: None,
            copy_bytes: 1,
            in_place_possible: true,
            project_diablo: false,
        };
        let saved = ready().with_downloads(DownloadsView {
            complete: true,
            ..DownloadsView::default()
        });
        assert_eq!(Download::project(&saved), Download::Ready);
        let imported = saved
            .clone()
            .with_installer_media(InstallerMediaView::Existing(folder.clone()));
        assert_eq!(Download::project(&imported), Download::Done);
        let unusable =
            saved.with_installer_media(InstallerMediaView::Existing(ExistingInstallView {
                problem: Some(ExistingProblemView::NotDiablo),
                ..folder
            }));
        assert_eq!(Download::project(&unusable), Download::Ready);
        assert_eq!(
            Download::project(&imported.with_downloads(DownloadsView::default())),
            Download::Ready
        );
    }

    #[test]
    fn an_install_failure_can_explain_why_download_reopens() {
        use ActiveJobView::InstallBaseGame;
        use OperationStatusView as Status;

        for status in [Status::Failed, Status::Indeterminate] {
            let snapshot = ready().with_operation(operation(InstallBaseGame, status));
            assert_eq!(Download::project(&snapshot), Download::Failed);
            assert_eq!(
                Download::operation(&snapshot).and_then(OperationView::job),
                Some(InstallBaseGame)
            );
        }
        for status in [Status::Running, Status::Cancelled] {
            let snapshot = ready().with_operation(operation(InstallBaseGame, status));
            assert_eq!(Download::project(&snapshot), Download::Ready);
            assert!(Download::operation(&snapshot).is_none());
        }
    }

    #[test]
    fn active_download_takes_precedence_over_completion_then_stop_and_failure() {
        use ActiveJobView::Download as Job;
        use OperationStatusView as Status;

        let stopped = ready()
            .with_operation(operation(Job, Status::Failed))
            .with_stop_result(Some(StopResultView::new(
                InstallationStatus::NeedsBaseGame,
                false,
            )));
        assert_eq!(Download::project(&stopped), Download::Stopped);

        let completed = stopped.with_downloads(DownloadsView {
            complete: true,
            installers: true,
            ..DownloadsView::default()
        });
        assert_eq!(Download::project(&completed), Download::Done);
        let stopping = completed.with_operation(operation(Job, Status::SafeStopping));
        assert_eq!(Download::project(&stopping), Download::Stopping);
    }
}
