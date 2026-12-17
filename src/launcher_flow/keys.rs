use crate::presentation::{
    ActiveJobView, AuthorizationView, InstallerMediaView, OperationStatusView, UiSnapshot,
};

use super::{download::Download, needs_base_game};

#[derive(Clone, Debug, Eq, PartialEq, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) struct Keys {
    pub(crate) downloads_first: bool,
    pub(crate) waiting: bool,
    pub(crate) retry: bool,
    pub(crate) start_on_key_page: bool,
    pub(crate) install_follows: bool,
    pub(crate) no_install_follows: bool,
}

impl Keys {
    pub(crate) fn project(snapshot: &UiSnapshot) -> Self {
        let downloads_first = matches!(
            snapshot.installer_media(),
            InstallerMediaView::BlizzardDownload
        ) && needs_base_game(snapshot);
        let authorized = snapshot.authorization() == AuthorizationView::Authorized;
        let download = Download::project(snapshot);
        let install_follows = authorized && snapshot.stop_result().is_none();

        // A stop accepted at the last download step still cancels the handoff.
        let no_install_follows = snapshot.active_job().is_none()
            && snapshot.operation().is_some_and(|operation| {
                operation.job() == Some(ActiveJobView::Download)
                    && match operation.status() {
                        OperationStatusView::Failed
                        | OperationStatusView::Indeterminate
                        | OperationStatusView::Cancelled => true,
                        OperationStatusView::Succeeded => !install_follows,
                        _ => false,
                    }
            });

        Self {
            downloads_first,
            waiting: downloads_first && authorized,
            retry: downloads_first && matches!(download, Download::Stopped | Download::Failed),
            start_on_key_page: downloads_first && download == Download::Ready,
            install_follows,
            no_install_follows,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        InstallationStatus,
        presentation::{DownloadsView, HostView, OperationPhase, OperationView, StopResultView},
    };

    fn chosen() -> UiSnapshot {
        UiSnapshot::initial()
            .with_host(HostView::Supported)
            .with_installer_media(InstallerMediaView::BlizzardDownload)
            .with_installation(InstallationStatus::NeedsBaseGame)
    }

    fn download(status: OperationStatusView) -> Option<OperationView> {
        Some(
            OperationView::mutating(OperationPhase::BaseGameDownload, status, "Download")
                .with_job(ActiveJobView::Download),
        )
    }

    #[test]
    fn a_download_source_collects_keys_while_diablo_ii_still_needs_installation() {
        let waiting = chosen().with_authorization(AuthorizationView::Authorized);
        assert!(Keys::project(&waiting).waiting);
        let expansion = waiting
            .clone()
            .with_installation(InstallationStatus::NeedsExpansion);
        assert!(Keys::project(&expansion).downloads_first);
        assert!(!Keys::project(&chosen()).waiting);
        for snapshot in [
            waiting
                .clone()
                .with_installer_media(InstallerMediaView::NotSelected),
            waiting.with_installation(InstallationStatus::NeedsClient),
        ] {
            let keys = Keys::project(&snapshot);
            assert!(!keys.downloads_first);
            assert!(!keys.waiting);
            assert!(!keys.retry);
            assert!(!keys.start_on_key_page);
        }
    }

    #[test]
    fn keys_start_a_new_download_and_offer_retry_after_failure_or_stop() {
        use OperationStatusView as Status;

        assert!(Keys::project(&chosen()).start_on_key_page);
        let completed_for_folder = chosen().with_downloads(DownloadsView {
            complete: true,
            ..DownloadsView::default()
        });
        assert!(Keys::project(&completed_for_folder).start_on_key_page);
        let completed_for_download = chosen().with_downloads(DownloadsView {
            complete: true,
            installers: true,
            ..DownloadsView::default()
        });
        let done = Keys::project(&completed_for_download);
        assert!(!done.start_on_key_page);
        assert!(!done.retry);
        for (status, retry) in [
            (Status::Running, false),
            (Status::SafeStopping, false),
            (Status::Failed, true),
            (Status::Indeterminate, true),
            (Status::Cancelled, true),
        ] {
            let keys = Keys::project(&chosen().with_operation(download(status)));
            assert!(!keys.start_on_key_page);
            assert_eq!(keys.retry, retry, "{status:?}");
        }
    }

    #[test]
    fn only_an_ended_download_can_release_an_install_environment() {
        use OperationStatusView as Status;

        let authorized = chosen().with_authorization(AuthorizationView::Authorized);
        assert!(!Keys::project(&authorized).no_install_follows);
        let verifying = authorized
            .clone()
            .with_operation(download(Status::Verifying));
        assert!(!Keys::project(&verifying).no_install_follows);
        for status in [Status::Failed, Status::Indeterminate, Status::Cancelled] {
            let ended = authorized.clone().with_operation(download(status));
            assert!(Keys::project(&ended).no_install_follows);
            let before_job_ends = ended.with_active_job(Some(ActiveJobView::Download));
            assert!(!Keys::project(&before_job_ends).no_install_follows);
        }

        let succeeded = authorized.with_operation(download(Status::Succeeded));
        let keys = Keys::project(&succeeded);
        assert!(keys.install_follows);
        assert!(!keys.no_install_follows);
        let no_keys = succeeded
            .clone()
            .with_authorization(AuthorizationView::Absent);
        let late_stop = succeeded.with_stop_result(Some(StopResultView::new(
            InstallationStatus::NeedsBaseGame,
            false,
        )));
        for snapshot in [no_keys, late_stop] {
            let keys = Keys::project(&snapshot);
            assert!(!keys.install_follows);
            assert!(keys.no_install_follows);
        }
    }
}
