//! What a press of Continue on Source does. Native pickers and file access
//! stay in the hosts. No path, key, or pending user consent is part of a plan.

use serde::{Deserialize, Serialize};

use super::{download::Download, install::Install, keys::Keys, navigation::Page, needs_base_game};
use crate::presentation::{InstallSourceView, InstallerMediaView, UiSnapshot};

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub(crate) struct Sources {
    pub(crate) fast: SourcePlan,
    pub(crate) blizzard: SourcePlan,
    pub(crate) existing: SourcePlan,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum Acquisition {
    DirectDownload,
    Official,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum Start {
    None,
    PickFolder,
    Download,
    JoinDownload,
    DownloadForImport,
    Import,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub(crate) struct SourcePlan {
    /// Appended in order to the history the host keeps across activity recreation.
    pub(crate) pages: Vec<Page>,
    pub(crate) setting: Option<Acquisition>,
    pub(crate) select_download: bool,
    pub(crate) start: Start,
}

impl Sources {
    pub(crate) fn project(snapshot: &UiSnapshot) -> Self {
        Self {
            fast: SourcePlan::download(snapshot, Acquisition::DirectDownload),
            blizzard: SourcePlan::download(snapshot, Acquisition::Official),
            existing: SourcePlan::existing(snapshot),
        }
    }
}

impl SourcePlan {
    pub(crate) fn download(snapshot: &UiSnapshot, acquisition: Acquisition) -> Self {
        let setting = match (snapshot.settings().install_source(), acquisition) {
            (InstallSourceView::DirectDownload, Acquisition::DirectDownload)
            | (InstallSourceView::Official, Acquisition::Official) => None,
            _ => Some(acquisition),
        };
        let select_download = !matches!(
            snapshot.installer_media(),
            InstallerMediaView::BlizzardDownload
        );
        let ready = !select_download && Install::project(snapshot).page.is_some();
        // Only unchanged media may resume with authorization held by the
        // engine. A different source needs fresh consent, even with a cache.
        let join = !select_download && setting.is_none() && Keys::project(snapshot).waiting;
        let start = if join {
            Start::JoinDownload
        } else if !ready && Download::project(snapshot).starts(select_download) {
            Start::Download
        } else {
            Start::None
        };
        let pages = if join {
            vec![Page::Install]
        } else if needs_base_game(snapshot) {
            vec![Page::Install, Page::Keys]
        } else if ready {
            vec![Page::Install]
        } else {
            vec![Page::Download]
        };
        Self {
            pages,
            setting,
            select_download,
            start,
        }
    }

    pub(crate) fn existing(snapshot: &UiSnapshot) -> Self {
        let install = Install::project(snapshot);
        let start = if !snapshot
            .installer_media()
            .existing()
            .is_some_and(|game| game.problem.is_none())
        {
            Start::PickFolder
        } else if install.import_can_start {
            Start::Import
        } else if needs_base_game(snapshot)
            && install.page.is_none()
            && Download::project(snapshot).starts(false)
        {
            Start::DownloadForImport
        } else {
            // Interrupted work waits for a deliberate Resume or Try again.
            Start::None
        };
        Self {
            pages: if start == Start::PickFolder {
                vec![]
            } else {
                vec![Page::Install]
            },
            setting: None,
            select_download: false,
            start,
        }
    }
}
