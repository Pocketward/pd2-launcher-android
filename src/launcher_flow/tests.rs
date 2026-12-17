use super::{
    CheckRoute, LauncherFlow,
    navigation::Page::{Download, Install, Keys},
    source::{Acquisition, Start},
};
use crate::{
    InstallationStatus,
    presentation::{
        AuthorizationView, DownloadsView, ExistingInstallView, HostView, InstallSourceView,
        InstallerMediaView, UiSnapshot,
    },
};

fn checked() -> UiSnapshot {
    UiSnapshot::initial()
        .with_host(HostView::Supported)
        .with_operation(None)
}

fn verified() -> DownloadsView {
    DownloadsView {
        complete: true,
        installers: true,
        requires_imported_client: false,
        total_bytes: 100,
    }
}

#[test]
fn a_host_finding_before_the_audit_ends_never_advances_setup() {
    let pending = UiSnapshot::initial().with_host(HostView::Supported);
    assert_eq!(LauncherFlow::project(&pending).check, CheckRoute::Waiting);
    assert_eq!(
        LauncherFlow::project(&checked()).check,
        CheckRoute::Continue
    );
    assert_eq!(
        LauncherFlow::project(&checked().with_host(HostView::Unsupported)).check,
        CheckRoute::CheckAgain
    );
}

#[test]
fn fresh_fast_download_opens_keys_over_install_and_only_changes_the_settings_it_needs() {
    let first = LauncherFlow::project(&checked());
    let fast = first.sources.fast;
    assert_eq!(fast.pages, [Install, Keys]);
    assert!(fast.select_download);
    assert_eq!(fast.setting, Some(Acquisition::DirectDownload));
    assert_eq!(fast.start, Start::Download);
    assert_eq!(first.sources.blizzard.setting, None);
    assert_eq!(first.sources.existing.start, Start::PickFolder);
    assert!(first.sources.existing.pages.is_empty());

    let base = checked();
    let fast = base
        .settings()
        .clone()
        .with_install_source(InstallSourceView::DirectDownload);
    let downloaded = base
        .with_installer_media(InstallerMediaView::BlizzardDownload)
        .with_settings(fast)
        .with_downloads(verified());
    let same = LauncherFlow::project(&downloaded);
    assert_eq!(same.sources.fast.setting, None);
    assert!(!same.sources.fast.select_download);
    assert_eq!(same.sources.fast.start, Start::None);
    assert_eq!(same.sources.blizzard.setting, Some(Acquisition::Official));
    assert_eq!(same.sources.blizzard.start, Start::None);
    assert_eq!(same.sources.blizzard.pages, [Install, Keys]);
}

#[test]
fn authorized_keys_join_only_an_unchanged_download() {
    let snapshot = checked()
        .with_installer_media(InstallerMediaView::BlizzardDownload)
        .with_authorization(AuthorizationView::Authorized);
    let plan = LauncherFlow::project(&snapshot).sources;
    assert_eq!(plan.blizzard.pages, [Install]);
    assert_eq!(plan.blizzard.start, Start::JoinDownload);
    assert_eq!(plan.fast.pages, [Install, Keys]);
    assert_eq!(plan.fast.start, Start::Download);
}

#[test]
fn a_valid_folder_goes_to_install_and_arms_exactly_the_work_it_needs() {
    let game = checked().with_installer_media(InstallerMediaView::Existing(ExistingInstallView {
        path: "/games/A".into(),
        problem: None,
        copy_bytes: 24,
        in_place_possible: false,
        project_diablo: true,
    }));
    let sources = LauncherFlow::project(&game).sources;
    assert_eq!(sources.existing.pages, [Install]);
    assert_eq!(sources.existing.start, Start::DownloadForImport);
    assert_eq!(sources.existing.setting, None);
    assert!(!sources.existing.select_download);
    let cached = game.with_downloads(verified());
    assert_eq!(
        LauncherFlow::project(&cached).sources.existing.start,
        Start::Import
    );
    let client = cached.with_installation(InstallationStatus::NeedsClient);
    let plan = LauncherFlow::project(&client).sources.existing;
    assert_eq!(plan.pages, [Install]);
    assert_eq!(plan.start, Start::None);
    assert!(!plan.pages.contains(&Download));
}

#[test]
fn setup_progress_covers_history_without_moving_it() {
    use super::navigation::{FlowNav, Page::Source, Screens};
    use crate::presentation::ActiveJobView;

    let mut nav = FlowNav::default();
    nav.open(Source);
    nav.follow(&[Install, Keys]);
    let first = checked();
    assert_eq!(Screens::project(&first).visible(nav.page()), Download);
    let fast = first.with_installer_media(InstallerMediaView::BlizzardDownload);
    assert_eq!(Screens::project(&fast).visible(nav.page()), Keys);
    let job = fast.with_active_job(Some(ActiveJobView::InstallBaseGame));
    assert_eq!(Screens::project(&job).visible(nav.page()), Install);
    nav.back();
    assert_eq!(nav.page(), Install);
    nav.back();
    assert_eq!(nav.page(), Source);
}
