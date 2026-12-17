use super::{CheckRoute, keys::Keys};
use crate::presentation::{ActiveJobView, SetupStep, UiSnapshot, standing_step};

#[derive(Clone, Copy, Debug, Default, Eq, PartialEq, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum Page {
    #[default]
    Check,
    Source,
    Download,
    Install,
    Keys,
}

/// A job can temporarily cover a visited page without changing Back.
/// For example, prerequisite downloads leave Fast's key entry accessible.
#[derive(Clone, Copy, Debug, Eq, PartialEq, serde::Serialize, serde::Deserialize)]
pub(crate) struct Screens {
    pub(crate) install: Page,
    pub(crate) keys: Page,
}

impl Screens {
    pub(crate) fn project(snapshot: &UiSnapshot) -> Self {
        if matches!(
            snapshot.active_job(),
            Some(ActiveJobView::InstallBaseGame | ActiveJobView::InstallProjectDiablo)
        ) {
            return Self {
                install: Page::Install,
                keys: Page::Install,
            };
        }
        let waiting = CheckRoute::project(snapshot) != CheckRoute::Waiting
            && matches!(
                standing_step(snapshot),
                SetupStep::Device | SetupStep::Setup | SetupStep::Download
            )
            && snapshot.active_job().is_none();
        Self {
            install: if waiting {
                Page::Download
            } else {
                Page::Install
            },
            keys: if waiting && !Keys::project(snapshot).downloads_first {
                Page::Download
            } else {
                Page::Keys
            },
        }
    }

    pub(crate) fn visible(self, visited: Page) -> Page {
        match visited {
            Page::Install => self.install,
            Page::Keys => self.keys,
            other => other,
        }
    }
}

/// First-run navigation follows Android's FlowNav. The setup choices live
/// outside the history so Back preserves them.
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct FlowNav {
    stack: Vec<Page>,
}

impl Default for FlowNav {
    fn default() -> Self {
        Self {
            stack: vec![Page::Check],
        }
    }
}

impl FlowNav {
    pub(crate) fn page(&self) -> Page {
        *self.stack.last().expect("setup history starts at Check")
    }

    pub(crate) fn open(&mut self, next: Page) {
        if next != self.page() {
            self.stack.push(next);
        }
    }

    pub(crate) fn back(&mut self) {
        if self.stack.len() > 1 {
            self.stack.pop();
        }
    }

    pub(crate) fn choose_folder(&mut self) {
        if let Some(source) = self.stack.iter().position(|page| *page == Page::Source) {
            self.stack.truncate(source + 1);
        } else {
            self.open(Page::Source);
        }
    }

    pub(crate) fn folder_gone(&mut self, gone: bool) {
        if gone && !matches!(self.page(), Page::Check | Page::Source) {
            self.choose_folder();
        }
    }

    pub(crate) fn follow(&mut self, pages: &[Page]) {
        for &page in pages {
            self.open(page);
        }
    }

    pub(crate) fn download_done(&mut self) {
        if self.page() == Page::Download {
            self.open(Page::Install);
        }
    }

    pub(crate) fn install_started(&mut self) {
        if self.page() == Page::Keys {
            self.back();
        }
    }

    pub(crate) fn after_start_over(&mut self, needs_keys: bool, chooses_folder: bool) {
        if chooses_folder {
            self.choose_folder();
        } else if needs_keys {
            self.open(Page::Keys);
        } else if self.page() == Page::Keys {
            self.back();
        } else {
            self.open(Page::Install);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::{FlowNav, Page::*};

    #[test]
    fn startup_history_begins_at_check() {
        assert_eq!(FlowNav::default().stack, [Check]);
    }

    #[test]
    fn back_returns_to_the_previous_page_and_never_past_check() {
        let mut nav = FlowNav::default();
        nav.back();
        assert_eq!(nav.stack, [Check]);

        nav.open(Source);
        nav.follow(&[Download]);
        assert_eq!(nav.stack, [Check, Source, Download]);
        nav.download_done();
        assert_eq!(nav.page(), Install);
        nav.download_done();
        nav.install_started();
        nav.open(Install);
        assert_eq!(nav.stack, [Check, Source, Download, Install]);

        let mut keys = nav.clone();
        keys.open(Keys);
        let mut previous = keys.clone();
        previous.back();
        assert_eq!(previous, nav);
        keys.install_started();
        assert_eq!(keys, nav);
        nav.back();
        assert_eq!(nav.page(), Download);

        let mut existing = FlowNav::default();
        existing.open(Source);
        existing.follow(&[Install]);
        assert_eq!(existing.stack, [Check, Source, Install]);
        existing.back();
        assert_eq!(existing.page(), Source);
        existing.back();
        existing.back();
        assert_eq!(existing.page(), Check);
    }

    #[test]
    fn keys_while_downloading_opens_over_install() {
        let mut nav = FlowNav::default();
        nav.open(Source);
        nav.follow(&[Install, Keys]);
        assert_eq!(nav.stack, [Check, Source, Install, Keys]);
        let mut previous = nav.clone();
        previous.back();
        nav.install_started();
        assert_eq!(nav.page(), Install);
        assert_eq!(nav, previous);
    }

    #[test]
    fn start_over_during_setup_goes_to_keys_or_install() {
        let mut install = FlowNav::default();
        install.open(Source);
        install.open(Download);
        install.open(Install);

        let mut nav = install.clone();
        nav.after_start_over(true, false);
        nav.after_start_over(true, false);
        assert_eq!(nav.stack, [Check, Source, Download, Install, Keys]);

        let mut previous = nav.clone();
        previous.back();
        assert_eq!(previous, install);
        nav.after_start_over(false, false);
        assert_eq!(nav, install);
        nav.after_start_over(false, false);
        assert_eq!(nav, install);
    }

    #[test]
    fn a_folder_that_went_with_start_over_is_chosen_again_on_source() {
        let mut install = FlowNav::default();
        install.follow(&[Source, Install]);
        let mut keys = install.clone();
        keys.open(Keys);
        for mut nav in [FlowNav::default(), install.clone(), keys] {
            nav.after_start_over(true, true);
            assert_eq!(nav.stack, [Check, Source]);
        }

        for page in [Download, Install, Keys] {
            let mut nav = install.clone();
            nav.open(page);
            nav.folder_gone(true);
            assert_eq!(nav.stack, [Check, Source]);
        }

        let mut nav = FlowNav::default();
        nav.folder_gone(true);
        assert_eq!(nav.stack, [Check]);
        nav.open(Source);
        nav.folder_gone(true);
        assert_eq!(nav.stack, [Check, Source]);

        let mut nav = install.clone();
        nav.folder_gone(false);
        assert_eq!(nav, install);
        nav.choose_folder();
        assert_eq!(nav.stack, [Check, Source]);
    }
}
