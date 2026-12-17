//! Launcher presentation state and service protocol.
//!
//! Platform adapters project launcher state and send player intents. The
//! service owns I/O and workflows.

use std::{
    borrow::Cow,
    fmt,
    path::PathBuf,
    sync::mpsc::{Receiver, SyncSender, sync_channel},
};
use zeroize::Zeroize;

use crate::{
    InstallationStatus, UpdateStatus,
    audit::WineLibrary,
    automation::AfterReady,
    display_preferences::{
        DirectDrawFrameLimit, DirectDrawPicture, DisplayOverride, DisplayPreferences,
        GameWindowSize, GlideBackgroundLimit, GlideForegroundLimit, GlideProfile,
    },
    game_folder::ImportSpace,
    operation::{EnvironmentPart, EnvironmentProgress},
    session_preferences::{SessionPreference, SessionPreferences},
    sources::DownloadArtifact,
};
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum HostView {
    Checking,
    Supported,
    Unsupported,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum AuthorizationView {
    Absent,
    Authorized,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) enum InstallerMediaView {
    NotSelected,
    Validated(PathBuf),
    /// Acquire the official downloader wrappers from Blizzard during install.
    BlizzardDownload,
    Invalid(&'static str),
    /// A Diablo II the user already has, with the result
    /// of checking it.
    Existing(ExistingInstallView),
}

impl InstallerMediaView {
    pub(crate) fn is_ready(&self) -> bool {
        match self {
            Self::Validated(_) | Self::BlizzardDownload => true,
            Self::Existing(existing) => existing.problem.is_none(),
            Self::NotSelected | Self::Invalid(_) => false,
        }
    }

    /// The existing installation chosen, if that is the choice.
    pub(crate) fn existing(&self) -> Option<&ExistingInstallView> {
        match self {
            Self::Existing(existing) => Some(existing),
            _ => None,
        }
    }
}

/// A Diablo II folder the user chose instead of Blizzard's installers.
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct ExistingInstallView {
    pub(crate) path: PathBuf,
    /// Why it can't be used; `None` for a usable folder, of any version.
    pub(crate) problem: Option<ExistingProblemView>,
    /// What a copy writes (with its ProjectD2, on the desktop).
    pub(crate) copy_bytes: u64,
    /// Whether Windows programs can use it where it is.
    pub(crate) in_place_possible: bool,
    /// The selected folder has the Project Diablo 2 files to adopt.
    pub(crate) project_diablo: bool,
}

/// Why a chosen Diablo II folder can't be used, in player terms.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum ExistingProblemView {
    NotFound,
    Unreadable,
    NotDiablo,
    NoExpansion,
    MissingFile(&'static str),
    Links,
    InsideLauncher,
    UnsupportedPath,
}

impl ExistingProblemView {
    pub(crate) fn message(self) -> String {
        match self {
            Self::NotFound => "That folder doesn't exist or can't be opened.".to_owned(),
            Self::Unreadable => {
                "The launcher can't read everything in this folder. Check its permissions.".to_owned()
            }
            Self::NotDiablo => {
                "Diablo II isn't in this folder. Choose the folder that contains Game.exe.".to_owned()
            }
            Self::NoExpansion => {
                "Lord of Destruction isn't installed here. Install it with Blizzard's installer first."
                    .to_owned()
            }
            Self::MissingFile(name) => format!(
                "A game file is missing ({name}). Repair or reinstall Diablo II there first."
            ),
            Self::Links => {
                "This folder contains links to other places. Choose a folder with the real game files."
                    .to_owned()
            }
            Self::InsideLauncher => {
                "That's the launcher's own folder. Choose your own Diablo II folder.".to_owned()
            }
            Self::UnsupportedPath => {
                "Windows programs can't use this folder's name. Move it to a folder with a plain name."
                    .to_owned()
            }
        }
    }
}

/// How an existing installation becomes the game.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum ImportModeView {
    /// Copy it into the launcher's game folder (recommended).
    Copy,
    /// Use it where it is.
    InPlace,
}

/// The Download step's result, from the service's evidence.
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub(crate) struct DownloadsView {
    /// Everything the remaining install needs is downloaded and verified.
    pub(crate) complete: bool,
    /// The downloads include Blizzard's installers (not only what an
    /// existing installation needs).
    pub(crate) installers: bool,
    /// The download skipped PD2 because the selected folder supplies it.
    pub(crate) requires_imported_client: bool,
    pub(crate) total_bytes: u64,
}

/// A game folder used in place, and whether it is reachable.
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct GameFolderView {
    pub(crate) path: PathBuf,
    pub(crate) available: bool,
}

/// Where the effective URL of one download source comes from.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum SourceBadgeView {
    BuiltInVerified,
    CustomFromEnvironment,
    Custom,
}

/// One row of the Diagnostics "Download sources" section.
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct DownloadSourceView {
    pub(crate) artifact: DownloadArtifact,
    pub(crate) effective_url: String,
    pub(crate) badge: SourceBadgeView,
    /// Stable code of the last rejected Save for this row.
    pub(crate) error: Option<&'static str>,
    /// The source the installed component actually came from, shown only
    /// when it differs from the configured source.
    pub(crate) installed: Option<String>,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum GameView {
    Idle,
    Running,
}

/// A notice about the game's first launch. It is shown before that launch,
/// while that game runs, and after it exits, and never gates Play.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum GameNoticeView {
    /// D2GL has not written its configuration yet: the game's first launch
    /// with it.
    FirstD2glLaunch,
}

impl GameNoticeView {
    pub(crate) const fn title(self) -> &'static str {
        match self {
            Self::FirstD2glLaunch => "First launch: the game's resolution will probably be wrong",
        }
    }

    pub(crate) const fn message(self) -> &'static str {
        match self {
            Self::FirstD2glLaunch => {
                "The picture may be too small with black borders, stretched, or cut off at the edges. The main menu has no setting for this — start or join a game first, then press Esc and go to Video → D2GL → Advanced. Turn Fullscreen off and back on, and the game keeps the right size from then on."
            }
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum RendererPreferenceView {
    Glide,
    DirectDraw,
}

/// A decision for a single Play. Configured runs Automatic's normal Glide
/// path or the player's explicitly saved renderer, even after a warning.
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub(crate) enum RendererOverride {
    #[default]
    Configured,
    SoftwareDirectDraw,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum SettingsPersistenceView {
    Loading,
    Saved,
    Failed(&'static str),
}

/// How DirectDraw mode draws (PD2's DirectDraw wrapper, cnc-ddraw).
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub(crate) enum DirectDrawRendererView {
    #[default]
    Pd2,
    OpenGl,
    Direct3d9,
    Software,
}

/// Where Blizzard's installers are downloaded from: Blizzard's own
/// downloader, or the direct download (`crate::blizzard`).
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub(crate) enum InstallSourceView {
    #[default]
    Official,
    DirectDownload,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct LaunchSettingsView {
    renderer: RendererPreferenceView,
    automatic_renderer: bool,
    direct_draw_renderer: DirectDrawRendererView,
    display: DisplayPreferences,
    session: SessionPreferences,
    skip_to_bnet: bool,
    sound_in_background: bool,
    official_launcher_software_rendering: bool,
    app_menu_entry: bool,
    /// Project Diablo 2's update checks: off, none runs and the client is
    /// accepted as installed.
    update_checks: bool,
    install_source: InstallSourceView,
    /// The player's own start options for Play, after the Launcher's own
    /// (the Android app's Custom start options); empty for none.
    custom_arguments: String,
    /// The program Play starts, from the game folder (the Android app's
    /// Game program).
    game_program: String,
    /// The program the official PD2 launcher button opens, from the game
    /// folder (the Android app's Launcher program).
    launcher_program: String,
    /// The player's own start options for the official PD2 launcher; empty
    /// for none.
    launcher_custom_arguments: String,
    persistence: SettingsPersistenceView,
}

impl Default for LaunchSettingsView {
    fn default() -> Self {
        Self {
            renderer: RendererPreferenceView::Glide,
            automatic_renderer: false,
            direct_draw_renderer: DirectDrawRendererView::Pd2,
            display: DisplayPreferences::default(),
            session: SessionPreferences::default(),
            skip_to_bnet: true,
            sound_in_background: false,
            official_launcher_software_rendering: true,
            app_menu_entry: false,
            update_checks: true,
            install_source: InstallSourceView::Official,
            custom_arguments: String::new(),
            game_program: crate::persistence::DEFAULT_GAME_PROGRAM.to_owned(),
            launcher_program: crate::persistence::DEFAULT_LAUNCHER_PROGRAM.to_owned(),
            launcher_custom_arguments: String::new(),
            persistence: SettingsPersistenceView::Loading,
        }
    }
}

impl LaunchSettingsView {
    pub(crate) fn new(
        renderer: RendererPreferenceView,
        skip_to_bnet: bool,
        sound_in_background: bool,
    ) -> Self {
        Self {
            renderer,
            skip_to_bnet,
            sound_in_background,
            persistence: SettingsPersistenceView::Saved,
            ..Self::default()
        }
    }

    pub(crate) const fn with_direct_draw_renderer(
        mut self,
        renderer: DirectDrawRendererView,
    ) -> Self {
        self.direct_draw_renderer = renderer;
        self
    }

    pub(crate) const fn direct_draw_renderer(&self) -> DirectDrawRendererView {
        self.direct_draw_renderer
    }

    pub(crate) const fn display(&self) -> DisplayPreferences {
        self.display
    }

    pub(crate) const fn session(&self) -> SessionPreferences {
        self.session
    }

    pub(crate) const fn with_session(mut self, session: SessionPreferences) -> Self {
        self.session = session;
        self
    }

    pub(crate) const fn with_display(mut self, display: DisplayPreferences) -> Self {
        self.display = display;
        self
    }

    pub(crate) const fn with_official_launcher_software_rendering(mut self, enabled: bool) -> Self {
        self.official_launcher_software_rendering = enabled;
        self
    }

    pub(crate) const fn with_app_menu_entry(mut self, enabled: bool) -> Self {
        self.app_menu_entry = enabled;
        self
    }

    pub(crate) const fn app_menu_entry(&self) -> bool {
        self.app_menu_entry
    }

    pub(crate) const fn with_update_checks(mut self, enabled: bool) -> Self {
        self.update_checks = enabled;
        self
    }

    pub(crate) const fn update_checks(&self) -> bool {
        self.update_checks
    }

    pub(crate) const fn with_install_source(mut self, source: InstallSourceView) -> Self {
        self.install_source = source;
        self
    }

    pub(crate) const fn install_source(&self) -> InstallSourceView {
        self.install_source
    }

    pub(crate) fn with_custom_arguments(mut self, arguments: String) -> Self {
        self.custom_arguments = arguments;
        self
    }

    pub(crate) fn custom_arguments(&self) -> &str {
        &self.custom_arguments
    }

    pub(crate) fn with_game_program(mut self, path: String) -> Self {
        self.game_program = path;
        self
    }

    pub(crate) fn game_program(&self) -> &str {
        &self.game_program
    }

    pub(crate) fn with_launcher_program(mut self, path: String) -> Self {
        self.launcher_program = path;
        self
    }

    pub(crate) fn launcher_program(&self) -> &str {
        &self.launcher_program
    }

    pub(crate) fn with_launcher_custom_arguments(mut self, arguments: String) -> Self {
        self.launcher_custom_arguments = arguments;
        self
    }

    pub(crate) fn launcher_custom_arguments(&self) -> &str {
        &self.launcher_custom_arguments
    }

    pub(crate) const fn failed(mut self, code: &'static str) -> Self {
        self.persistence = SettingsPersistenceView::Failed(code);
        self
    }

    pub(crate) const fn renderer(&self) -> RendererPreferenceView {
        self.renderer
    }

    pub(crate) const fn with_automatic_renderer(mut self, automatic: bool) -> Self {
        self.automatic_renderer = automatic;
        self
    }

    #[cfg(feature = "desktop-nsh")]
    pub(crate) const fn automatic_renderer(&self) -> bool {
        self.automatic_renderer
    }

    pub(crate) const fn skip_to_bnet(&self) -> bool {
        self.skip_to_bnet
    }

    pub(crate) const fn sound_in_background(&self) -> bool {
        self.sound_in_background
    }

    pub(crate) const fn official_launcher_software_rendering(&self) -> bool {
        self.official_launcher_software_rendering
    }

    pub(crate) const fn persistence(&self) -> SettingsPersistenceView {
        self.persistence
    }
}

/// The Android app's graphics driver for one Play (its Settings, Graphics
/// driver): the App userland's Turnip as it is, or the same Turnip with the
/// app's compatibility values. The desktop always
/// plays with `Standard`.
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub(crate) enum GraphicsDriver {
    #[default]
    Standard,
    Compatibility,
}

/// The Android app's D2GL graphics profile for one Play (its Settings, Game,
/// Graphics profile, with Automatic resolved by the app): the engine writes
/// the profile's values into `d2gl.json` when it is not the one last
/// applied ([`crate::process::GraphicsProfile`]). The desktop sends none.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum GraphicsProfile {
    /// Project Diablo 2's own D2GL settings.
    Default,
    /// D2GL's advanced settings tuned down for older devices.
    Performance,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) enum SettingsChange {
    #[cfg(feature = "desktop-nsh")]
    AutomaticRenderer,
    Renderer(RendererPreferenceView),
    SkipToBnet(bool),
    SoundInBackground(bool),
    OfficialLauncherSoftwareRendering(bool),
    DirectDrawRenderer(DirectDrawRendererView),
    DirectDrawFrameLimit(DirectDrawFrameLimit),
    DirectDrawPicture(DirectDrawPicture),
    GameWindowSize(GameWindowSize),
    GlideProfile(GlideProfile),
    GlideVsync(DisplayOverride),
    GlideForegroundLimit(GlideForegroundLimit),
    GlideBackgroundLimit(GlideBackgroundLimit),
    GlideFpsCounter(DisplayOverride),
    Session(SessionPreference, bool),
    AppMenuEntry(bool),
    UpdateChecks(bool),
    /// Where Blizzard's installers are downloaded from (the Android app's
    /// Control channel only, for now).
    InstallSource(InstallSourceView),
    /// The player's own start options for Play, already accepted by
    /// [`crate::persistence::custom_arguments`] (the Android app's Control
    /// channel only).
    CustomArguments(String),
    /// The program Play starts, already accepted by
    /// [`crate::persistence::program_path`] (the Android app's Control
    /// channel only).
    GameProgram(String),
    /// The program the official PD2 launcher button opens, already accepted
    /// by [`crate::persistence::program_path`] (the Android app's Control
    /// channel only).
    LauncherProgram(String),
    /// The official PD2 launcher's own start options, already accepted by
    /// [`crate::persistence::custom_arguments`] (the Android app's Control
    /// channel only).
    LauncherCustomArguments(String),
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[allow(
    dead_code,
    reason = "the normative state vocabulary includes finer-grained adapter phases"
)]
pub(crate) enum OperationPhase {
    HostAudit,
    RuntimeAcquisition,
    PrefixInitialization,
    BaseGameInstall,
    ExpansionInstall,
    BaseGameDownload,
    ExpansionDownload,
    ImportGame,
    ClientDownload,
    Verification,
    Promotion,
    Repair,
    GameExecution,
    OfficialLauncher,
    Reset,
    Relocation,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[allow(
    dead_code,
    reason = "the normative operation protocol retains safe transition states"
)]
pub(crate) enum OperationStatusView {
    Queued,
    Planning,
    Running,
    SafeStopping,
    Verifying,
    Committing,
    Succeeded,
    Failed,
    Indeterminate,
    Cancelled,
}

impl OperationStatusView {
    pub(crate) fn is_terminal(self) -> bool {
        matches!(
            self,
            Self::Succeeded | Self::Failed | Self::Indeterminate | Self::Cancelled
        )
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct OperationView {
    phase: OperationPhase,
    status: OperationStatusView,
    title: String,
    detail: String,
    evidence: Vec<String>,
    progress_percent: Option<u8>,
    progress_completed: Option<u64>,
    progress_total: Option<u64>,
    progress_unit: Option<String>,
    progress_summary: Option<String>,
    mutating: bool,
    /// The stable code of a Failed, Cancelled, or Indeterminate outcome.
    failure: Option<&'static str>,
    import_space: Option<ImportSpace>,
    /// The job this outcome belongs to.
    job: Option<ActiveJobView>,
    /// The game environment's part being set up (the Android app shows it).
    environment: Option<EnvironmentProgress>,
}

impl OperationView {
    pub(crate) fn mutating(
        phase: OperationPhase,
        status: OperationStatusView,
        title: impl Into<String>,
    ) -> Self {
        Self {
            phase,
            status,
            title: title.into(),
            detail: "Launcher-owned work is active. You may request a safe stop when the current phase permits it.".to_owned(),
            evidence: Vec::new(),
            progress_percent: None,
            progress_completed: None,
            progress_total: None,
            progress_unit: None,
            progress_summary: None,
            mutating: true,
            failure: None,
            import_space: None,
            job: None,
            environment: None,
        }
    }

    pub(crate) fn read_only(
        phase: OperationPhase,
        status: OperationStatusView,
        title: impl Into<String>,
    ) -> Self {
        Self {
            phase,
            status,
            title: title.into(),
            detail: "The Launcher is reading evidence without changing the Managed installation."
                .to_owned(),
            evidence: Vec::new(),
            progress_percent: None,
            progress_completed: None,
            progress_total: None,
            progress_unit: None,
            progress_summary: None,
            mutating: false,
            failure: None,
            import_space: None,
            job: None,
            environment: None,
        }
    }

    pub(crate) fn with_detail(mut self, detail: impl Into<String>) -> Self {
        self.detail = detail.into();
        self
    }

    pub(crate) fn with_evidence(mut self, evidence: Vec<String>) -> Self {
        self.evidence = evidence;
        self
    }

    pub(crate) fn with_typed_progress(
        mut self,
        completed: u64,
        total: Option<u64>,
        unit: impl Into<String>,
    ) -> Self {
        self.progress_unit = Some(unit.into());
        self.progress_completed = Some(completed);
        if let Some(total) = total {
            let total = total.max(1);
            let completed = completed.min(total);
            self.progress_percent = Some(((completed.saturating_mul(100)) / total) as u8);
            self.progress_completed = Some(completed);
            self.progress_total = Some(total);
        }
        self
    }

    pub(crate) fn with_progress_summary(mut self, summary: impl Into<String>) -> Self {
        self.progress_summary = Some(summary.into());
        self
    }

    pub(crate) fn with_failure(mut self, code: &'static str) -> Self {
        self.failure = Some(code);
        self
    }

    pub(crate) fn with_import_space(mut self, space: ImportSpace) -> Self {
        self.import_space = Some(space);
        self
    }

    pub(crate) fn with_job(mut self, job: ActiveJobView) -> Self {
        self.job = Some(job);
        self
    }

    pub(crate) fn job(&self) -> Option<ActiveJobView> {
        self.job
    }

    pub(crate) fn with_environment(mut self, environment: EnvironmentProgress) -> Self {
        self.environment = Some(environment);
        self
    }

    pub(crate) const fn environment(&self) -> Option<EnvironmentProgress> {
        self.environment
    }

    /// The game environment's running part, if this operation sets it up.
    pub(crate) fn environment_line(&self) -> Option<String> {
        self.environment.map(environment_part_line)
    }

    pub(crate) fn failure(&self) -> Option<&'static str> {
        self.failure
    }

    pub(crate) fn owns_mutation(&self) -> bool {
        self.mutating && !self.status.is_terminal()
    }

    pub(crate) const fn phase(&self) -> OperationPhase {
        self.phase
    }

    pub(crate) fn title(&self) -> &str {
        &self.title
    }

    pub(crate) const fn progress_percent(&self) -> Option<u8> {
        self.progress_percent
    }

    pub(crate) const fn progress_completed(&self) -> Option<u64> {
        self.progress_completed
    }

    pub(crate) const fn progress_total(&self) -> Option<u64> {
        self.progress_total
    }

    pub(crate) fn progress_unit(&self) -> Option<&str> {
        self.progress_unit.as_deref()
    }

    pub(crate) const fn status(&self) -> OperationStatusView {
        self.status
    }

    #[cfg(test)]
    pub(crate) const fn progress(&self) -> Option<(u64, u64)> {
        match (self.progress_completed, self.progress_total) {
            (Some(completed), Some(total)) => Some((completed, total)),
            _ => None,
        }
    }

    pub(crate) fn detail(&self) -> &str {
        &self.detail
    }

    pub(crate) fn progress_summary(&self) -> Option<&str> {
        self.progress_summary.as_deref()
    }
}

/// The game environment's running part, its place and how many parts this
/// setup runs: "Setting up Windows (1 of 4)". An environment that lacks
/// only some parts runs just those ("Adding .NET (1 of 2)").
pub(crate) fn environment_part_line(progress: EnvironmentProgress) -> String {
    let planned = progress.planned().collect::<Vec<_>>();
    let place = planned
        .iter()
        .position(|part| *part == progress.running())
        .map_or(1, |index| index + 1);
    let name = match progress.running() {
        EnvironmentPart::Windows => "Setting up Windows",
        EnvironmentPart::WebComponents => "Adding web components",
        EnvironmentPart::Dotnet => "Adding .NET",
        EnvironmentPart::LauncherSupport => "Adding official launcher support",
    };
    format!("{name} ({place} of {})", planned.len().max(place))
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) enum EvidenceTone {
    Verified,
    Working,
    Advisory,
    Failure,
}

/// The evidence label of an intent the coordinator refused; its detail is
/// the reason code (see [`SequencedEvent::refusal`]).
pub(crate) const REQUEST_NOT_STARTED: &str = "Request not started";
#[cfg(feature = "desktop-nsh")]
pub(crate) const PLAY_RENDERER_CONFIRMATION_REQUIRED: &str = "play-renderer-confirmation-required";

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct EvidenceView {
    pub(crate) label: String,
    pub(crate) detail: String,
    pub(crate) tone: EvidenceTone,
    pub(crate) host_check: bool,
}

impl EvidenceView {
    pub(crate) fn new(
        label: impl Into<String>,
        detail: impl Into<String>,
        tone: EvidenceTone,
    ) -> Self {
        Self {
            label: label.into(),
            detail: detail.into(),
            tone,
            host_check: false,
        }
    }

    pub(crate) fn host(detail: impl Into<String>, tone: EvidenceTone) -> Self {
        Self {
            host_check: true,
            ..Self::new("Host", detail, tone)
        }
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct SystemContractView {
    pub(crate) host: String,
    pub(crate) runtime: String,
    pub(crate) prefix: String,
    pub(crate) artifact_health: String,
    /// What this computer is missing, in the order the audit found it.
    pub(crate) missing: Vec<Prerequisite>,
    /// The distribution family detected by the host audit.
    pub(crate) distro: DistroFamily,
    /// Renderer returned by the managed Wine OpenGL probe.
    #[cfg(feature = "desktop-nsh")]
    pub(crate) wine_gl_renderer: Option<String>,
    /// A completed probe could not create a usable GL context. An
    /// unanswered probe does not establish this.
    #[cfg(feature = "desktop-nsh")]
    pub(crate) game_gl_unavailable: bool,
    #[cfg(feature = "desktop-nsh")]
    pub(crate) game_silent_playback: bool,
}

/// One thing a computer needs before the Launcher can install the game.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum Prerequisite {
    DisplaySession,
    PageSize,
    WineCannotRun,
    Ia32Execution,
    NoExec,
    I386Loader,
    /// Wine could not start: the dynamic loader named a missing library.
    Libraries,
    /// One 64-bit library the WoW64 runtime loads for the game.
    WineLibrary(WineLibrary),
    Libunwind,
    XWayland,
    VulkanLoader,
    VulkanDriver,
    HardwareGraphics,
    LauncherBuild,
    Architecture,
    HostInformation,
    UncertifiedBuild,
}

/// The family of the Linux distribution reported by the host.
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub(crate) enum DistroFamily {
    /// Debian, Ubuntu, and derivatives: apt.
    Debian,
    /// Fedora and RHEL-like: dnf.
    Fedora,
    /// Arch and derivatives: pacman.
    Arch,
    /// openSUSE and SUSE: zypper.
    OpenSuse,
    #[default]
    Unknown,
}

impl DistroFamily {
    /// Classify os-release(5) text by `ID`, then `ID_LIKE`.
    pub(crate) fn from_os_release(text: &str) -> Self {
        let value = |name: &str| {
            text.lines()
                .filter_map(|line| line.trim().split_once('='))
                .find(|(key, _)| key.trim() == name)
                .map(|(_, value)| {
                    value
                        .trim()
                        .trim_matches(|c| c == '"' || c == '\'')
                        .to_ascii_lowercase()
                })
                .unwrap_or_default()
        };
        let classify = |id: &str| match id {
            "debian" | "ubuntu" | "linuxmint" | "pop" | "elementary" | "zorin" | "raspbian" => {
                Some(Self::Debian)
            }
            "fedora" | "rhel" | "centos" | "rocky" | "almalinux" | "nobara" | "bazzite" => {
                Some(Self::Fedora)
            }
            "arch" | "manjaro" | "endeavouros" | "cachyos" | "garuda" | "steamos" => {
                Some(Self::Arch)
            }
            id if id == "suse" || id.starts_with("opensuse") || id == "sles" => {
                Some(Self::OpenSuse)
            }
            _ => None,
        };
        std::iter::once(value("ID"))
            .chain(value("ID_LIKE").split_whitespace().map(str::to_owned))
            .find_map(|id| classify(&id))
            .unwrap_or_default()
    }
}

impl SystemContractView {
    fn pinned() -> Self {
        Self {
            host: "Checking this computer".to_owned(),
            runtime: format!(
                "The launcher downloads {} · no system Wine needed",
                crate::runtime::current().display_name
            ),
            prefix: "The launcher sets up its own game environment".to_owned(),
            artifact_health: "Not checked yet".to_owned(),
            missing: Vec::new(),
            distro: DistroFamily::Unknown,
            #[cfg(feature = "desktop-nsh")]
            wine_gl_renderer: None,
            #[cfg(feature = "desktop-nsh")]
            game_gl_unavailable: false,
            #[cfg(feature = "desktop-nsh")]
            game_silent_playback: false,
        }
    }
}

/// Where the Managed installation lives.
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct LocationView {
    pub(crate) path: PathBuf,
    /// The default XDG data location rather than a chosen one.
    pub(crate) default: bool,
    /// The root was resolved and proven by its marker. An unavailable
    /// location is never installed into.
    pub(crate) available: bool,
    /// The installation a move to another filesystem left behind.
    pub(crate) previous: Option<PathBuf>,
}

/// The Launcher job that owns the single mutation slot, as the coordinator
/// started it. Phases alone cannot tell an install from an update.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum ActiveJobView {
    /// Step 3: download and verify everything.
    Download,
    /// Step 4: install (or import) Diablo II.
    InstallBaseGame,
    /// Step 5: install Project Diablo 2.
    InstallProjectDiablo,
    Update,
    Repair,
    OfficialLauncher,
    Reset,
    Relocation,
    /// Removing what this Launcher's own downloads made, for an import.
    DiscardDownloads,
    /// Fix the game's mismatched files (Diablo II and Lord of Destruction).
    FixGame,
    /// Fix PD2's mismatched files from PD2's file server.
    FixPd2,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) struct InstallerStorageView {
    pub(crate) download_bytes: u64,
    pub(crate) copied_source: bool,
    pub(crate) client_only: bool,
    pub(crate) outcome: Option<InstallerStorageOutcome>,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum InstallerStorageOutcome {
    Removed,
    Failed,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct UiSnapshot {
    host: HostView,
    authorization: AuthorizationView,
    installer_media: InstallerMediaView,
    /// Why the last installer choice was refused while a prior valid one
    /// was kept.
    installer_media_rejection: Option<&'static str>,
    installation: InstallationStatus,
    update: UpdateStatus,
    operation: Option<OperationView>,
    running_renderer: Option<RendererOverride>,
    game_notice: Option<GameNoticeView>,
    unresolved_journal: bool,
    launch_preflight_passed: bool,
    system: SystemContractView,
    settings: LaunchSettingsView,
    evidence: Vec<EvidenceView>,
    download_sources: Vec<DownloadSourceView>,
    active_job: Option<ActiveJobView>,
    /// The setup step whose editor is open, if any.
    editing: Option<SetupStep>,
    /// What a user-requested install stop kept, until dismissed.
    stop_result: Option<StopResultView>,
    location: Option<LocationView>,
    /// Why the last location choice or move was refused.
    location_error: Option<&'static str>,
    /// Opening the official launcher asks first (its binary is unverified).
    official_launcher_unverified: bool,
    /// The installed game's OpenGL renderer draws in software; never a gate.
    game_software_rendering: bool,
    /// The installed copy's language, when an audit read it; PD2 needs
    /// English, so another one is a warning, never a gate.
    game_language: Option<crate::game_language::GameLanguage>,
    /// The last audit accepted the Managed runtime and prefix (the game
    /// environment is set up).
    environment_ready: bool,
    downloads: DownloadsView,
    /// Set only for a game folder used in place.
    game_folder: Option<GameFolderView>,
    /// The report being saved, or the last one saved, until dismissed.
    report: Option<ReportView>,
    #[cfg(feature = "desktop-nsh")]
    startup_report: Option<StartupReportView>,
    /// Check game files: running, or its last result until dismissed or
    /// a job starts.
    game_file_check: Option<(GameFileCheckOrigin, GameFileCheckView)>,
    /// The mismatched files the player chose to ignore, as they were then.
    ignored_files: crate::game_file_check::IgnoredFiles,
    installer_storage: Option<Result<InstallerStorageView, ()>>,
    #[cfg(feature = "desktop-nsh")]
    installer_cleanup_owed: bool,
    /// Open game folder was pressed: opening it, or how that went.
    game_files_open: Option<FolderOpenView>,
    /// What keeping the characters put in a backup, until dismissed.
    saves_put_aside: Option<SavesPutAsideView>,
    #[cfg(feature = "desktop-nsh")]
    save_sync: SaveSyncView,
    last_event_seq: u64,
}

/// Settings → Game files → Open game folder: opening the game folder in
/// the file manager.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum FolderOpenView {
    Opening,
    Opened,
    /// No file manager took it: the path stays on screen to copy.
    Failed,
}

/// Characters, or other things of a `Save` folder, that keeping the
/// characters in their own folder put in a backup instead: one
/// line on Play, with a way to the backup, until dismissed.
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct SavesPutAsideView {
    /// Characters that had another copy that differed: the one saved last
    /// is kept, the other is in the backup.
    pub(crate) characters: usize,
    /// Other saved files (the shared stash, PD2's files in `Save/ProjectD2`)
    /// that had another copy that differed: the one saved last is kept, the
    /// other is in the backup.
    pub(crate) files: usize,
    /// Other things the game's `Save` folder held (hidden files, links).
    pub(crate) others: usize,
    /// The backup folder written last, which Open backups shows.
    pub(crate) folder: PathBuf,
    /// Open backups was pressed: opening it, or how that went.
    pub(crate) open: Option<FolderOpenView>,
}

impl SavesPutAsideView {
    pub(crate) const TITLE: &'static str = "Some saved files were put aside";

    /// What was put aside, in plain words: characters apart from the other
    /// saved files.
    pub(crate) fn message(&self) -> String {
        let character_count = match self.characters {
            0 => None,
            1 => Some("1 character".to_owned()),
            n => Some(format!("{n} characters")),
        };
        let file_count = match (self.files, self.characters) {
            (0, _) => None,
            (1, 0) => Some("1 saved file".to_owned()),
            (1, _) => Some("1 other saved file".to_owned()),
            (n, 0) => Some(format!("{n} saved files")),
            (n, _) => Some(format!("{n} other saved files")),
        };
        let copies = character_count
            .into_iter()
            .chain(file_count)
            .collect::<Vec<_>>();
        let characters = (!copies.is_empty()).then(|| {
            let kept = if self.characters + self.files == 1 {
                "the one saved last is kept and the other is in backups"
            } else {
                "the ones saved last are kept and the others are in backups"
            };
            format!(
                "{} had another copy that differed: {kept}.",
                copies.join(" and ")
            )
        });
        let others = match self.others {
            0 => None,
            1 => Some("1 other item from the game's Save folder is in backups.".to_owned()),
            n => Some(format!(
                "{n} other items from the game's Save folder are in backups."
            )),
        };
        characters
            .into_iter()
            .chain(others)
            .collect::<Vec<_>>()
            .join(" ")
    }

    /// Both together, in the later one's folder.
    fn and(self, later: Self) -> Self {
        Self {
            characters: self.characters + later.characters,
            files: self.files + later.files,
            others: self.others + later.others,
            folder: later.folder,
            open: None,
        }
    }
}

/// Diagnostics → Save logs, as the player sees it.
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) enum ReportView {
    Creating,
    /// Saved at `path`; `opened` says whether its folder opened in the file
    /// manager (`None` while that is still being tried).
    Saved {
        path: PathBuf,
        opened: Option<bool>,
    },
    Failed(&'static str),
}

/// The startup note when the desktop service could not be created.
#[cfg(feature = "desktop-nsh")]
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) enum StartupReportView {
    Saved(PathBuf),
    Failed,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum GameFileCheckOrigin {
    Startup,
    Maintenance,
}

/// Check game files, as the player sees it.
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) enum GameFileCheckView {
    Running {
        done_bytes: u64,
        total_bytes: u64,
    },
    /// `bytes`: what it read. `pd2_checked`: PD2's files were compared with
    /// a client manifest (else only Diablo II's and Lord of
    /// Destruction's). `problems`: only the files that are Different,
    /// Missing or Unreadable.
    Done {
        bytes: u64,
        pd2_checked: bool,
        checked: u32,
        good: u32,
        problems: Vec<crate::game_file_check::CheckedFile>,
    },
    /// A stable code.
    Failed(&'static str),
}

#[cfg(feature = "desktop-nsh")]
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub(crate) struct SaveSyncView {
    pub(crate) folder: Option<PathBuf>,
    pub(crate) status: SaveSyncStatus,
}

#[cfg(feature = "desktop-nsh")]
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub(crate) enum SaveSyncStatus {
    #[default]
    Off,
    Ready,
    Running,
    Done {
        to_game: u64,
        to_folder: u64,
        backups: u64,
    },
    Failed(&'static str),
}

impl UiSnapshot {
    #[cfg(feature = "desktop-nsh")]
    pub(crate) fn save_sync(&self) -> &SaveSyncView {
        &self.save_sync
    }

    #[cfg(feature = "desktop-nsh")]
    pub(crate) fn with_save_sync(mut self, view: SaveSyncView) -> Self {
        self.save_sync = view;
        self
    }

    #[cfg(feature = "desktop-nsh")]
    pub(crate) fn save_sync_running(&self) -> bool {
        self.save_sync.status == SaveSyncStatus::Running
    }

    /// Save sync is a desktop feature: the Android engine never runs one.
    #[cfg(not(feature = "desktop-nsh"))]
    pub(crate) fn save_sync_running(&self) -> bool {
        false
    }

    pub(crate) fn initial() -> Self {
        Self {
            host: HostView::Checking,
            authorization: AuthorizationView::Absent,
            installer_media: InstallerMediaView::NotSelected,
            installer_media_rejection: None,
            installation: InstallationStatus::NeedsBaseGame,
            update: UpdateStatus::Unknown,
            operation: Some(OperationView::read_only(
                OperationPhase::HostAudit,
                OperationStatusView::Running,
                "Checking this device",
            )),
            running_renderer: None,
            game_notice: None,
            unresolved_journal: false,
            launch_preflight_passed: false,
            system: SystemContractView::pinned(),
            settings: LaunchSettingsView::default(),
            evidence: Vec::new(),
            download_sources: Vec::new(),
            active_job: None,
            editing: None,
            stop_result: None,
            location: None,
            location_error: None,
            official_launcher_unverified: false,
            game_software_rendering: false,
            game_language: None,
            environment_ready: false,
            downloads: DownloadsView::default(),
            game_folder: None,
            report: None,
            #[cfg(feature = "desktop-nsh")]
            startup_report: None,
            game_file_check: None,
            ignored_files: crate::game_file_check::IgnoredFiles::default(),
            installer_storage: None,
            #[cfg(feature = "desktop-nsh")]
            installer_cleanup_owed: false,
            game_files_open: None,
            saves_put_aside: None,
            #[cfg(feature = "desktop-nsh")]
            save_sync: SaveSyncView::default(),
            last_event_seq: 0,
        }
    }

    pub(crate) fn with_saves_put_aside(mut self, put_aside: Option<SavesPutAsideView>) -> Self {
        self.saves_put_aside = put_aside;
        self
    }

    pub(crate) fn saves_put_aside(&self) -> Option<&SavesPutAsideView> {
        self.saves_put_aside.as_ref()
    }

    /// The notice with `later` added to what it already says.
    pub(crate) fn saves_put_aside_with(&self, later: SavesPutAsideView) -> SavesPutAsideView {
        match self.saves_put_aside.clone() {
            Some(earlier) => earlier.and(later),
            None => later,
        }
    }

    pub(crate) fn with_game_files_open(mut self, open: Option<FolderOpenView>) -> Self {
        self.game_files_open = open;
        self
    }

    pub(crate) fn game_files_open(&self) -> Option<FolderOpenView> {
        self.game_files_open
    }

    #[cfg(feature = "desktop-nsh")]
    pub(crate) fn with_startup_report(mut self, report: StartupReportView) -> Self {
        self.startup_report = Some(report);
        self
    }

    #[cfg(feature = "desktop-nsh")]
    pub(crate) fn startup_report(&self) -> Option<&StartupReportView> {
        self.startup_report.as_ref()
    }

    pub(crate) fn with_report(mut self, report: Option<ReportView>) -> Self {
        self.report = report;
        self
    }

    pub(crate) fn report(&self) -> Option<&ReportView> {
        self.report.as_ref()
    }

    pub(crate) fn installer_storage(&self) -> Option<Result<InstallerStorageView, ()>> {
        self.installer_storage
    }

    pub(crate) fn installer_storage_removable(&self) -> bool {
        self.installer_storage_idle()
            && matches!(self.installer_storage(), Some(Ok(view)) if view.download_bytes != 0)
    }

    #[cfg(feature = "desktop-nsh")]
    pub(crate) fn installer_cleanup_owed(&self) -> bool {
        self.installer_cleanup_owed
    }

    #[cfg(feature = "desktop-nsh")]
    pub(crate) fn installer_cleanup_notice(&self) -> bool {
        self.installer_cleanup_owed
            && self.installer_storage_idle()
            && match self.installer_storage() {
                Some(Ok(view)) => {
                    view.download_bytes != 0
                        || view.copied_source
                        || view.outcome == Some(InstallerStorageOutcome::Failed)
                }
                Some(Err(())) => true,
                None => false,
            }
    }

    #[cfg(feature = "desktop-nsh")]
    pub(crate) fn with_installer_cleanup_notice(mut self, owed: bool) -> Self {
        self.installer_cleanup_owed = owed;
        self
    }

    fn installer_storage_idle(&self) -> bool {
        #[cfg(feature = "desktop-nsh")]
        if self.save_sync_running() {
            return false;
        }
        self.host() == HostView::Supported
            && self.installation() == InstallationStatus::Ready
            && self.game() == GameView::Idle
            && self.active_job().is_none()
            && !self.unresolved_journal()
            && !self.location_unavailable()
            && !self.game_folder_unavailable()
            && !matches!(
                self.game_file_check(),
                Some(GameFileCheckView::Running { .. })
            )
            && self
                .operation()
                .is_none_or(|operation| operation.status().is_terminal())
    }

    pub(crate) fn with_installer_storage(
        mut self,
        value: Option<Result<InstallerStorageView, ()>>,
    ) -> Self {
        self.installer_storage = value;
        self
    }

    pub(crate) fn with_file_check(
        mut self,
        check: Option<(GameFileCheckOrigin, GameFileCheckView)>,
    ) -> Self {
        self.game_file_check = check;
        self
    }

    #[cfg(test)]
    pub(crate) fn with_game_file_check(self, check: Option<GameFileCheckView>) -> Self {
        self.with_file_check(check.map(|view| (GameFileCheckOrigin::Maintenance, view)))
    }

    #[cfg(test)]
    pub(crate) fn with_startup_file_check(self, check: Option<GameFileCheckView>) -> Self {
        self.with_file_check(check.map(|view| (GameFileCheckOrigin::Startup, view)))
    }

    pub(crate) fn with_ignored_files(
        mut self,
        ignored: crate::game_file_check::IgnoredFiles,
    ) -> Self {
        self.ignored_files = ignored;
        self
    }

    pub(crate) fn ignored_files(&self) -> &crate::game_file_check::IgnoredFiles {
        &self.ignored_files
    }

    pub(crate) fn file_check(&self) -> Option<&(GameFileCheckOrigin, GameFileCheckView)> {
        self.game_file_check.as_ref()
    }

    pub(crate) fn game_file_check(&self) -> Option<&GameFileCheckView> {
        self.file_check().map(|(_, view)| view)
    }

    pub(crate) fn startup_file_check(&self) -> Option<&GameFileCheckView> {
        self.file_check()
            .filter(|(origin, _)| *origin == GameFileCheckOrigin::Startup)
            .map(|(_, view)| view)
    }

    pub(crate) fn with_downloads(mut self, downloads: DownloadsView) -> Self {
        self.downloads = downloads;
        self
    }

    pub(crate) fn downloads(&self) -> DownloadsView {
        self.downloads
    }

    pub(crate) fn with_game_folder(mut self, game_folder: Option<GameFolderView>) -> Self {
        self.game_folder = game_folder;
        self
    }

    pub(crate) fn game_folder(&self) -> Option<&GameFolderView> {
        self.game_folder.as_ref()
    }

    /// A game folder used in place can't be reached: nothing runs until it
    /// is back.
    pub(crate) fn game_folder_unavailable(&self) -> bool {
        self.game_folder
            .as_ref()
            .is_some_and(|folder| !folder.available)
    }

    /// The downloads serve the current installer choice: an existing
    /// installation needs no installers, anything else does.
    pub(crate) fn downloads_ready(&self) -> bool {
        self.downloads.complete
            && (self.downloads.installers
                || self.installer_media.existing().is_some_and(|existing| {
                    existing.problem.is_none()
                        && (!self.downloads.requires_imported_client || existing.project_diablo)
                }))
    }

    pub(crate) fn with_host(mut self, host: HostView) -> Self {
        self.host = host;
        self
    }

    pub(crate) fn with_authorization(mut self, authorization: AuthorizationView) -> Self {
        self.authorization = authorization;
        self
    }

    pub(crate) fn with_installer_media(mut self, installer_media: InstallerMediaView) -> Self {
        self.installer_media = installer_media;
        self
    }

    pub(crate) fn with_installer_media_rejection(mut self, code: Option<&'static str>) -> Self {
        self.installer_media_rejection = code;
        self
    }

    pub(crate) fn installer_media_rejection(&self) -> Option<&'static str> {
        self.installer_media_rejection
    }

    pub(crate) fn with_installation(mut self, installation: InstallationStatus) -> Self {
        self.installation = installation;
        self
    }

    pub(crate) fn with_update(mut self, update: UpdateStatus) -> Self {
        self.update = update;
        self
    }

    pub(crate) fn with_operation(mut self, operation: Option<OperationView>) -> Self {
        self.operation = operation;
        self
    }

    #[cfg(test)]
    pub(crate) fn with_game(self, game: GameView) -> Self {
        self.with_running_renderer(
            (game == GameView::Running).then_some(RendererOverride::Configured),
        )
    }

    pub(crate) fn with_running_renderer(mut self, renderer: Option<RendererOverride>) -> Self {
        self.running_renderer = renderer;
        self
    }

    pub(crate) fn with_game_notice(mut self, notice: Option<GameNoticeView>) -> Self {
        self.game_notice = notice;
        self
    }

    pub(crate) fn with_journal(mut self, present: bool) -> Self {
        self.unresolved_journal = present;
        self
    }

    pub(crate) fn with_launch_preflight(mut self, passed: bool) -> Self {
        self.launch_preflight_passed = passed;
        self
    }

    pub(crate) fn with_evidence(mut self, evidence: Vec<EvidenceView>) -> Self {
        self.evidence = evidence;
        self
    }

    pub(crate) fn with_system(mut self, system: SystemContractView) -> Self {
        self.system = system;
        self
    }

    pub(crate) fn with_settings(mut self, settings: LaunchSettingsView) -> Self {
        self.settings = settings;
        self
    }

    pub(crate) fn with_download_sources(mut self, sources: Vec<DownloadSourceView>) -> Self {
        self.download_sources = sources;
        self
    }

    pub(crate) fn download_sources(&self) -> &[DownloadSourceView] {
        &self.download_sources
    }

    pub(crate) fn with_active_job(mut self, job: Option<ActiveJobView>) -> Self {
        self.active_job = job;
        self
    }

    pub(crate) fn active_job(&self) -> Option<ActiveJobView> {
        self.active_job
    }

    pub(crate) fn with_editing(mut self, step: Option<SetupStep>) -> Self {
        self.editing = step;
        self
    }

    pub(crate) fn editing(&self) -> Option<SetupStep> {
        self.editing
    }

    pub(crate) fn with_stop_result(mut self, result: Option<StopResultView>) -> Self {
        self.stop_result = result;
        self
    }

    pub(crate) fn stop_result(&self) -> Option<StopResultView> {
        self.stop_result
    }

    pub(crate) fn with_location(mut self, location: Option<LocationView>) -> Self {
        self.location = location;
        self
    }

    pub(crate) fn location(&self) -> Option<&LocationView> {
        self.location.as_ref()
    }

    pub(crate) fn with_location_error(mut self, code: Option<&'static str>) -> Self {
        self.location_error = code;
        self
    }

    pub(crate) fn location_error(&self) -> Option<&'static str> {
        self.location_error
    }

    pub(crate) fn with_official_launcher_unverified(mut self, unverified: bool) -> Self {
        self.official_launcher_unverified = unverified;
        self
    }

    pub(crate) fn official_launcher_unverified(&self) -> bool {
        self.official_launcher_unverified
    }

    pub(crate) fn with_game_software_rendering(mut self, software: bool) -> Self {
        self.game_software_rendering = software;
        self
    }

    pub(crate) fn game_software_rendering(&self) -> bool {
        self.game_software_rendering
    }

    pub(crate) fn with_game_language(
        mut self,
        language: Option<crate::game_language::GameLanguage>,
    ) -> Self {
        self.game_language = language;
        self
    }

    pub(crate) fn game_language(&self) -> Option<crate::game_language::GameLanguage> {
        self.game_language
    }

    pub(crate) fn game_not_english(&self) -> Option<crate::game_language::GameLanguage> {
        self.game_language.filter(|language| !language.is_english())
    }

    pub(crate) fn with_environment_ready(mut self, ready: bool) -> Self {
        self.environment_ready = ready;
        self
    }

    pub(crate) fn environment_ready(&self) -> bool {
        self.environment_ready
    }

    /// The resolved location is known to be unavailable.
    pub(crate) fn location_unavailable(&self) -> bool {
        self.location
            .as_ref()
            .is_some_and(|location| !location.available)
    }

    /// Any download source is custom (unverified), from the settings or
    /// the environment.
    pub(crate) fn custom_sources_active(&self) -> bool {
        self.download_sources
            .iter()
            .any(|source| source.badge != SourceBadgeView::BuiltInVerified)
    }

    /// Hosts of the custom D2/LoD installer sources that "Download" would
    /// use; empty when both installers come from Blizzard's built-in source.
    pub(crate) fn custom_installer_hosts(&self) -> Vec<String> {
        let mut hosts = Vec::new();
        for source in &self.download_sources {
            if matches!(
                source.artifact,
                DownloadArtifact::D2Installer | DownloadArtifact::LodInstaller
            ) && source.badge != SourceBadgeView::BuiltInVerified
            {
                let host = crate::sources::redacted_host(&source.effective_url);
                if !hosts.contains(&host) {
                    hosts.push(host);
                }
            }
        }
        hosts
    }

    pub(crate) fn with_sequence(mut self, sequence: u64) -> Self {
        self.last_event_seq = sequence;
        self
    }

    pub(crate) fn host(&self) -> HostView {
        self.host
    }

    pub(crate) fn authorization(&self) -> AuthorizationView {
        self.authorization
    }

    pub(crate) fn installer_media(&self) -> &InstallerMediaView {
        &self.installer_media
    }

    pub(crate) fn installation(&self) -> InstallationStatus {
        self.installation
    }

    pub(crate) fn update(&self) -> UpdateStatus {
        self.update
    }

    pub(crate) fn game(&self) -> GameView {
        if self.running_renderer.is_some() {
            GameView::Running
        } else {
            GameView::Idle
        }
    }

    pub(crate) fn game_notice(&self) -> Option<GameNoticeView> {
        self.game_notice
    }

    pub(crate) fn unresolved_journal(&self) -> bool {
        self.unresolved_journal
    }

    pub(crate) fn launch_preflight_passed(&self) -> bool {
        self.launch_preflight_passed
    }

    pub(crate) fn settings(&self) -> LaunchSettingsView {
        let mut settings = self.settings.clone();
        if self
            .running_renderer
            .unwrap_or_else(|| self.renderer_for_launch())
            == RendererOverride::SoftwareDirectDraw
        {
            settings.renderer = RendererPreferenceView::DirectDraw;
            settings.direct_draw_renderer = DirectDrawRendererView::Software;
        }
        settings
    }

    #[cfg(feature = "desktop-nsh")]
    pub(crate) fn recommend_software_direct_draw(&self) -> bool {
        let settings = &self.settings;
        (self.game_software_rendering || self.system.game_gl_unavailable)
            && settings.game_program() == crate::persistence::DEFAULT_GAME_PROGRAM
            && !(settings.renderer() == RendererPreferenceView::DirectDraw
                && settings.direct_draw_renderer() == DirectDrawRendererView::Software)
    }

    pub(crate) fn renderer_for_launch(&self) -> RendererOverride {
        #[cfg(feature = "desktop-nsh")]
        if self.settings.automatic_renderer && self.recommend_software_direct_draw() {
            return RendererOverride::SoftwareDirectDraw;
        }
        RendererOverride::Configured
    }

    #[cfg(test)]
    pub(crate) fn last_event_sequence(&self) -> u64 {
        self.last_event_seq
    }

    pub(crate) fn system(&self) -> &SystemContractView {
        &self.system
    }

    #[cfg(feature = "desktop-nsh")]
    pub(crate) fn game_silent_playback(&self) -> bool {
        self.system.game_silent_playback
    }

    #[cfg(all(test, feature = "desktop-nsh"))]
    pub(crate) fn with_game_silent_playback(mut self, silent: bool) -> Self {
        self.system.game_silent_playback = silent;
        self
    }

    #[cfg(feature = "desktop-nsh")]
    pub(crate) fn stock_game_gl_renderer(&self) -> Option<&str> {
        let settings = self.settings();
        (settings.game_program() == crate::persistence::DEFAULT_GAME_PROGRAM
            && (settings.renderer() == RendererPreferenceView::Glide
                || settings.direct_draw_renderer() == DirectDrawRendererView::OpenGl))
            .then_some(self.system.wine_gl_renderer.as_deref())
            .flatten()
    }

    #[cfg(any(test, feature = "desktop-nsh"))]
    pub(crate) fn evidence(&self) -> &[EvidenceView] {
        &self.evidence
    }

    pub(crate) fn operation(&self) -> Option<&OperationView> {
        self.operation.as_ref()
    }
}

/// Where Project Diablo 2's update stands on Play: offered (Update takes the
/// main button, with Play without updating), running or stopping (its figure
/// where "Ready to play" goes, Stop), stopped (Resume), failed (Try again), or
/// the check after it running.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum PlayUpdate {
    None,
    Offered,
    Running,
    Stopping,
    Stopped,
    Failed,
    /// The update finished and the check after it has not said yet.
    Rechecking,
}

/// Where the check after a finished update stands.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum Recheck {
    /// The update finished; the check after it has not shown yet.
    Waiting,
    Checking,
}

fn update_operation(snapshot: &UiSnapshot) -> Option<&OperationView> {
    snapshot
        .operation
        .as_ref()
        .filter(|operation| operation.job == Some(ActiveJobView::Update))
}

/// The check after a finished Update or Check files, from `current` (where it
/// stood after the operation `previous`) and the next snapshot. It begins
/// when the operation succeeds, runs while the check says Checking, and ends
/// once the check says anything else (Up to date, or Available again after
/// it ran: a newer update), or another operation replaces the update's.
/// Until then the snapshot's Available is the one from before the update,
/// which Play must not offer again.
pub(crate) fn recheck(
    current: Option<Recheck>,
    previous: Option<&OperationView>,
    next: &UiSnapshot,
) -> Option<Recheck> {
    let succeeded = next.operation().is_some_and(|operation| {
        matches!(
            operation.job(),
            Some(ActiveJobView::Update | ActiveJobView::InstallProjectDiablo)
        ) && operation.status() == OperationStatusView::Succeeded
    });
    if !succeeded {
        return None;
    }
    let stands = if previous != next.operation.as_ref() {
        Some(Recheck::Waiting)
    } else {
        current
    };
    match (stands, next.update) {
        (None, _) => None,
        (Some(_), UpdateStatus::Checking) => Some(Recheck::Checking),
        (Some(Recheck::Waiting), UpdateStatus::Available) => Some(Recheck::Waiting),
        _ => None,
    }
}

/// The update on Play, from the snapshot and the check after a finished one.
/// Offered only for an installed game while neither the game nor the
/// official launcher runs, and only once the check said Available: a failed
/// check never stands in Play's way.
pub(crate) fn play_update(snapshot: &UiSnapshot, recheck: Option<Recheck>) -> PlayUpdate {
    if snapshot.host != HostView::Supported
        || snapshot.installation != InstallationStatus::Ready
        || snapshot.game() == GameView::Running
        || snapshot.active_job == Some(ActiveJobView::OfficialLauncher)
    {
        return PlayUpdate::None;
    }
    let operation = update_operation(snapshot);
    if snapshot.active_job == Some(ActiveJobView::Update)
        || operation.is_some_and(|operation| !operation.status.is_terminal())
    {
        return if operation
            .is_some_and(|operation| operation.status == OperationStatusView::SafeStopping)
        {
            PlayUpdate::Stopping
        } else {
            PlayUpdate::Running
        };
    }
    if recheck.is_some() {
        return PlayUpdate::Rechecking;
    }
    if snapshot.update != UpdateStatus::Available {
        return PlayUpdate::None;
    }
    match operation.map(|operation| operation.status) {
        Some(OperationStatusView::Failed | OperationStatusView::Indeterminate) => {
            PlayUpdate::Failed
        }
        Some(OperationStatusView::Cancelled) => PlayUpdate::Stopped,
        _ => PlayUpdate::Offered,
    }
}

/// The one line of facts under Play: the renderer the next launch uses, the
/// graphics card the launcher's window runs on, and Project Diablo 2's
/// update state once checked. Only what is known.
pub(crate) fn play_facts(snapshot: &UiSnapshot, gpu: Option<&str>) -> Vec<String> {
    let mut facts = vec![
        match snapshot.settings().renderer() {
            RendererPreferenceView::Glide => "Glide",
            RendererPreferenceView::DirectDraw => "DirectDraw",
        }
        .to_owned(),
    ];
    if let Some(gpu) = gpu.map(str::trim).filter(|gpu| !gpu.is_empty()) {
        facts.push(gpu.to_owned());
    }
    match snapshot.update {
        UpdateStatus::UpToDate => facts.push("Up to date".to_owned()),
        UpdateStatus::Available => facts.push("Update available".to_owned()),
        UpdateStatus::Checking => facts.push("Checking for updates".to_owned()),
        UpdateStatus::CheckFailed => facts.push("Update check failed".to_owned()),
        UpdateStatus::Unknown => {}
    }
    facts
}

/// Whether the official PD2 launcher fallback can open now, mirroring the
/// coordinator's guard: an installed game (Ready, or only the client out of
/// date) with nothing else running.
pub(crate) fn official_launcher_available(snapshot: &UiSnapshot) -> bool {
    snapshot.host == HostView::Supported
        && matches!(
            snapshot.installation,
            InstallationStatus::Ready | InstallationStatus::NeedsClient
        )
        && snapshot.game() == GameView::Idle
        && !snapshot
            .operation
            .as_ref()
            .is_some_and(OperationView::owns_mutation)
        && !snapshot.unresolved_journal
}

/// What unattended mode does now about its after-Ready request.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum AfterReadyStep {
    Wait,
    LaunchGame,
    /// The same intent the Open official PD2 launcher button emits.
    OpenOfficialLauncher,
    /// An unverified official launcher needs the user's confirmation,
    /// which has no unattended form: the run ends without opening it.
    RefuseUnverifiedOfficialLauncher,
}

pub(crate) fn after_ready_step(after_ready: AfterReady, snapshot: &UiSnapshot) -> AfterReadyStep {
    let ready = snapshot.installation() == InstallationStatus::Ready
        && snapshot.launch_preflight_passed()
        && snapshot.game() == GameView::Idle
        && !snapshot.unresolved_journal()
        && !snapshot
            .operation
            .as_ref()
            .is_some_and(OperationView::owns_mutation);
    match after_ready {
        AfterReady::LaunchGame if ready => AfterReadyStep::LaunchGame,
        AfterReady::OpenOfficialLauncher if ready && official_launcher_available(snapshot) => {
            if snapshot.official_launcher_unverified() {
                AfterReadyStep::RefuseUnverifiedOfficialLauncher
            } else {
                AfterReadyStep::OpenOfficialLauncher
            }
        }
        _ => AfterReadyStep::Wait,
    }
}

/// Whether a confirmed Start over may run now, mirroring the coordinator's
/// guard.
pub(crate) fn start_over_available(snapshot: &UiSnapshot) -> bool {
    snapshot.host == HostView::Supported
        && snapshot.game() == GameView::Idle
        && !snapshot
            .operation
            .as_ref()
            .is_some_and(OperationView::owns_mutation)
        && !snapshot.unresolved_journal
        && snapshot.installation != InstallationStatus::RepairRequired
}

/// The code of the service failure a Launcher-internal problem left: the
/// service could not start, or could not establish evidence (fail-closed).
/// It is never a missing system package.
pub(crate) fn service_failure(snapshot: &UiSnapshot) -> Option<&'static str> {
    if snapshot.location_unavailable() || snapshot.game_folder_unavailable() {
        // An unreachable install location or game folder has its own view
        // and Check again.
        return None;
    }
    snapshot
        .operation
        .as_ref()
        .filter(|operation| {
            operation.phase == OperationPhase::HostAudit
                && operation.status == OperationStatusView::Failed
        })
        .and_then(OperationView::failure)
}

/// The installation lease is held by something still running, in words the
/// player can act on (headline, detail). `None` for any other failure.
pub(crate) fn installation_busy_message(code: &str) -> Option<(&'static str, &'static str)> {
    match code {
        "game-still-running" => Some((
            "Project Diablo 2 is still running",
            "The game or the official PD2 launcher from an earlier session is still open. Close it, then choose Check again.",
        )),
        "installation-in-use" => Some((
            "The installation is in use",
            "Another PD2 Launcher, or a program the game opened, is using the installation. Close it, then choose Check again.",
        )),
        _ => None,
    }
}

/// The service thread itself could not start: nothing can retry it.
pub(crate) const SERVICE_RUNTIME_UNAVAILABLE: &str = "service-runtime-unavailable";

/// Whether checking again can help: not when the service or its production
/// services never started in this process.
pub(crate) fn service_failure_retryable(code: &str) -> bool {
    !matches!(
        code,
        SERVICE_RUNTIME_UNAVAILABLE | "production-services-unavailable"
    )
}

/// What a result card offers besides dismissing it.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum ResultNextStep {
    /// Run the same work again (the action bar's own button).
    TryAgain,
    OpenDiagnostics,
    StartOver,
}

/// The last operation that did not succeed, in plain words, until it is
/// dismissed or new work starts.
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct ResultCardView {
    pub(crate) title: &'static str,
    pub(crate) message: Cow<'static, str>,
    pub(crate) next: Option<ResultNextStep>,
}

/// The card for a CD key that failed the installers' own check before any
/// installer ran.
fn key_card(code: &str) -> Option<ResultCardView> {
    let (title, message) = match code {
        "base-game-key-wrong-length" => (
            "The Diablo II CD key is not right",
            "Diablo II CD keys have 26 letters and numbers. Check the Diablo II CD key and try again.",
        ),
        "expansion-key-wrong-length" => (
            "The Lord of Destruction CD key is not right",
            "Lord of Destruction CD keys have 26 letters and numbers. Check the Lord of Destruction CD key and try again.",
        ),
        "base-game-key-16-characters" => (
            "The Diablo II CD key is not right",
            "This is a 16-character Diablo II CD key. Blizzard's installers take only 26-character keys: your Blizzard account shows the 26-character key for it.",
        ),
        "expansion-key-16-characters" => (
            "The Lord of Destruction CD key is not right",
            "This is a 16-character Lord of Destruction CD key. Blizzard's installers take only 26-character keys: your Blizzard account shows the 26-character key for it.",
        ),
        "base-game-key-invalid-character" => (
            "The Diablo II CD key is not right",
            "The Diablo II CD key has a letter or number that CD keys do not use. Keys use 2 4 6 7 8 9 and B C D E F G H J K M N P R T V W X Y Z. Check it and try again.",
        ),
        "expansion-key-invalid-character" => (
            "The Lord of Destruction CD key is not right",
            "The Lord of Destruction CD key has a letter or number that CD keys do not use. Keys use 2 4 6 7 8 9 and B C D E F G H J K M N P R T V W X Y Z. Check it and try again.",
        ),
        "base-game-key-is-expansion-key" => (
            "The Diablo II CD key is not right",
            "This is the Lord of Destruction CD key. Type the Diablo II CD key in the Diablo II field.",
        ),
        "expansion-key-is-base-game-key" => (
            "The Lord of Destruction CD key is not right",
            "This is the Diablo II CD key. Type the Lord of Destruction CD key in the Lord of Destruction field.",
        ),
        "base-game-key-not-valid" => (
            "The Diablo II CD key is not right",
            "The Diablo II CD key is not valid: Blizzard's installer would refuse it. Check the Diablo II CD key and try again.",
        ),
        "expansion-key-not-valid" => (
            "The Lord of Destruction CD key is not right",
            "The Lord of Destruction CD key is not valid: Blizzard's installer would refuse it. Check the Lord of Destruction CD key and try again.",
        ),
        _ => return None,
    };
    Some(ResultCardView {
        title,
        message: Cow::Borrowed(message),
        next: Some(ResultNextStep::TryAgain),
    })
}

pub(crate) fn result_card(snapshot: &UiSnapshot) -> Option<ResultCardView> {
    let operation = snapshot.operation.as_ref()?;
    if !matches!(
        operation.status,
        OperationStatusView::Failed
            | OperationStatusView::Cancelled
            | OperationStatusView::Indeterminate
    ) || service_failure(snapshot).is_some()
        || operation.phase == OperationPhase::HostAudit
    {
        return None;
    }
    // A user-requested install stop has its own card of what was kept.
    if operation.status == OperationStatusView::Cancelled && snapshot.stop_result.is_some() {
        return None;
    }
    let card = |title, message, next| {
        Some(ResultCardView {
            title,
            message: Cow::Borrowed(message),
            next,
        })
    };
    use ResultNextStep::{OpenDiagnostics, StartOver, TryAgain};
    if operation.status == OperationStatusView::Indeterminate {
        return card(
            "The launcher couldn't confirm a safe stop",
            "Nothing will be guessed or deleted. Open Diagnostics and choose Save logs to ask for help.",
            Some(OpenDiagnostics),
        );
    }
    if operation.phase == OperationPhase::GameExecution {
        if operation.failure == Some(crate::save_keeper::SAVES_UNAVAILABLE) {
            return card("The game didn't start", SAVES_UNAVAILABLE, None);
        }
        if operation.failure == Some("prefix-x11-glx-configuration-failed") {
            return card(
                "The game didn't start",
                "Wine couldn't save the game's X11 graphics setting. Open Diagnostics to save a report.",
                Some(OpenDiagnostics),
            );
        }
        return card("The game didn't start", PLAY_FAILED, None);
    }
    if operation.status == OperationStatusView::Cancelled {
        return match operation.job {
            Some(ActiveJobView::Download) => card(
                "Download stopped",
                "Everything already downloaded is kept. Download again to continue where it stopped.",
                None,
            ),
            Some(ActiveJobView::InstallBaseGame | ActiveJobView::InstallProjectDiablo) => card(
                "Installation stopped",
                "Your downloads are kept. Continue whenever you're ready.",
                None,
            ),
            Some(ActiveJobView::Update) => card(
                "Update stopped",
                "The update stopped at a safe point. You can update again later.",
                None,
            ),
            _ => card("Stopped", "The task stopped at a safe point.", None),
        };
    }
    let stopped = |message| card("Installation stopped", message, Some(TryAgain));
    if let Some(key_card) = key_card(operation.failure.unwrap_or_default()) {
        return Some(key_card);
    }
    match operation.failure.unwrap_or_default() {
        "base-game-key-rejected" => card(
            "Diablo II's installer rejected the CD key",
            "Diablo II's installer rejected the CD key. Check the Diablo II CD key and try again. Your downloads are kept.",
            Some(TryAgain),
        ),
        "expansion-key-rejected" => card(
            "Lord of Destruction's installer rejected the CD key",
            "Lord of Destruction's installer rejected the CD key. Check the Lord of Destruction CD key and try again. Diablo II and your downloads are kept.",
            Some(TryAgain),
        ),
        "base-game-installer-error" => card(
            "Diablo II's installer stopped with an error",
            "Diablo II's installer showed an error and stopped. Check the Diablo II CD key and try again. Your downloads are kept. If it happens again, open Diagnostics and choose Save logs to ask for help.",
            Some(TryAgain),
        ),
        "expansion-installer-error" => card(
            "Lord of Destruction's installer stopped with an error",
            "Lord of Destruction's installer showed an error and stopped. Check the Lord of Destruction CD key and try again. Diablo II and your downloads are kept. If it happens again, open Diagnostics and choose Save logs to ask for help.",
            Some(TryAgain),
        ),
        "base-game-installer-menu" | "expansion-installer-menu" => card(
            "Blizzard's installer opened its menu",
            "Blizzard's installer opened its menu instead of installing. Try again, or choose Download from Blizzard.",
            Some(TryAgain),
        ),
        "base-game-install-failed" => stopped(
            "Installation stopped while installing Diablo II. Your downloads are kept. Try again, or open Diagnostics and choose Save logs to ask for help.",
        ),
        "expansion-install-failed" => stopped(
            "Installation stopped while installing Lord of Destruction. Diablo II and your downloads are kept. Try again, or open Diagnostics and choose Save logs to ask for help.",
        ),
        "runtime-setup-failed" => stopped(
            "Installation stopped while setting up the game environment. Your downloads are kept. Try again, or open Diagnostics and choose Save logs to ask for help.",
        ),
        "client-install-failed" => stopped(
            "Installation stopped while installing Project Diablo 2. Your downloads are kept. Try again, or open Diagnostics and choose Save logs to ask for help.",
        ),
        "installer-download-failed" => card(
            "Download didn't finish",
            "Blizzard's downloader couldn't be downloaded. Check your internet connection and try again. Anything already downloaded is kept.",
            Some(TryAgain),
        ),
        "installer-download-stalled" => card(
            "Download didn't finish",
            "Blizzard's download got no new data for a minute. Check your internet connection and try again. Anything already downloaded is kept.",
            Some(TryAgain),
        ),
        "installer-downloader-error" => card(
            "Blizzard's downloader showed an error",
            "Try again. If it happens again, open Diagnostics and choose Save logs to ask for help; the report has the downloader's message.",
            Some(TryAgain),
        ),
        "installer-download-incomplete" => card(
            "Download didn't finish",
            "Blizzard's downloader stopped before the download was complete. Try again, or open Diagnostics and choose Save logs to ask for help.",
            Some(TryAgain),
        ),
        "installer-download-rejected" => card(
            "The downloaded files didn't pass the check",
            "The files from Blizzard's downloader aren't the expected Diablo II files. Try again, or open Diagnostics and choose Save logs to ask for help.",
            Some(TryAgain),
        ),
        "installer-downloader-failed" => card(
            "Download didn't finish",
            "Blizzard's downloader stopped unexpectedly. Try again, or open Diagnostics and choose Save logs to ask for help.",
            Some(TryAgain),
        ),
        "installer-payload-store-failed" => card(
            "Download didn't finish",
            "Blizzard's download finished, but its files couldn't be stored. Check that the install location has free space and try again.",
            Some(TryAgain),
        ),
        "direct-download-refused" => card(
            "Download didn't finish",
            "Blizzard's server refused the download. Try again later. Anything already downloaded is kept.",
            Some(TryAgain),
        ),
        "direct-download-incomplete" => card(
            "Download didn't finish",
            "Some parts of the download didn't arrive. Check your internet connection and try again. Anything already downloaded is kept.",
            Some(TryAgain),
        ),
        "direct-download-mismatch" => card(
            "The downloaded files didn't pass the check",
            "Blizzard's download isn't the expected Diablo II files. Try again, or open Diagnostics and choose Save logs to ask for help.",
            Some(TryAgain),
        ),
        "download-failed" => card(
            "Download didn't finish",
            "A download didn't finish. Check your internet connection and try again. Anything already downloaded is kept.",
            Some(TryAgain),
        ),
        "download-cache-unusable" => card(
            "The download cache can't be used",
            "Nothing was downloaded: the launcher's download cache has files or state it can't account for, for example a launcher folder copied from another computer while it was busy. Delete the cache folder inside the install location (by default ~/.pd2launcher/game/cache) and try again; everything is downloaded again.",
            Some(TryAgain),
        ),
        "client-download-failed" => card(
            "Download didn't finish",
            "Project Diablo 2's files couldn't all be downloaded. Check your internet connection and try again. Anything already downloaded is kept.",
            Some(TryAgain),
        ),
        "downloads-required" => card(
            "Something needs downloading first",
            "A file the install needs isn't in the verified downloads anymore. Go back to Download and download again; anything still there is kept.",
            None,
        ),
        "import-failed" => card(
            "Your Diablo II couldn't be set up",
            "Copying or linking your Diablo II stopped part way. Your own folder was not changed. Start over and try again, or open Diagnostics and choose Save logs.",
            Some(StartOver),
        ),
        "import-copy-failed" => card(
            "Your Diablo II couldn't be copied",
            "Check that the selected folder is readable and the install location is writable, then try again.",
            Some(TryAgain),
        ),
        "import-destination-occupied" => card(
            "The managed Diablo II folder already contains files",
            "Choose Start over to back up saved characters and clear the managed installation before importing again.",
            Some(StartOver),
        ),
        "import-copy-space" | "import-copy-space-interrupted" => {
            let retry_safe = operation.failure == Some("import-copy-space");
            Some(ResultCardView {
                title: "The install location needs more space",
                message: Cow::Owned(import_space_message(
                    operation.import_space,
                    snapshot.location(),
                    retry_safe,
                )),
                next: Some(if retry_safe { TryAgain } else { StartOver }),
            })
        }
        "existing-install-invalid" => card(
            "Your Diablo II can't be used anymore",
            "The folder changed since you chose it and is no longer a complete Diablo II and Lord of Destruction. Choose it again in Location & installers to see why.",
            None,
        ),
        "base-game-required" => card(
            "Diablo II isn't installed yet",
            "Install Diablo II first; Project Diablo 2 is installed on top of it.",
            None,
        ),
        "game-folder-unavailable" => card(
            "Your Diablo II folder can't be reached",
            "The folder the launcher uses where it is was moved, removed, or can't be read. Reconnect or put it back, then check again.",
            None,
        ),
        "saves-unavailable" => card("The official launcher didn't open", SAVES_UNAVAILABLE, None),
        "saves-not-kept" => card(
            "Start over didn't run",
            "Your characters couldn't be moved to their own folder first, so nothing was removed. Check that your home folder has free space, then try again.",
            None,
        ),
        "stage-interrupted" => card(
            "The installation was interrupted",
            "A step stopped part way, so it has to start over. Your downloads are kept.",
            Some(StartOver),
        ),
        "official-launcher-missing" => card(
            "The official launcher isn't in your game folder",
            "ProjectD2\\PD2Launcher.exe is missing. If you chose an existing Diablo II folder, check that it is complete, with the ProjectD2 folder, then choose it again.",
            None,
        ),
        "official-launcher-confirmation-required" => card(
            "The official launcher wasn't opened",
            "PD2Launcher.exe isn't verified, so running it needs your confirmation. Nothing was changed.",
            None,
        ),
        "official-client-not-reconciled" => card(
            "The official launcher's update wasn't accepted",
            "The official launcher closed, but the game update it made couldn't be checked. Open Diagnostics to see what was found.",
            Some(OpenDiagnostics),
        ),
        "safe-stop-unrecorded" => card(
            "The stop request didn't go through",
            "The task is still running. Try stopping it again in a moment.",
            None,
        ),
        _ => match operation.job {
            Some(ActiveJobView::Download) => card(
                "Download didn't finish",
                "The download stopped. Anything already downloaded is kept. Try again, or open Diagnostics and choose Save logs to ask for help.",
                Some(TryAgain),
            ),
            Some(ActiveJobView::InstallBaseGame | ActiveJobView::InstallProjectDiablo) => stopped(
                "Installation stopped. Your downloads are kept. Try again, or open Diagnostics and choose Save logs to ask for help.",
            ),
            Some(ActiveJobView::Update) => card(
                "The update didn't finish",
                "Try again, or open Diagnostics and choose Save logs to ask for help.",
                Some(TryAgain),
            ),
            Some(ActiveJobView::Relocation) => card(
                "The install location wasn't changed",
                "Nothing was moved. Open the Setup step to see why.",
                None,
            ),
            Some(ActiveJobView::Reset) => card(
                "Start over didn't finish",
                "Open Diagnostics and choose Save logs to ask for help.",
                Some(OpenDiagnostics),
            ),
            _ => card(
                "Something went wrong",
                "The task stopped at a safe point. Try again, or open Diagnostics and choose Save logs to ask for help.",
                Some(OpenDiagnostics),
            ),
        },
    }
}

/// A byte count in decimal units, as download sizes are advertised.
pub(crate) fn human_bytes(bytes: u64) -> String {
    const UNITS: [(&str, f64); 3] = [("GB", 1e9), ("MB", 1e6), ("KB", 1e3)];
    UNITS
        .iter()
        .find(|(_, size)| bytes as f64 >= *size)
        .map_or_else(
            || format!("{bytes} bytes"),
            |(unit, size)| format!("{:.1} {unit}", bytes as f64 / size),
        )
}

fn import_space_message(
    space: Option<ImportSpace>,
    location: Option<&LocationView>,
    retry_safe: bool,
) -> String {
    use std::fmt::Write as _;
    let mut message = String::new();
    if let Some(space) = space {
        let _ = write!(
            message,
            "Your Diablo II folder contains {} to copy. ",
            human_bytes(space.source_bytes)
        );
        if let Some(available) = space.available_bytes {
            let _ = write!(
                message,
                "The install location reported {} free. ",
                human_bytes(available)
            );
        }
    }
    if let Some(location) = location {
        let _ = write!(
            message,
            "Free space on the drive containing {}, ",
            location.path.display()
        );
    } else {
        message.push_str("Free space at the install location, ");
    }
    message.push_str(if retry_safe {
        "then try again."
    } else {
        "then choose Start over and retry the import."
    });
    message
}

/// A remaining time, rounded up to whole minutes.
pub(crate) fn human_duration(seconds: u64) -> String {
    let minutes = seconds.div_ceil(60);
    match minutes {
        0 | 1 if seconds < 60 => "less than a minute".to_owned(),
        1 => "1 minute".to_owned(),
        2..=89 => format!("{minutes} minutes"),
        _ => {
            let (hours, rest) = (minutes / 60, minutes % 60);
            let hours = if hours == 1 {
                "1 hour".to_owned()
            } else {
                format!("{hours} hours")
            };
            match rest {
                0 => hours,
                1 => format!("{hours} 1 minute"),
                rest => format!("{hours} {rest} minutes"),
            }
        }
    }
}

/// Why Play did not start, and what to try next.
pub(crate) const PLAY_FAILED: &str = "The game didn't start. Try Play again; if it keeps failing, switch Graphics to DirectDraw in Settings or save a report from Diagnostics.";

/// Why the game did not start after a keep left the game folder without a
/// way to the characters (`saves-unavailable`).
const SAVES_UNAVAILABLE: &str = "The game wouldn't have found your characters: their folder couldn't be connected to the game folder. Check that your home folder has free space, then try again.";

/// The setup step indicated by the service's installation evidence.
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub(crate) enum SetupStep {
    Device,
    /// Install location and how to get the game.
    Setup,
    /// Download and verify everything.
    Download,
    /// Install (or import) Diablo II, with the CD keys when needed.
    InstallD2,
    InstallPd2,
    Play,
}

/// The step the installation stands at, from the service's evidence: the
/// first step whose result is not there yet.
pub(crate) fn standing_step(snapshot: &UiSnapshot) -> SetupStep {
    if snapshot.host != HostView::Supported {
        return SetupStep::Device;
    }
    match snapshot.installation {
        // Start over is offered at Install Diablo II, even when the
        // interruption came before the downloads were complete (the
        // Download step's prefix setup).
        InstallationStatus::StageInterrupted(_) => SetupStep::InstallD2,
        InstallationStatus::NeedsBaseGame
        | InstallationStatus::NeedsExpansion
        | InstallationStatus::RepairRequired
        | InstallationStatus::Indeterminate => {
            if snapshot.downloads_ready() {
                SetupStep::InstallD2
            } else {
                SetupStep::Download
            }
        }
        InstallationStatus::NeedsClient | InstallationStatus::NeedsRuntime => SetupStep::InstallPd2,
        InstallationStatus::Ready => SetupStep::Play,
    }
}

/// The step a running setup job belongs to.
pub(crate) fn running_step(snapshot: &UiSnapshot) -> Option<SetupStep> {
    let running = snapshot
        .operation
        .as_ref()
        .is_some_and(OperationView::owns_mutation);
    match snapshot.active_job.filter(|_| running)? {
        ActiveJobView::Download => Some(SetupStep::Download),
        ActiveJobView::InstallBaseGame => Some(SetupStep::InstallD2),
        ActiveJobView::InstallProjectDiablo => Some(SetupStep::InstallPd2),
        _ => None,
    }
}

/// One thing step 3 downloads (or sets up), in the order the Download job
/// gets to it.
#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub(crate) enum DownloadItem {
    /// Wine and the Windows components it installs.
    Windows,
    /// The game environment, set up for Blizzard's downloader, which runs
    /// in it.
    Environment,
    /// Diablo II and Lord of Destruction: Blizzard's installers.
    Diablo,
    /// Project Diablo 2's installer and game files.
    ProjectDiablo,
}

impl DownloadItem {
    /// The item a Download job's phase works on. Checking what was
    /// downloaded comes last, with Project Diablo 2's files.
    const fn for_phase(phase: OperationPhase) -> Option<Self> {
        match phase {
            OperationPhase::RuntimeAcquisition => Some(Self::Windows),
            OperationPhase::PrefixInitialization => Some(Self::Environment),
            OperationPhase::BaseGameDownload | OperationPhase::ExpansionDownload => {
                Some(Self::Diablo)
            }
            OperationPhase::ClientDownload | OperationPhase::Verification => {
                Some(Self::ProjectDiablo)
            }
            _ => None,
        }
    }
}

/// How one Download item stands.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum DownloadItemState {
    Waiting,
    Running,
    Done,
    /// Nothing to download: the player's own Diablo II.
    NotNeeded,
}

/// One row of step 3's list: the item, how it stands, and one line.
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct DownloadRowView {
    pub(crate) item: DownloadItem,
    pub(crate) label: &'static str,
    pub(crate) detail: String,
    pub(crate) state: DownloadItemState,
}

/// What step 3 downloads, each with its own state: waiting before the
/// Download starts, done up to the item the running job works on, and all
/// done once the downloads are verified. The game environment is listed
/// only when Blizzard's downloader runs, and is done once set up.
pub(crate) fn download_rows(snapshot: &UiSnapshot) -> Vec<DownloadRowView> {
    let media = &snapshot.installer_media;
    let imports_client = imports_client_without_download(snapshot);
    let done = standing_step(snapshot) > SetupStep::Download;
    let running = (running_step(snapshot) == Some(SetupStep::Download))
        .then_some(snapshot.operation.as_ref())
        .flatten();
    let at = running.and_then(|operation| DownloadItem::for_phase(operation.phase));
    let blizzard_downloader = snapshot.settings.install_source() == InstallSourceView::Official
        && *media == InstallerMediaView::BlizzardDownload
        && snapshot.custom_installer_hosts().is_empty()
        && matches!(
            snapshot.installation,
            InstallationStatus::NeedsBaseGame | InstallationStatus::NeedsExpansion
        );
    let (diablo, diablo_detail) = match media {
        InstallerMediaView::Existing(existing) => (
            "Diablo II",
            format!(
                "Not needed: you're using your own at {}",
                existing.path.display()
            ),
        ),
        InstallerMediaView::Validated(path) => (
            "Diablo II and Lord of Destruction",
            format!("From your installer files in {}", path.display()),
        ),
        _ if !snapshot.custom_installer_hosts().is_empty() => (
            "Diablo II and Lord of Destruction",
            "From your custom sources (unverified)".to_owned(),
        ),
        _ => (
            "Diablo II and Lord of Destruction",
            "From Blizzard, about 2.1 GB · the longest part".to_owned(),
        ),
    };
    let mut items = vec![(
        DownloadItem::Windows,
        "Windows support",
        "What Windows programs need, with web components and .NET, about 0.4 GB".to_owned(),
    )];
    if blizzard_downloader {
        items.push((
            DownloadItem::Environment,
            "The game environment",
            "Set up first, since Blizzard's downloader runs in it".to_owned(),
        ));
    }
    items.push((DownloadItem::Diablo, diablo, diablo_detail));
    items.push((
        DownloadItem::ProjectDiablo,
        "Project Diablo 2",
        if imports_client {
            "From your selected folder"
        } else {
            "Its installer and game files, about 0.3 GB"
        }
        .to_owned(),
    ));
    items
        .into_iter()
        .map(|(item, label, waiting)| {
            let state = if (item == DownloadItem::Diablo && media.existing().is_some())
                || (item == DownloadItem::ProjectDiablo && imports_client)
            {
                DownloadItemState::NotNeeded
            } else if done
                || at.is_some_and(|at| item < at)
                || (item == DownloadItem::Environment && snapshot.environment_ready)
            {
                DownloadItemState::Done
            } else if at == Some(item) {
                DownloadItemState::Running
            } else {
                DownloadItemState::Waiting
            };
            let detail = match state {
                DownloadItemState::Waiting | DownloadItemState::NotNeeded => waiting,
                DownloadItemState::Done if item == DownloadItem::Environment => "Set up".to_owned(),
                DownloadItemState::Done => "Downloaded and checked".to_owned(),
                DownloadItemState::Running => match item {
                    DownloadItem::Environment => running
                        .and_then(OperationView::environment_line)
                        .unwrap_or_else(|| "Setting up…".to_owned()),
                    DownloadItem::Diablo if matches!(media, InstallerMediaView::Validated(_)) => {
                        "Copying from your installer files…".to_owned()
                    }
                    DownloadItem::ProjectDiablo
                        if running.is_some_and(|operation| {
                            operation.phase == OperationPhase::Verification
                        }) =>
                    {
                        "Checking the downloads…".to_owned()
                    }
                    _ => "Downloading…".to_owned(),
                },
            };
            DownloadRowView {
                item,
                label,
                detail,
                state,
            }
        })
        .collect()
}

fn imports_client_without_download(snapshot: &UiSnapshot) -> bool {
    crate::runtime::portable_desktop()
        && snapshot
            .installer_media
            .existing()
            .is_some_and(|existing| existing.project_diablo && existing.problem.is_none())
}

/// The game folder the player's files are in (saved characters, loot
/// filters, Project Diablo 2's settings), once Diablo II is installed: the
/// Diablo II folder used where it is, or the one in the launcher's game
/// environment. `None` while it isn't installed or can't be reached.
pub(crate) fn game_files_folder(snapshot: &UiSnapshot) -> Option<PathBuf> {
    if !matches!(
        snapshot.installation,
        InstallationStatus::NeedsClient
            | InstallationStatus::NeedsRuntime
            | InstallationStatus::Ready
    ) || snapshot.host != HostView::Supported
    {
        return None;
    }
    match &snapshot.game_folder {
        Some(folder) => folder.available.then(|| folder.path.clone()),
        None => snapshot
            .location
            .as_ref()
            .filter(|location| location.available)
            .map(|location| location.path.join(crate::game_folder::GAME_RELATIVE)),
    }
}

/// One row of Repair: what it is about, how it stands, and its tone.
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct RepairRowView {
    pub(crate) label: &'static str,
    pub(crate) detail: &'static str,
    pub(crate) tone: EvidenceTone,
}

/// Repair's rows, as the last check found the installation: the games, the
/// updates, and this computer.
pub(crate) fn repair_rows(snapshot: &UiSnapshot) -> Vec<RepairRowView> {
    let checking = snapshot.host == HostView::Checking
        || snapshot.operation.as_ref().is_some_and(|operation| {
            operation.phase == OperationPhase::HostAudit && !operation.status.is_terminal()
        });
    let (installation, tone) = if snapshot.game_folder_unavailable() {
        (
            "The Diablo II folder it uses where it is can't be reached: put it back and check again, or start over",
            EvidenceTone::Failure,
        )
    } else if checking {
        ("Checking…", EvidenceTone::Working)
    } else {
        match snapshot.installation {
            InstallationStatus::Ready => ("Installed and checked", EvidenceTone::Verified),
            InstallationStatus::RepairRequired => (
                "Unfinished work was recorded: Check again finishes or undoes it",
                EvidenceTone::Advisory,
            ),
            InstallationStatus::Indeterminate => (
                "The launcher can't tell what's installed: open Diagnostics, or start over",
                EvidenceTone::Failure,
            ),
            InstallationStatus::StageInterrupted(_) => (
                "An install step was interrupted: Start over resolves it",
                EvidenceTone::Failure,
            ),
            InstallationStatus::NeedsBaseGame
            | InstallationStatus::NeedsExpansion
            | InstallationStatus::NeedsClient
            | InstallationStatus::NeedsRuntime => (
                "Not completely installed: Continue installation goes on where it stopped",
                EvidenceTone::Advisory,
            ),
        }
    };
    let (update, update_tone) = match snapshot.update {
        UpdateStatus::UpToDate => ("Up to date", EvidenceTone::Verified),
        UpdateStatus::Available => ("An update is available", EvidenceTone::Advisory),
        UpdateStatus::Checking => ("Checking for updates…", EvidenceTone::Working),
        UpdateStatus::CheckFailed => ("The update check failed", EvidenceTone::Advisory),
        UpdateStatus::Unknown => ("Not checked yet", EvidenceTone::Working),
    };
    let (host, host_tone) = match snapshot.host {
        HostView::Supported => ("Ready for the game", EvidenceTone::Verified),
        HostView::Checking => ("Checking…", EvidenceTone::Working),
        HostView::Unsupported if service_failure(snapshot).is_some() => (
            "The launcher couldn't check it: open Diagnostics",
            EvidenceTone::Failure,
        ),
        HostView::Unsupported => (
            "Something the game needs is missing: Check again once it's installed",
            EvidenceTone::Failure,
        ),
    };
    vec![
        RepairRowView {
            label: "Diablo II, Lord of Destruction and Project Diablo 2",
            detail: installation,
            tone,
        },
        RepairRowView {
            label: "Project Diablo 2 updates",
            detail: update,
            tone: update_tone,
        },
        RepairRowView {
            label: "This computer",
            detail: host,
            tone: host_tone,
        },
    ]
}

/// Whether Repair's Check again can run now: nothing else runs and the
/// game is closed, as the service requires.
pub(crate) fn check_again_available(snapshot: &UiSnapshot) -> bool {
    snapshot.game() == GameView::Idle
        && !snapshot
            .operation
            .as_ref()
            .is_some_and(|operation| !operation.status.is_terminal())
}

/// Settings → About: this launcher's version, with the commit it was built
/// from when its build says (the release and package builds do).
pub(crate) fn about_version() -> String {
    let version = crate::product::PRODUCT.version();
    match option_env!("PD2_LAUNCHER_COMMIT").filter(|commit| !commit.is_empty()) {
        Some(commit) => format!(
            "{version} ({})",
            commit.chars().take(12).collect::<String>()
        ),
        None => version.to_owned(),
    }
}

/// Why a step cannot be changed right now.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum StepLock {
    HostNotReady,
    GameRunning,
    OfficialLauncherOpen,
    WorkRunning,
    RepairPending,
}

/// What the user may do with one setup step now. This is the only source
/// of truth for the clickable Setup rows; the coordinator applies the same
/// guards to the intents a row emits.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum StepAffordance {
    Locked(StepLock),
    /// Open the step's editor; nothing is running.
    Change,
    /// An install is running: stop it at a safe point, then open the editor.
    StopAndChange,
    /// The step was interrupted and can only be started over (confirmed).
    ResetAvailable,
    /// Nothing to change for this step.
    None,
}

/// The outcome of a user-requested install stop, from the fresh audit that
/// followed it.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) struct StopResultView {
    installation: InstallationStatus,
    recovery: bool,
}

impl StopResultView {
    pub(crate) const fn new(installation: InstallationStatus, recovery: bool) -> Self {
        Self {
            installation,
            recovery,
        }
    }

    /// The installation the audit after the stop found.
    pub(crate) const fn installation(self) -> InstallationStatus {
        self.installation
    }

    /// The audit could not establish one outcome: only Diagnostics (and a
    /// confirmed Start over) remain.
    pub(crate) const fn needs_recovery(self) -> bool {
        self.recovery
    }
}

pub(crate) fn step_affordance(snapshot: &UiSnapshot, step: SetupStep) -> StepAffordance {
    if !matches!(step, SetupStep::Setup | SetupStep::InstallD2) {
        return StepAffordance::None;
    }
    if snapshot.host != HostView::Supported {
        return StepAffordance::Locked(StepLock::HostNotReady);
    }
    if snapshot.game() == GameView::Running {
        return StepAffordance::Locked(StepLock::GameRunning);
    }
    let mutation_active = snapshot
        .operation
        .as_ref()
        .is_some_and(OperationView::owns_mutation);
    match snapshot.active_job {
        Some(ActiveJobView::OfficialLauncher) => {
            return StepAffordance::Locked(StepLock::OfficialLauncherOpen);
        }
        // The installer choice is what Download and Install Diablo II use:
        // it changes only once they stopped.
        Some(ActiveJobView::Download | ActiveJobView::InstallBaseGame) if mutation_active => {
            return match step {
                SetupStep::Setup => StepAffordance::StopAndChange,
                _ => StepAffordance::Locked(StepLock::WorkRunning),
            };
        }
        Some(_) => return StepAffordance::Locked(StepLock::WorkRunning),
        None if mutation_active => return StepAffordance::Locked(StepLock::WorkRunning),
        None => {}
    }
    if snapshot.unresolved_journal || snapshot.installation == InstallationStatus::RepairRequired {
        return StepAffordance::Locked(StepLock::RepairPending);
    }
    match step {
        SetupStep::Setup => StepAffordance::Change,
        SetupStep::InstallD2
            if matches!(
                snapshot.installation,
                InstallationStatus::StageInterrupted(_)
            ) =>
        {
            StepAffordance::ResetAvailable
        }
        _ => StepAffordance::None,
    }
}

/// The evidence row the service publishes for the launcher's own Wine
/// prefix. A verified prefix means an earlier install already started.
pub(crate) const PREFIX_EVIDENCE_LABEL: &str = "Managed prefix";

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) enum DomainEvent {
    FullSnapshot(Box<UiSnapshot>),
    HostChanged(HostView),
    AuthorizationChanged(AuthorizationView),
    InstallerMediaChanged(InstallerMediaView),
    InstallerMediaRejected(Option<&'static str>),
    InstallationChanged(InstallationStatus),
    UpdateChanged(UpdateStatus),
    OperationChanged(Option<OperationView>),
    GameChanged(Option<RendererOverride>),
    GameNoticeChanged(Option<GameNoticeView>),
    JournalChanged(bool),
    LaunchPreflightChanged(bool),
    EvidenceChanged(Vec<EvidenceView>),
    SystemContractChanged(SystemContractView),
    SettingsChanged(LaunchSettingsView),
    DownloadSourcesChanged(Vec<DownloadSourceView>),
    ActiveJobChanged(Option<ActiveJobView>),
    EditingChanged(Option<SetupStep>),
    StopResultChanged(Option<StopResultView>),
    LocationChanged(Option<LocationView>),
    LocationErrorChanged(Option<&'static str>),
    OfficialLauncherTrustChanged(bool),
    GameSoftwareRenderingChanged(bool),
    GameLanguageChanged(Option<crate::game_language::GameLanguage>),
    EnvironmentReadyChanged(bool),
    DownloadsChanged(DownloadsView),
    GameFolderChanged(Option<GameFolderView>),
    ReportChanged(Option<ReportView>),
    GameFileCheckChanged(Option<(GameFileCheckOrigin, GameFileCheckView)>),
    IgnoredFilesChanged(crate::game_file_check::IgnoredFiles),
    InstallerStorageChanged(Option<Result<InstallerStorageView, ()>>),
    #[cfg(feature = "desktop-nsh")]
    InstallerCleanupNoticeChanged(bool),
    GameFilesOpenChanged(Option<FolderOpenView>),
    SavesPutAsideChanged(Option<SavesPutAsideView>),
    #[cfg(feature = "desktop-nsh")]
    SaveSyncChanged(SaveSyncView),
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct SequencedEvent {
    sequence: u64,
    event: DomainEvent,
}

impl SequencedEvent {
    #[cfg(feature = "desktop-nsh")]
    pub(crate) fn is_installer_media_changed(&self) -> bool {
        matches!(
            self.event,
            DomainEvent::InstallerMediaChanged(_)
                | DomainEvent::InstallerMediaRejected(_)
                | DomainEvent::FullSnapshot(_)
        )
    }

    #[cfg(feature = "desktop-nsh")]
    pub(crate) fn is_settings_changed(&self) -> bool {
        matches!(self.event, DomainEvent::SettingsChanged(_))
    }

    pub(crate) fn new(sequence: u64, event: DomainEvent) -> Self {
        Self { sequence, event }
    }

    pub(crate) fn is_full_snapshot(&self) -> bool {
        matches!(self.event, DomainEvent::FullSnapshot(_))
    }

    /// The reason code when this event is the coordinator refusing the
    /// intent it was handling ([`REQUEST_NOT_STARTED`] evidence).
    pub(crate) fn refusal(&self) -> Option<&str> {
        match &self.event {
            DomainEvent::EvidenceChanged(evidence) => match evidence.as_slice() {
                [item] if item.label == REQUEST_NOT_STARTED => Some(&item.detail),
                _ => None,
            },
            _ => None,
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum ReduceOutcome {
    Applied,
    IgnoredStale,
    SnapshotRequired,
}

pub(crate) struct UiReducer {
    snapshot: UiSnapshot,
    snapshot_required: bool,
}

impl UiReducer {
    pub(crate) fn new(snapshot: UiSnapshot) -> Self {
        Self {
            snapshot,
            snapshot_required: false,
        }
    }

    pub(crate) fn snapshot(&self) -> &UiSnapshot {
        &self.snapshot
    }

    pub(crate) fn reduce(&mut self, sequenced: SequencedEvent) -> ReduceOutcome {
        if sequenced.sequence <= self.snapshot.last_event_seq {
            return ReduceOutcome::IgnoredStale;
        }
        let is_full_snapshot = matches!(sequenced.event, DomainEvent::FullSnapshot(_));
        if (!is_full_snapshot && self.snapshot_required)
            || (!is_full_snapshot && sequenced.sequence != self.snapshot.last_event_seq + 1)
        {
            self.snapshot_required = true;
            return ReduceOutcome::SnapshotRequired;
        }

        match sequenced.event {
            DomainEvent::FullSnapshot(mut snapshot) => {
                snapshot.last_event_seq = sequenced.sequence;
                self.snapshot = *snapshot;
                self.snapshot_required = false;
            }
            DomainEvent::HostChanged(value) => self.snapshot.host = value,
            DomainEvent::AuthorizationChanged(value) => self.snapshot.authorization = value,
            DomainEvent::InstallerMediaChanged(value) => self.snapshot.installer_media = value,
            DomainEvent::InstallerMediaRejected(value) => {
                self.snapshot.installer_media_rejection = value;
            }
            DomainEvent::InstallationChanged(value) => self.snapshot.installation = value,
            DomainEvent::UpdateChanged(value) => self.snapshot.update = value,
            DomainEvent::OperationChanged(value) => self.snapshot.operation = value,
            DomainEvent::GameChanged(value) => self.snapshot.running_renderer = value,
            DomainEvent::GameNoticeChanged(value) => self.snapshot.game_notice = value,
            DomainEvent::JournalChanged(value) => self.snapshot.unresolved_journal = value,
            DomainEvent::LaunchPreflightChanged(value) => {
                self.snapshot.launch_preflight_passed = value;
            }
            DomainEvent::EvidenceChanged(value) => self.snapshot.evidence = value,
            DomainEvent::SystemContractChanged(value) => self.snapshot.system = value,
            DomainEvent::SettingsChanged(value) => self.snapshot.settings = value,
            DomainEvent::DownloadSourcesChanged(value) => self.snapshot.download_sources = value,
            DomainEvent::ActiveJobChanged(value) => self.snapshot.active_job = value,
            DomainEvent::EditingChanged(value) => self.snapshot.editing = value,
            DomainEvent::StopResultChanged(value) => self.snapshot.stop_result = value,
            DomainEvent::LocationChanged(value) => self.snapshot.location = value,
            DomainEvent::LocationErrorChanged(value) => self.snapshot.location_error = value,
            DomainEvent::DownloadsChanged(value) => self.snapshot.downloads = value,
            DomainEvent::GameFolderChanged(value) => self.snapshot.game_folder = value,
            DomainEvent::ReportChanged(value) => self.snapshot.report = value,
            DomainEvent::GameFileCheckChanged(value) => self.snapshot.game_file_check = value,
            DomainEvent::IgnoredFilesChanged(value) => self.snapshot.ignored_files = value,
            DomainEvent::InstallerStorageChanged(value) => self.snapshot.installer_storage = value,
            #[cfg(feature = "desktop-nsh")]
            DomainEvent::InstallerCleanupNoticeChanged(owed) => {
                self.snapshot.installer_cleanup_owed = owed;
            }
            DomainEvent::GameFilesOpenChanged(value) => self.snapshot.game_files_open = value,
            DomainEvent::SavesPutAsideChanged(value) => self.snapshot.saves_put_aside = value,
            #[cfg(feature = "desktop-nsh")]
            DomainEvent::SaveSyncChanged(value) => self.snapshot.save_sync = value,
            DomainEvent::OfficialLauncherTrustChanged(value) => {
                self.snapshot.official_launcher_unverified = value;
            }
            DomainEvent::GameSoftwareRenderingChanged(value) => {
                self.snapshot.game_software_rendering = value;
            }
            DomainEvent::GameLanguageChanged(value) => self.snapshot.game_language = value,
            DomainEvent::EnvironmentReadyChanged(value) => {
                self.snapshot.environment_ready = value;
            }
        }
        self.snapshot.last_event_seq = sequenced.sequence;
        ReduceOutcome::Applied
    }
}

struct SecretBytes(Box<[u8]>);

pub(crate) fn product_key_format_valid(bytes: &[u8]) -> bool {
    !bytes.is_empty()
        && bytes.len() <= 64
        && bytes
            .iter()
            .all(|byte| byte.is_ascii_alphanumeric() || *byte == b'-')
}

impl SecretBytes {
    fn new(mut bytes: Vec<u8>) -> Result<Self, AuthorizationInputError> {
        if !product_key_format_valid(&bytes) {
            bytes.zeroize();
            return Err(AuthorizationInputError::InvalidKey);
        }
        Ok(Self(bytes.into_boxed_slice()))
    }

    fn into_string(mut self) -> String {
        let bytes = std::mem::take(&mut self.0).into_vec();
        String::from_utf8(bytes).expect("product keys are constrained to ASCII")
    }
}

impl Drop for SecretBytes {
    fn drop(&mut self) {
        self.0.zeroize();
    }
}

pub(crate) struct AuthorizationInput {
    base_key: SecretBytes,
    expansion_key: SecretBytes,
    vendor_terms_accepted: bool,
}

impl AuthorizationInput {
    pub(crate) fn new(
        base_key: String,
        expansion_key: String,
        vendor_terms_accepted: bool,
    ) -> Result<Self, AuthorizationInputError> {
        Self::from_bytes(
            base_key.into_bytes(),
            expansion_key.into_bytes(),
            vendor_terms_accepted,
        )
    }

    /// The keys as raw bytes (the Control channel never makes them a
    /// `String`); each is wiped on every path.
    pub(crate) fn from_bytes(
        base_key: Vec<u8>,
        expansion_key: Vec<u8>,
        vendor_terms_accepted: bool,
    ) -> Result<Self, AuthorizationInputError> {
        // Convert both values before evaluating consent or either format so
        // every error path owns them in a wiping container.
        let base_key = SecretBytes::new(base_key);
        let expansion_key = SecretBytes::new(expansion_key);
        if !vendor_terms_accepted {
            return Err(AuthorizationInputError::ConsentRequired);
        }
        Ok(Self {
            base_key: base_key?,
            expansion_key: expansion_key?,
            vendor_terms_accepted,
        })
    }

    pub(crate) fn into_parts(self) -> (String, String, bool) {
        (
            self.base_key.into_string(),
            self.expansion_key.into_string(),
            self.vendor_terms_accepted,
        )
    }
}

impl fmt::Debug for AuthorizationInput {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter
            .debug_struct("AuthorizationInput")
            .field("base_key", &RedactedSecret)
            .field("expansion_key", &RedactedSecret)
            .field("vendor_terms_accepted", &self.vendor_terms_accepted)
            .finish()
    }
}

struct RedactedSecret;

impl fmt::Debug for RedactedSecret {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter.write_str("[REDACTED]")
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum AuthorizationInputError {
    InvalidKey,
    ConsentRequired,
}

pub(crate) enum Intent {
    Navigate(Destination),
    SelectInstallerMedia(PathBuf),
    UseBlizzardDownload,
    /// Open the editor of a step whose affordance is Change.
    EditStep(SetupStep),
    /// "Back to current step".
    CloseEditor,
    /// Stop the running install at a safe point, then open the step's
    /// editor. The row asks for confirmation before emitting it.
    StopAndChange(SetupStep),
    DismissStopResult,
    /// Hide the result card of the last operation that did not succeed.
    DismissResult,
    /// Check this computer again without restarting (missing
    /// prerequisites, or a service that could not establish evidence).
    CheckAgain,
    SaveDownloadSource(DownloadArtifact, String),
    ResetDownloadSource(DownloadArtifact),
    /// Step 4 with both CD keys: install Diablo II.
    AuthorizeAndInstall(AuthorizationInput),
    /// Continue the step the installation stands at, without keys.
    ContinueInstallation,
    /// Step 3: download and verify everything.
    DownloadAll,
    /// Stop the Download job and remove what the Launcher's own downloads
    /// made, for an import (the Android app).
    DiscardDownloads,
    #[cfg_attr(not(feature = "desktop-nsh"), allow(dead_code))]
    InspectInstallerStorage,
    #[cfg(feature = "desktop-nsh")]
    DismissInstallerCleanupNotice,
    #[cfg_attr(not(feature = "desktop-nsh"), allow(dead_code))]
    RemoveInstallerDownloads,
    /// The Control channel refused an `authorize` (its key check): keys an
    /// earlier one left waiting go too. Never sent by the app itself.
    ForgetWaitingKeys,
    /// Step 4 for a Diablo II the user already has, of any version.
    ImportExistingInstall(ImportModeView),
    /// Step 5: install Project Diablo 2.
    InstallProjectDiablo,
    /// Choose a Diablo II folder the user already has, of any version.
    SelectExistingInstall(PathBuf),
    /// Download from Blizzard, unless a choice was already restored.
    UseDefaultInstallerSource,
    RequestSafeStop,
    ApplyUpdate,
    /// Play: the graphics driver, the D2GL graphics profile (the Android
    /// app's; none from the desktop), whether the game gets Box64's strict
    /// x86 memory order (the Android app's Strict CPU emulation), and the
    /// Android app's Detailed logging for its Wine (neither from the
    /// desktop).
    LaunchGame(GraphicsDriver, Option<GraphicsProfile>, bool, bool),
    #[cfg(feature = "desktop-nsh")]
    LaunchWithRenderer(RendererOverride),
    /// Open the official PD2 launcher as a fallback.
    OpenOfficialLauncher,
    /// Open it after the user confirmed an unverified binary (the Android
    /// app's button is the confirmation), whether a game that it starts gets
    /// Box64's strict x86 memory order (the Android app's Strict CPU
    /// emulation), and the Android app's Detailed logging for its Wine and
    /// the game it starts (neither from the desktop).
    OpenOfficialLauncherConfirmed(bool, bool),
    /// A confirmed Start over.
    StartOver,
    /// Resolve an unavailable install location again ("Check again").
    RetryLocation,
    /// Install into `<parent>/pd2-launcher`. Unattended setup requires a fresh root.
    ChooseInstallLocation {
        parent: PathBuf,
        fresh_only: bool,
    },
    /// Remove the installation a move left behind, confirmed by the user.
    #[cfg_attr(
        not(test),
        expect(
            dead_code,
            reason = "Retain the guarded cleanup of a previous installation after relocation"
        )
    )]
    RemovePreviousInstallation,
    ChangeSettings(SettingsChange),
    ExportDiagnostics,
    /// Prepare a diagnostic archive for a native chooser without writing it locally.
    #[cfg(feature = "desktop-nsh")]
    PrepareReportExport(
        std::sync::mpsc::SyncSender<Result<crate::report::PreparedReport, &'static str>>,
    ),
    /// Open the saved report's folder again.
    RevealReport,
    /// Open the game folder (Settings → Game files).
    OpenGameFolder,
    DismissReport,
    /// Compare the game files with the official ones (Repair; it only
    /// reports).
    CheckGameFiles,
    /// The opening's check: only the files that changed since a check read
    /// them, against the accepted PD2. It needs no network.
    CheckOpeningFiles,
    /// Hide the result of Check game files.
    DismissGameFileCheck,
    /// Ignore the part's mismatched files as they are now: nothing is
    /// changed or downloaded, and later checks show them as ignored until
    /// one changes. Only when every file of the part that needs the player
    /// is a readable mismatch.
    IgnoreGameFiles(crate::game_file_check::FilePart),
    /// Fix the part's files from its own backend, then check again.
    FixGameFiles(crate::game_file_check::FilePart),
    /// Fix the game with the player's CD keys, when its last Fix could not
    /// read the stored ones; then check again.
    FixGameWithKeys(AuthorizationInput),
    /// Show the backup of characters put aside (Play's notice).
    OpenSavesBackup,
    DismissSavesPutAside,
    #[cfg(feature = "desktop-nsh")]
    ChooseSaveSyncFolder(PathBuf),
    #[cfg(feature = "desktop-nsh")]
    RunSaveSync,
    #[cfg(feature = "desktop-nsh")]
    DisableSaveSync,
    RequestFullSnapshot,
    /// Read the authoritative state after preceding intents have been handled.
    #[cfg(feature = "desktop-nsh")]
    ReadSnapshot(std::sync::mpsc::Sender<UiSnapshot>),
}

impl Intent {
    #[cfg(test)]
    pub(crate) fn history_label(&self) -> &'static str {
        match self {
            Self::Navigate(Destination::Operations) => "Open Operations Deck",
            Self::Navigate(Destination::Settings) => "Open Settings",
            Self::Navigate(Destination::Diagnostics) => "Open Diagnostics",
            Self::Navigate(Destination::About) => "Open About",
            Self::Navigate(Destination::Repair) => "Open Repair",
            Self::SelectInstallerMedia(_) => "Select D2 installer folder",
            Self::UseBlizzardDownload => "Download D2 installers from Blizzard",
            Self::EditStep(_) => "Change a setup step",
            Self::CloseEditor => "Back to current step",
            Self::StopAndChange(_) => "Stop the installation to change a step",
            Self::DismissStopResult => "Dismiss the stop result",
            Self::DismissResult => "Dismiss the result",
            Self::CheckAgain => "Check this computer again",
            Self::SaveDownloadSource(..) => "Save custom download source",
            Self::ResetDownloadSource(_) => "Reset download source to built-in",
            Self::AuthorizeAndInstall(_) => "Authorize and start Managed installation",
            Self::ContinueInstallation => "Continue Managed installation",
            Self::DownloadAll => "Download everything",
            Self::DiscardDownloads => "Remove the downloads for an import",
            Self::InspectInstallerStorage => "Inspect installer storage",
            #[cfg(feature = "desktop-nsh")]
            Self::DismissInstallerCleanupNotice => "Dismiss installer cleanup notice",
            Self::RemoveInstallerDownloads => "Remove the downloaded installers",
            Self::ForgetWaitingKeys => "Forget the waiting CD keys",
            Self::ImportExistingInstall(_) => "Import the existing Diablo II",
            Self::InstallProjectDiablo => "Install Project Diablo 2",
            Self::SelectExistingInstall(_) => "Choose an existing Diablo II folder",
            Self::UseDefaultInstallerSource => "Use the default installer source",
            Self::RequestSafeStop => "Request safe stop",
            Self::ApplyUpdate => "Apply Available update",
            Self::LaunchGame(..) => "Launch Game client",
            #[cfg(feature = "desktop-nsh")]
            Self::LaunchWithRenderer(_) => "Launch Game client with selected renderer",
            Self::OpenOfficialLauncher => "Open official PD2 launcher",
            Self::OpenOfficialLauncherConfirmed(..) => "Open the unverified official PD2 launcher",
            Self::StartOver => "Start over",
            Self::RetryLocation => "Check the install location again",
            Self::ChooseInstallLocation {
                fresh_only: true, ..
            } => "Use a fresh install location",
            Self::ChooseInstallLocation { .. } => "Choose the install location",
            Self::RemovePreviousInstallation => "Remove the old installation",
            #[cfg(feature = "desktop-nsh")]
            Self::ChangeSettings(SettingsChange::AutomaticRenderer) => {
                "Choose renderer automatically"
            }
            Self::ChangeSettings(SettingsChange::Renderer(_)) => "Change next-launch renderer",
            Self::ChangeSettings(SettingsChange::SkipToBnet(_)) => {
                "Change next-launch online shortcut"
            }
            Self::ChangeSettings(SettingsChange::SoundInBackground(_)) => {
                "Change next-launch background sound"
            }
            Self::ChangeSettings(SettingsChange::DirectDrawFrameLimit(_)) => {
                "Change DirectDraw frame rate limit"
            }
            Self::ChangeSettings(SettingsChange::DirectDrawRenderer(_)) => {
                "Change how DirectDraw draws"
            }
            Self::ChangeSettings(SettingsChange::DirectDrawPicture(_)) => {
                "Change DirectDraw picture size"
            }
            Self::ChangeSettings(SettingsChange::GameWindowSize(_)) => "Change game window size",
            Self::ChangeSettings(SettingsChange::OfficialLauncherSoftwareRendering(_)) => {
                "Change official launcher software rendering"
            }
            Self::ChangeSettings(
                SettingsChange::GlideProfile(_)
                | SettingsChange::GlideVsync(_)
                | SettingsChange::GlideForegroundLimit(_)
                | SettingsChange::GlideBackgroundLimit(_)
                | SettingsChange::GlideFpsCounter(_),
            ) => "Change Glide display preferences",
            Self::ChangeSettings(SettingsChange::Session(..)) => {
                "Change desktop session preferences"
            }
            Self::ChangeSettings(SettingsChange::AppMenuEntry(_)) => "Change the app menu entry",
            Self::ChangeSettings(SettingsChange::UpdateChecks(_)) => {
                "Change Project Diablo 2's update checks"
            }
            Self::ChangeSettings(SettingsChange::InstallSource(_)) => {
                "Change where Blizzard's installers come from"
            }
            Self::ChangeSettings(SettingsChange::CustomArguments(_)) => {
                "Change next-launch custom start options"
            }
            Self::ChangeSettings(SettingsChange::GameProgram(_)) => {
                "Change the program Play starts"
            }
            Self::ChangeSettings(SettingsChange::LauncherProgram(_)) => {
                "Change the program the official PD2 launcher button opens"
            }
            Self::ChangeSettings(SettingsChange::LauncherCustomArguments(_)) => {
                "Change the official PD2 launcher's custom start options"
            }
            Self::ExportDiagnostics => "Save a redacted report",
            #[cfg(feature = "desktop-nsh")]
            Self::PrepareReportExport(_) => "Prepare a redacted report for export",
            Self::RevealReport => "Open the report's folder",
            Self::OpenGameFolder => "Open the game folder",
            Self::DismissReport => "Dismiss the saved report",
            Self::CheckGameFiles => "Check game files",
            Self::CheckOpeningFiles => "Check the game files that changed",
            Self::DismissGameFileCheck => "Dismiss the game file check",
            Self::IgnoreGameFiles(crate::game_file_check::FilePart::Game) => {
                "Ignore the game's mismatched files"
            }
            Self::IgnoreGameFiles(crate::game_file_check::FilePart::Pd2) => {
                "Ignore PD2's mismatched files"
            }
            Self::FixGameFiles(crate::game_file_check::FilePart::Game) => "Fix the game's files",
            Self::FixGameFiles(crate::game_file_check::FilePart::Pd2) => "Fix PD2's files",
            Self::FixGameWithKeys(_) => "Fix the game's files with the player's CD keys",
            Self::OpenSavesBackup => "Open the backup of saved files",
            Self::DismissSavesPutAside => "Dismiss the saved files put aside",
            #[cfg(feature = "desktop-nsh")]
            Self::ChooseSaveSyncFolder(_) => "Choose the save sync folder",
            #[cfg(feature = "desktop-nsh")]
            Self::RunSaveSync => "Sync saves",
            #[cfg(feature = "desktop-nsh")]
            Self::DisableSaveSync => "Turn off save sync",
            Self::RequestFullSnapshot => "Request full UI snapshot",
            #[cfg(feature = "desktop-nsh")]
            Self::ReadSnapshot(_) => "Read service snapshot",
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum Destination {
    Operations,
    Settings,
    Diagnostics,
    /// What the launcher is, its version and what it is built with.
    About,
    /// The installation as the last check found it, Check again and Start
    /// over, reachable from Play.
    Repair,
}

const INTENT_CAPACITY: usize = 32;
const EVENT_CAPACITY: usize = 64;

pub(crate) struct PresentationEndpoint {
    initial_snapshot: UiSnapshot,
    intent_sender: SyncSender<Intent>,
    event_receiver: Receiver<SequencedEvent>,
}

pub(crate) struct ServiceEndpoint {
    pub(crate) intent_receiver: Receiver<Intent>,
    pub(crate) event_sender: SyncSender<SequencedEvent>,
}

impl PresentationEndpoint {
    /// The initial snapshot and both channel ends for a presentation adapter.
    pub(crate) fn into_parts(self) -> (UiSnapshot, SyncSender<Intent>, Receiver<SequencedEvent>) {
        (
            self.initial_snapshot,
            self.intent_sender,
            self.event_receiver,
        )
    }
}

pub(crate) fn service_bridge(
    initial_snapshot: UiSnapshot,
) -> (PresentationEndpoint, ServiceEndpoint) {
    let (intent_sender, intent_receiver) = sync_channel(INTENT_CAPACITY);
    let (event_sender, event_receiver) = sync_channel(EVENT_CAPACITY);
    (
        PresentationEndpoint {
            initial_snapshot,
            intent_sender,
            event_receiver,
        },
        ServiceEndpoint {
            intent_receiver,
            event_sender,
        },
    )
}

/// Why a typed key cannot be right, in plain words: the installers' check
/// of a key for the `field` of `game`.
pub(crate) fn key_problem(
    game: &str,
    field: crate::blizzard::KeyField,
    typed: &[u8],
) -> Option<String> {
    use crate::blizzard::{KeyProblem, check_key};
    if typed.is_empty() {
        return None;
    }
    match check_key(field, typed) {
        Ok(_) => None,
        Err(KeyProblem::ExpansionKeyInBaseField) => Some(
            "This is a Lord of Destruction CD key. Type it in the Lord of Destruction field."
                .to_owned(),
        ),
        Err(KeyProblem::BaseKeyInExpansionField) => {
            Some("This is a Diablo II CD key. Type it in the Diablo II field.".to_owned())
        }
        Err(KeyProblem::WrongProduct) => Some(format!(
            "This is not a {game} CD key. Check the key: your Blizzard account shows it."
        )),
        Err(KeyProblem::OldKeyLength) => Some(format!(
            "This is a 16-character {game} CD key. Blizzard's installers take only 26-character keys: your Blizzard account shows the 26-character key for it."
        )),
        Err(KeyProblem::InvalidCharacter) => Some(format!(
            "{game} CD keys do not use A, I, L, O, Q, S, U, 0, 1, 3 or 5. Check the key."
        )),
        Err(_) => Some(format!(
            "{game} CD keys are 26 letters and numbers. This one has {}.",
            typed.len()
        )),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{InstallationStatus, InterruptedStage, UpdateStatus};

    fn ready(update: UpdateStatus) -> UiSnapshot {
        UiSnapshot::initial()
            .with_host(HostView::Supported)
            .with_installation(InstallationStatus::Ready)
            .with_update(update)
            .with_launch_preflight(true)
    }

    #[cfg(feature = "desktop-nsh")]
    #[test]
    fn software_recommendations_need_graphics_evidence_and_the_standard_game() {
        let automatic = LaunchSettingsView::default().with_automatic_renderer(true);
        let mut snapshot = ready(UpdateStatus::UpToDate)
            .with_settings(automatic.clone())
            .with_game_silent_playback(true);
        assert!(!snapshot.recommend_software_direct_draw());
        assert_eq!(snapshot.renderer_for_launch(), RendererOverride::Configured);
        snapshot.system.game_gl_unavailable = true;
        assert!(snapshot.recommend_software_direct_draw());
        assert_eq!(
            snapshot.renderer_for_launch(),
            RendererOverride::SoftwareDirectDraw
        );
        assert_eq!(
            snapshot.settings().direct_draw_renderer(),
            DirectDrawRendererView::Software
        );
        let custom = snapshot
            .clone()
            .with_settings(automatic.with_game_program("Other/Game.exe".into()));
        assert!(!custom.recommend_software_direct_draw());
        let glide = snapshot
            .clone()
            .with_settings(LaunchSettingsView::default());
        assert!(glide.recommend_software_direct_draw());
        assert_eq!(glide.renderer_for_launch(), RendererOverride::Configured);
        let manual = LaunchSettingsView::new(RendererPreferenceView::DirectDraw, true, false)
            .with_direct_draw_renderer(DirectDrawRendererView::Software);
        assert!(
            !snapshot
                .with_settings(manual)
                .recommend_software_direct_draw()
        );
    }

    #[test]
    fn fast_download_hides_the_environment_row() {
        let direct = UiSnapshot::initial()
            .with_active_job(Some(ActiveJobView::Download))
            .with_operation(Some(
                OperationView::mutating(
                    OperationPhase::RuntimeAcquisition,
                    OperationStatusView::Running,
                    "Working",
                )
                .with_job(ActiveJobView::Download),
            ))
            .with_settings(
                LaunchSettingsView::default()
                    .with_install_source(InstallSourceView::DirectDownload),
            );
        assert!(
            download_rows(&direct)
                .iter()
                .all(|row| row.item != DownloadItem::Environment)
        );
    }

    #[test]
    fn custom_sources_identify_only_the_overridden_installer_hosts() {
        let downloading =
            UiSnapshot::initial().with_installer_media(InstallerMediaView::BlizzardDownload);
        assert!(downloading.custom_installer_hosts().is_empty());
        assert!(!downloading.custom_sources_active());

        let row = |artifact: DownloadArtifact, badge, url: &str| DownloadSourceView {
            artifact,
            effective_url: url.to_owned(),
            badge,
            error: None,
            installed: None,
        };
        let overridden = downloading.with_download_sources(vec![
            row(
                DownloadArtifact::D2Installer,
                SourceBadgeView::Custom,
                "https://user:secret@Mirror.Example/d2.exe?token=abc",
            ),
            row(
                DownloadArtifact::LodInstaller,
                SourceBadgeView::BuiltInVerified,
                &DownloadArtifact::LodInstaller.builtin_url(),
            ),
            row(
                DownloadArtifact::Wine,
                SourceBadgeView::CustomFromEnvironment,
                "https://other.example/wine.tar.xz",
            ),
        ]);
        assert_eq!(overridden.custom_installer_hosts(), ["mirror.example"]);
        // Any custom source, installer or not, raises the main-screen banner.
        assert!(overridden.custom_sources_active());
    }

    #[test]
    fn the_official_launcher_opens_only_for_an_idle_installed_game() {
        let ready = ready(UpdateStatus::UpToDate);
        assert!(official_launcher_available(&ready));
        let client = ready
            .clone()
            .with_installation(InstallationStatus::NeedsClient);
        assert!(official_launcher_available(&client));
        for installation in [
            InstallationStatus::NeedsBaseGame,
            InstallationStatus::NeedsExpansion,
            InstallationStatus::NeedsRuntime,
            InstallationStatus::Indeterminate,
        ] {
            let snapshot = ready.clone().with_installation(installation);
            assert!(!official_launcher_available(&snapshot), "{installation:?}");
        }
        assert!(!official_launcher_available(
            &ready.clone().with_game(GameView::Running)
        ));
        assert!(!official_launcher_available(
            &ready.clone().with_journal(true)
        ));
        let updating = ready.clone().with_operation(Some(OperationView::mutating(
            OperationPhase::ClientDownload,
            OperationStatusView::Running,
            "Updating",
        )));
        assert!(!official_launcher_available(&updating));
        let open = ready.with_operation(Some(OperationView::mutating(
            OperationPhase::OfficialLauncher,
            OperationStatusView::Running,
            "The official PD2 launcher is open",
        )));
        assert!(!official_launcher_available(&open));
    }

    #[test]
    fn unattended_mode_never_opens_an_unverified_official_launcher() {
        let ready = ready(UpdateStatus::UpToDate);
        assert_eq!(
            after_ready_step(AfterReady::OpenOfficialLauncher, &ready),
            AfterReadyStep::OpenOfficialLauncher
        );
        let unverified = ready.clone().with_official_launcher_unverified(true);
        assert_eq!(
            after_ready_step(AfterReady::OpenOfficialLauncher, &unverified),
            AfterReadyStep::RefuseUnverifiedOfficialLauncher
        );
        // Nothing is decided before the installation is Ready and idle.
        assert_eq!(
            after_ready_step(
                AfterReady::OpenOfficialLauncher,
                &unverified
                    .clone()
                    .with_installation(InstallationStatus::NeedsExpansion)
            ),
            AfterReadyStep::Wait
        );
        assert_eq!(
            after_ready_step(AfterReady::LaunchGame, &unverified),
            AfterReadyStep::LaunchGame
        );
        assert_eq!(
            after_ready_step(AfterReady::Nothing, &unverified),
            AfterReadyStep::Wait
        );
    }

    #[test]
    fn step_affordances_follow_one_table() {
        use StepAffordance::{Change, Locked, None as Nothing, ResetAvailable, StopAndChange};
        let idle = |installation| {
            UiSnapshot::initial()
                .with_host(HostView::Supported)
                .with_installation(installation)
                .with_operation(None)
        };
        let running = |installation, job, phase| {
            idle(installation)
                .with_active_job(Some(job))
                .with_operation(Some(OperationView::mutating(
                    phase,
                    OperationStatusView::Running,
                    "Working",
                )))
        };
        let locked = Locked;
        let work = || locked(StepLock::WorkRunning);
        // Rows: Device, Setup, Download, InstallD2, InstallPd2, Play. Only the
        // installer choice (Setup) and an interrupted Install Diablo II have
        // affordances of their own; every other row just navigates.
        let cases: Vec<(&str, UiSnapshot, [StepAffordance; 6])> = vec![
            (
                "checking host",
                UiSnapshot::initial(),
                [
                    Nothing,
                    locked(StepLock::HostNotReady),
                    Nothing,
                    locked(StepLock::HostNotReady),
                    Nothing,
                    Nothing,
                ],
            ),
            (
                "fresh, idle",
                idle(InstallationStatus::NeedsBaseGame),
                [Nothing, Change, Nothing, Nothing, Nothing, Nothing],
            ),
            (
                "expansion pending, idle",
                idle(InstallationStatus::NeedsExpansion),
                [Nothing, Change, Nothing, Nothing, Nothing, Nothing],
            ),
            (
                "ready",
                idle(InstallationStatus::Ready),
                [Nothing, Change, Nothing, Nothing, Nothing, Nothing],
            ),
            (
                "interrupted",
                idle(InstallationStatus::StageInterrupted(
                    InterruptedStage::Expansion,
                )),
                [Nothing, Change, Nothing, ResetAvailable, Nothing, Nothing],
            ),
            (
                "downloading",
                running(
                    InstallationStatus::NeedsBaseGame,
                    ActiveJobView::Download,
                    OperationPhase::RuntimeAcquisition,
                ),
                [Nothing, StopAndChange, Nothing, work(), Nothing, Nothing],
            ),
            (
                "installing Diablo II",
                running(
                    InstallationStatus::NeedsBaseGame,
                    ActiveJobView::InstallBaseGame,
                    OperationPhase::BaseGameInstall,
                ),
                [Nothing, StopAndChange, Nothing, work(), Nothing, Nothing],
            ),
            (
                "installing Project Diablo 2",
                running(
                    InstallationStatus::NeedsClient,
                    ActiveJobView::InstallProjectDiablo,
                    OperationPhase::ClientDownload,
                ),
                [Nothing, work(), Nothing, work(), Nothing, Nothing],
            ),
            (
                "update running",
                running(
                    InstallationStatus::Ready,
                    ActiveJobView::Update,
                    OperationPhase::ClientDownload,
                ),
                [Nothing, work(), Nothing, work(), Nothing, Nothing],
            ),
            (
                "official launcher open",
                running(
                    InstallationStatus::Ready,
                    ActiveJobView::OfficialLauncher,
                    OperationPhase::OfficialLauncher,
                ),
                [
                    Nothing,
                    locked(StepLock::OfficialLauncherOpen),
                    Nothing,
                    locked(StepLock::OfficialLauncherOpen),
                    Nothing,
                    Nothing,
                ],
            ),
            (
                "game running",
                idle(InstallationStatus::Ready).with_game(GameView::Running),
                [
                    Nothing,
                    locked(StepLock::GameRunning),
                    Nothing,
                    locked(StepLock::GameRunning),
                    Nothing,
                    Nothing,
                ],
            ),
            (
                "unresolved journal",
                idle(InstallationStatus::RepairRequired).with_journal(true),
                [
                    Nothing,
                    locked(StepLock::RepairPending),
                    Nothing,
                    locked(StepLock::RepairPending),
                    Nothing,
                    Nothing,
                ],
            ),
        ];
        for (name, snapshot, expected) in cases {
            let steps = [
                SetupStep::Device,
                SetupStep::Setup,
                SetupStep::Download,
                SetupStep::InstallD2,
                SetupStep::InstallPd2,
                SetupStep::Play,
            ];
            for (step, want) in steps.into_iter().zip(expected) {
                assert_eq!(step_affordance(&snapshot, step), want, "{name}: {step:?}");
            }
        }
    }

    #[test]
    fn a_stop_result_keeps_the_follow_up_audits_recovery_status() {
        let complete = StopResultView::new(InstallationStatus::NeedsClient, false);
        assert_eq!(complete.installation(), InstallationStatus::NeedsClient);
        assert!(!complete.needs_recovery());
        let recovery = StopResultView::new(InstallationStatus::Indeterminate, true);
        assert_eq!(recovery.installation(), InstallationStatus::Indeterminate);
        assert!(recovery.needs_recovery());
    }

    #[test]
    fn repair_and_indeterminate_states_never_offer_an_update() {
        for status in [
            InstallationStatus::RepairRequired,
            InstallationStatus::Indeterminate,
        ] {
            let snapshot = ready(UpdateStatus::Available).with_installation(status);
            assert_eq!(play_update(&snapshot, None), PlayUpdate::None, "{status:?}");
        }
    }

    #[test]
    fn sequenced_reducer_ignores_stale_events_and_requests_snapshot_for_a_gap() {
        let mut reducer = UiReducer::new(ready(UpdateStatus::Unknown).with_sequence(40));

        assert_eq!(
            reducer.reduce(SequencedEvent::new(
                41,
                DomainEvent::UpdateChanged(UpdateStatus::Checking),
            )),
            ReduceOutcome::Applied
        );
        assert_eq!(reducer.snapshot().update, UpdateStatus::Checking);
        assert_eq!(
            reducer.reduce(SequencedEvent::new(
                40,
                DomainEvent::UpdateChanged(UpdateStatus::Available),
            )),
            ReduceOutcome::IgnoredStale
        );
        assert_eq!(reducer.snapshot().update, UpdateStatus::Checking);
        assert_eq!(
            reducer.reduce(SequencedEvent::new(
                43,
                DomainEvent::UpdateChanged(UpdateStatus::Available),
            )),
            ReduceOutcome::SnapshotRequired
        );
        assert_eq!(reducer.snapshot().update, UpdateStatus::Checking);
    }

    #[test]
    fn installation_authorization_debug_and_history_never_contain_keys() {
        let authorization = AuthorizationInput::new(
            "D2-SECRET-CANARY".to_owned(),
            "LOD-SECRET-CANARY".to_owned(),
            true,
        )
        .expect("valid authorization");

        let debug = format!("{authorization:?}");
        assert_eq!(
            debug,
            "AuthorizationInput { base_key: [REDACTED], expansion_key: [REDACTED], vendor_terms_accepted: true }"
        );
        assert!(!debug.contains("SECRET-CANARY"));
        let intent = Intent::AuthorizeAndInstall(authorization);
        assert_eq!(
            intent.history_label(),
            "Authorize and start Managed installation"
        );
    }

    #[test]
    fn settings_state_reduces_as_one_immutable_sequenced_event() {
        let mut reducer = UiReducer::new(ready(UpdateStatus::Unknown).with_sequence(9));
        let settings = LaunchSettingsView::new(RendererPreferenceView::DirectDraw, false, true);

        assert_eq!(
            reducer.reduce(SequencedEvent::new(
                10,
                DomainEvent::SettingsChanged(settings.clone()),
            )),
            ReduceOutcome::Applied
        );
        assert_eq!(reducer.snapshot().settings(), settings);
        assert_eq!(settings.renderer(), RendererPreferenceView::DirectDraw);
        assert_eq!(settings.persistence(), SettingsPersistenceView::Saved);
    }

    #[test]
    fn play_is_labelled_in_the_history() {
        assert_eq!(
            Intent::LaunchGame(GraphicsDriver::Standard, None, false, false).history_label(),
            "Launch Game client"
        );
    }

    #[test]
    fn settings_intents_are_typed_and_preserve_explicit_focus_order() {
        assert_eq!(
            Intent::ChangeSettings(SettingsChange::Renderer(RendererPreferenceView::Glide))
                .history_label(),
            "Change next-launch renderer"
        );
        assert_eq!(
            Intent::ChangeSettings(SettingsChange::SkipToBnet(false)).history_label(),
            "Change next-launch online shortcut"
        );
        assert_eq!(
            Intent::ChangeSettings(SettingsChange::SoundInBackground(true)).history_label(),
            "Change next-launch background sound"
        );
    }

    fn failed(job: ActiveJobView, code: &'static str) -> UiSnapshot {
        UiSnapshot::initial()
            .with_host(HostView::Supported)
            .with_installation(InstallationStatus::NeedsBaseGame)
            .with_operation(Some(
                OperationView::mutating(
                    OperationPhase::Verification,
                    OperationStatusView::Failed,
                    "Operation complete",
                )
                .with_job(job)
                .with_failure(code),
            ))
    }

    #[test]
    fn result_cards_name_the_step_and_one_next_action() {
        let card = |job, code| result_card(&failed(job, code)).expect("card");
        let key = card(ActiveJobView::InstallBaseGame, "base-game-key-rejected");
        assert_eq!(key.title, "Diablo II's installer rejected the CD key");
        assert_eq!(
            key.message,
            "Diablo II's installer rejected the CD key. Check the Diablo II CD key and try again. Your downloads are kept."
        );
        assert_eq!(key.next, Some(ResultNextStep::TryAgain));
        for code in ["base-game-installer-menu", "expansion-installer-menu"] {
            let menu = card(ActiveJobView::InstallBaseGame, code);
            assert_eq!(
                menu.message,
                "Blizzard's installer opened its menu instead of installing. Try again, or choose Download from Blizzard."
            );
            assert_eq!(menu.next, Some(ResultNextStep::TryAgain));
        }
        let expansion = card(ActiveJobView::InstallBaseGame, "expansion-key-rejected");
        assert!(
            expansion
                .message
                .starts_with("Lord of Destruction's installer rejected the CD key.")
        );
        assert!(
            expansion
                .message
                .contains("Diablo II and your downloads are kept")
        );
        let generic = card(ActiveJobView::InstallBaseGame, "base-game-install-failed");
        assert_eq!(
            generic.message,
            "Installation stopped while installing Diablo II. Your downloads are kept. Try again, or open Diagnostics and choose Save logs to ask for help."
        );
        for (code, step) in [
            ("expansion-install-failed", "installing Lord of Destruction"),
            ("runtime-setup-failed", "setting up the game environment"),
            ("client-install-failed", "installing Project Diablo 2"),
        ] {
            assert!(
                card(ActiveJobView::InstallBaseGame, code)
                    .message
                    .contains(step),
                "{code}"
            );
        }
        assert_eq!(
            card(ActiveJobView::InstallBaseGame, "stage-interrupted").next,
            Some(ResultNextStep::StartOver)
        );
        assert_eq!(
            card(
                ActiveJobView::InstallBaseGame,
                "import-destination-occupied"
            )
            .next,
            Some(ResultNextStep::StartOver)
        );
        assert!(
            card(ActiveJobView::InstallBaseGame, "installer-download-failed")
                .message
                .contains("internet connection")
        );
        // Each way Blizzard's downloader fails has its own card; only these
        // two are the connection.
        assert!(
            card(ActiveJobView::InstallBaseGame, "installer-download-stalled")
                .message
                .contains("internet connection")
        );
        for code in [
            "installer-downloader-error",
            "installer-download-incomplete",
            "installer-download-rejected",
            "installer-downloader-failed",
        ] {
            let card = card(ActiveJobView::InstallBaseGame, code);
            assert!(!card.message.contains("internet connection"), "{code}");
            assert!(card.message.contains("Save logs"), "{code}");
        }
        assert!(
            card(
                ActiveJobView::InstallBaseGame,
                "installer-payload-store-failed"
            )
            .message
            .contains("free space")
        );
        // An unknown code still says what to do, in plain words.
        let unknown = card(ActiveJobView::InstallBaseGame, "managed-install-failed");
        assert!(unknown.message.contains("Save logs"));
        let update = card(ActiveJobView::Update, "update-failed");
        assert_eq!(update.title, "The update didn't finish");

        // No jargon reaches a card.
        for code in [
            "base-game-key-rejected",
            "expansion-key-rejected",
            "base-game-installer-error",
            "expansion-installer-error",
            "base-game-installer-menu",
            "expansion-installer-menu",
            "base-game-install-failed",
            "stage-interrupted",
            "download-failed",
            "download-cache-unusable",
            "managed-install-failed",
        ] {
            let text = format!("{:?}", card(ActiveJobView::InstallBaseGame, code)).to_lowercase();
            for word in [
                "prefix",
                "managed",
                "audit",
                "artifact",
                "receipt",
                "evidence",
                "provision",
            ] {
                assert!(!text.contains(word), "{code}: {word}");
            }
        }
    }

    #[test]
    fn a_start_over_that_could_not_keep_the_characters_says_nothing_was_removed() {
        let card = result_card(&failed(ActiveJobView::Reset, "saves-not-kept")).expect("a card");
        assert_eq!(card.title, "Start over didn't run");
        assert!(card.message.contains("nothing was removed"));
    }

    #[test]
    fn a_missing_official_launcher_says_which_file_and_what_to_check() {
        let card = result_card(&failed(
            ActiveJobView::OfficialLauncher,
            "official-launcher-missing",
        ))
        .expect("a card");
        assert_eq!(
            card.title,
            "The official launcher isn't in your game folder"
        );
        assert!(
            card.message
                .starts_with("ProjectD2\\PD2Launcher.exe is missing.")
        );
        assert_eq!(card.next, None);
    }

    #[test]
    fn a_game_folder_left_without_its_characters_is_why_the_game_did_not_start() {
        let play = UiSnapshot::initial()
            .with_host(HostView::Supported)
            .with_installation(InstallationStatus::Ready)
            .with_operation(Some(
                OperationView::read_only(
                    OperationPhase::GameExecution,
                    OperationStatusView::Failed,
                    "The game didn't start",
                )
                .with_failure("saves-unavailable"),
            ));
        let card = result_card(&play).expect("a card");
        assert_eq!(card.title, "The game didn't start");
        assert_eq!(card.message, SAVES_UNAVAILABLE);
        let official = result_card(&failed(
            ActiveJobView::OfficialLauncher,
            "saves-unavailable",
        ))
        .expect("a card");
        assert_eq!(official.title, "The official launcher didn't open");
        assert_eq!(official.message, SAVES_UNAVAILABLE);
    }

    #[test]
    fn saves_put_aside_say_how_many_in_plain_words_and_add_up() {
        let notice = |characters, files, others, folder: &str| SavesPutAsideView {
            characters,
            files,
            others,
            folder: PathBuf::from(folder),
            open: None,
        };
        assert_eq!(
            notice(1, 0, 0, "/b").message(),
            "1 character had another copy that differed: the one saved last is kept and the other is in backups."
        );
        // The shared stash, or a file of Save/ProjectD2, is no character.
        assert_eq!(
            notice(0, 1, 0, "/b").message(),
            "1 saved file had another copy that differed: the one saved last is kept and the other is in backups."
        );
        assert_eq!(
            notice(0, 4, 0, "/b").message(),
            "4 saved files had another copy that differed: the ones saved last are kept and the others are in backups."
        );
        assert_eq!(
            notice(1, 1, 0, "/b").message(),
            "1 character and 1 other saved file had another copy that differed: the ones saved last are kept and the others are in backups."
        );
        assert_eq!(
            notice(2, 0, 3, "/b").message(),
            "2 characters had another copy that differed: the ones saved last are kept and the others are in backups. 3 other items from the game's Save folder are in backups."
        );
        assert_eq!(
            notice(0, 0, 1, "/b").message(),
            "1 other item from the game's Save folder is in backups."
        );
        // A later keep adds to the notice, in its own folder.
        let snapshot = UiSnapshot::initial().with_saves_put_aside(Some(SavesPutAsideView {
            open: Some(FolderOpenView::Opened),
            ..notice(1, 1, 0, "/b/backup-1")
        }));
        assert_eq!(
            snapshot.saves_put_aside_with(notice(2, 3, 1, "/b/backup-2")),
            notice(3, 4, 1, "/b/backup-2")
        );
        let mut reducer = UiReducer::new(snapshot);
        reducer.reduce(SequencedEvent::new(
            1,
            DomainEvent::SavesPutAsideChanged(None),
        ));
        assert_eq!(reducer.snapshot().saves_put_aside(), None);
    }

    #[test]
    fn an_unusable_download_cache_is_not_blamed_on_the_network() {
        let card =
            result_card(&failed(ActiveJobView::Download, "download-cache-unusable")).expect("card");
        let text = format!("{card:?}");
        assert!(text.contains("download cache"), "{text}");
        assert!(!text.to_lowercase().contains("internet"), "{text}");
    }

    #[test]
    fn only_unsuccessful_outcomes_show_a_result_card() {
        let succeeded = failed(ActiveJobView::InstallBaseGame, "x").with_operation(Some(
            OperationView::mutating(
                OperationPhase::Verification,
                OperationStatusView::Succeeded,
                "Operation complete",
            ),
        ));
        assert_eq!(result_card(&succeeded), None);
        let running = failed(ActiveJobView::InstallBaseGame, "x").with_operation(Some(
            OperationView::mutating(
                OperationPhase::BaseGameInstall,
                OperationStatusView::Running,
                "Installing Diablo II",
            ),
        ));
        assert_eq!(result_card(&running), None);
        // A stop the user asked for has its own card.
        let stopped = UiSnapshot::initial()
            .with_operation(Some(
                OperationView::mutating(
                    OperationPhase::Verification,
                    OperationStatusView::Cancelled,
                    "Operation complete",
                )
                .with_job(ActiveJobView::InstallBaseGame),
            ))
            .with_stop_result(Some(StopResultView::new(
                InstallationStatus::NeedsBaseGame,
                false,
            )));
        assert_eq!(result_card(&stopped), None);
        assert!(result_card(&stopped.clone().with_stop_result(None)).is_some());
        let unclear = failed(ActiveJobView::InstallBaseGame, "operation-indeterminate")
            .with_operation(Some(
                OperationView::mutating(
                    OperationPhase::Verification,
                    OperationStatusView::Indeterminate,
                    "Operation complete",
                )
                .with_failure("operation-indeterminate"),
            ));
        assert_eq!(
            result_card(&unclear).map(|card| card.next),
            Some(Some(ResultNextStep::OpenDiagnostics))
        );
    }

    #[test]
    fn a_launcher_service_failure_has_its_own_view_and_retry() {
        let snapshot = UiSnapshot::initial()
            .with_host(HostView::Unsupported)
            .with_installation(InstallationStatus::Indeterminate)
            .with_operation(Some(
                OperationView::read_only(
                    OperationPhase::HostAudit,
                    OperationStatusView::Failed,
                    "Launcher service could not establish safe evidence",
                )
                .with_failure("paths-unavailable"),
            ));
        assert_eq!(service_failure(&snapshot), Some("paths-unavailable"));
        assert!(service_failure_retryable("paths-unavailable"));
        assert_eq!(result_card(&snapshot), None);
        // A service thread that never started cannot be retried.
        let dead = snapshot.with_operation(Some(
            OperationView::read_only(
                OperationPhase::HostAudit,
                OperationStatusView::Failed,
                "Launcher service could not start",
            )
            .with_failure(SERVICE_RUNTIME_UNAVAILABLE),
        ));
        assert_eq!(service_failure(&dead), Some(SERVICE_RUNTIME_UNAVAILABLE));
        assert!(!service_failure_retryable(SERVICE_RUNTIME_UNAVAILABLE));
    }

    #[test]
    fn an_installation_held_by_a_running_game_or_program_says_so() {
        for (code, title) in [
            ("game-still-running", "Project Diablo 2 is still running"),
            ("installation-in-use", "The installation is in use"),
        ] {
            let snapshot = UiSnapshot::initial()
                .with_host(HostView::Unsupported)
                .with_installation(InstallationStatus::Indeterminate)
                .with_operation(Some(
                    OperationView::read_only(
                        OperationPhase::HostAudit,
                        OperationStatusView::Failed,
                        "Launcher service could not establish safe evidence",
                    )
                    .with_failure(code),
                ));
            assert_eq!(service_failure(&snapshot), Some(code));
            let (actual_title, recovery) =
                installation_busy_message(code).expect("installation busy message");
            assert_eq!(actual_title, title);
            assert!(recovery.contains("Check again"), "{code}");
        }
        assert_eq!(installation_busy_message("paths-unavailable"), None);
    }

    #[test]
    fn cd_key_errors_explain_the_problem_with_the_typed_key() {
        use crate::blizzard::{KeyField, TEST_BASE_KEY, TEST_EXPANSION_KEY};
        let base = KeyField::BaseGame;
        assert!(
            key_problem("Diablo II", base, &[b'2'; 17]).is_some(),
            "only 26-character keys are accepted"
        );
        assert_eq!(key_problem("Diablo II", base, b""), None);
        assert_eq!(
            key_problem("Diablo II", base, TEST_BASE_KEY.as_bytes()),
            None
        );
        assert_eq!(
            key_problem(
                "Lord of Destruction",
                KeyField::Expansion,
                TEST_EXPANSION_KEY.as_bytes()
            ),
            None
        );
        assert_eq!(
            key_problem("Diablo II", base, &[b'2'; 15]).as_deref(),
            Some("Diablo II CD keys are 26 letters and numbers. This one has 15.")
        );
        assert!(
            key_problem("Diablo II", base, &[b'2'; 16])
                .is_some_and(|problem| problem.contains("16-character"))
        );
        let mut letter = [b'2'; 26];
        letter[3] = b'O';
        assert!(
            key_problem("Diablo II", base, &letter)
                .is_some_and(|problem| problem.contains("do not use"))
        );
        // Of the form, but no key of the product.
        assert_eq!(
            key_problem("Diablo II", base, &[b'2'; 26]).as_deref(),
            Some("This is not a Diablo II CD key. Check the key: your Blizzard account shows it.")
        );
    }

    #[test]
    fn linux_distro_uses_its_id_or_its_parent_distribution() {
        let os = |id: &str, like: &str| {
            DistroFamily::from_os_release(&format!("NAME=x\nID={id}\nID_LIKE=\"{like}\"\n"))
        };
        assert_eq!(os("ubuntu", "debian"), DistroFamily::Debian);
        assert_eq!(os("linuxmint", "ubuntu debian"), DistroFamily::Debian);
        assert_eq!(os("fedora", ""), DistroFamily::Fedora);
        assert_eq!(os("\"rocky\"", "rhel centos fedora"), DistroFamily::Fedora);
        assert_eq!(os("cachyos", "arch"), DistroFamily::Arch);
        assert_eq!(os("someos", "arch"), DistroFamily::Arch);
        assert_eq!(
            os("opensuse-tumbleweed", "opensuse suse"),
            DistroFamily::OpenSuse
        );
        assert_eq!(os("nixos", ""), DistroFamily::Unknown);
    }

    #[test]
    fn sizes_and_times_read_like_a_download_page() {
        assert_eq!(human_bytes(512), "512 bytes");
        assert_eq!(human_bytes(4_096), "4.1 KB");
        assert_eq!(human_bytes(1_551_865_181), "1.6 GB");
        assert_eq!(human_bytes(5_300_000), "5.3 MB");
        assert_eq!(human_duration(30), "less than a minute");
        assert_eq!(human_duration(60), "1 minute");
        assert_eq!(human_duration(61), "2 minutes");
        assert_eq!(human_duration(20 * 60), "20 minutes");
        assert_eq!(human_duration(2 * 3600), "2 hours");
        assert_eq!(human_duration(65 * 60), "65 minutes");
        assert_eq!(human_duration(95 * 60), "1 hour 35 minutes");
    }

    fn fresh() -> UiSnapshot {
        UiSnapshot::initial()
            .with_host(HostView::Supported)
            .with_installation(InstallationStatus::NeedsBaseGame)
            .with_installer_media(InstallerMediaView::BlizzardDownload)
            .with_operation(None)
            .with_location(Some(LocationView {
                path: PathBuf::from("/home/deck/.pd2launcher/game"),
                default: true,
                available: true,
                previous: None,
            }))
    }

    fn downloaded() -> UiSnapshot {
        fresh().with_downloads(DownloadsView {
            complete: true,
            installers: true,
            requires_imported_client: false,
            total_bytes: 2_600_000_000,
        })
    }

    fn running(snapshot: UiSnapshot, job: ActiveJobView) -> UiSnapshot {
        snapshot.with_active_job(Some(job)).with_operation(Some(
            OperationView::mutating(
                OperationPhase::RuntimeAcquisition,
                OperationStatusView::Running,
                "Working",
            )
            .with_job(job),
        ))
    }

    #[test]
    fn the_steps_stand_where_the_evidence_is() {
        assert_eq!(
            standing_step(&fresh().with_host(HostView::Checking)),
            SetupStep::Device
        );
        assert_eq!(standing_step(&fresh()), SetupStep::Download);
        assert_eq!(standing_step(&downloaded()), SetupStep::InstallD2);
        // Interrupted while the downloads set up the prefix: Start over is
        // at Install Diablo II, never behind an unusable Download button.
        let interrupted = fresh().with_installation(InstallationStatus::StageInterrupted(
            InterruptedStage::Prefix,
        ));
        assert_eq!(standing_step(&interrupted), SetupStep::InstallD2);
        assert!(start_over_available(&interrupted));
        // Downloads for an existing installation serve only that choice.
        let existing_downloads = fresh().with_downloads(DownloadsView {
            complete: true,
            installers: false,
            requires_imported_client: false,
            total_bytes: 1,
        });
        assert_eq!(standing_step(&existing_downloads), SetupStep::Download);
        let existing = ExistingInstallView {
            path: PathBuf::from("/games/Diablo II"),
            problem: None,
            copy_bytes: 1,
            in_place_possible: true,
            project_diablo: false,
        };
        assert_eq!(
            standing_step(
                &existing_downloads
                    .clone()
                    .with_installer_media(InstallerMediaView::Existing(existing.clone()))
            ),
            SetupStep::InstallD2
        );
        let environment_downloads = existing_downloads.with_downloads(DownloadsView {
            complete: true,
            requires_imported_client: true,
            ..DownloadsView::default()
        });
        assert_eq!(
            standing_step(
                &environment_downloads
                    .clone()
                    .with_installer_media(InstallerMediaView::Existing(existing.clone()))
            ),
            SetupStep::Download
        );
        assert_eq!(
            standing_step(&environment_downloads.with_installer_media(
                InstallerMediaView::Existing(ExistingInstallView {
                    project_diablo: true,
                    ..existing
                })
            )),
            SetupStep::InstallD2
        );
        for (installation, step) in [
            (InstallationStatus::NeedsExpansion, SetupStep::InstallD2),
            (
                InstallationStatus::StageInterrupted(InterruptedStage::BaseGame),
                SetupStep::InstallD2,
            ),
            (InstallationStatus::NeedsClient, SetupStep::InstallPd2),
            (InstallationStatus::NeedsRuntime, SetupStep::InstallPd2),
            (InstallationStatus::Ready, SetupStep::Play),
        ] {
            assert_eq!(
                standing_step(&downloaded().with_installation(installation)),
                step,
                "{installation:?}"
            );
        }
    }

    fn update_outcome(status: OperationStatusView) -> OperationView {
        OperationView::mutating(OperationPhase::Verification, status, "Operation complete")
            .with_job(ActiveJobView::Update)
    }

    #[test]
    fn play_update_tracks_job_progress_and_outcome() {
        let ready = downloaded()
            .with_installation(InstallationStatus::Ready)
            .with_launch_preflight(true)
            .with_update(UpdateStatus::UpToDate);
        assert_eq!(play_update(&ready, None), PlayUpdate::None);
        let available = ready.clone().with_update(UpdateStatus::Available);
        assert_eq!(play_update(&available, None), PlayUpdate::Offered);
        let running = available
            .clone()
            .with_active_job(Some(ActiveJobView::Update))
            .with_operation(Some(
                OperationView::mutating(
                    OperationPhase::ClientDownload,
                    OperationStatusView::Running,
                    "Updating",
                )
                .with_job(ActiveJobView::Update),
            ));
        assert_eq!(play_update(&running, None), PlayUpdate::Running);
        let stopping = running.clone().with_operation(Some(
            OperationView::mutating(
                OperationPhase::ClientDownload,
                OperationStatusView::SafeStopping,
                "Updating",
            )
            .with_job(ActiveJobView::Update),
        ));
        assert_eq!(play_update(&stopping, None), PlayUpdate::Stopping);
        let stopped = available
            .clone()
            .with_operation(Some(update_outcome(OperationStatusView::Cancelled)));
        assert_eq!(play_update(&stopped, None), PlayUpdate::Stopped);
        let failed = available
            .clone()
            .with_operation(Some(update_outcome(OperationStatusView::Failed)));
        assert_eq!(play_update(&failed, None), PlayUpdate::Failed);
        for busy in [
            available.clone().with_game(GameView::Running),
            available.with_active_job(Some(ActiveJobView::OfficialLauncher)),
        ] {
            assert_eq!(play_update(&busy, None), PlayUpdate::None);
        }
        let check_failed = ready.with_update(UpdateStatus::CheckFailed);
        assert_eq!(play_update(&check_failed, None), PlayUpdate::None);
    }

    #[test]
    fn play_has_one_line_of_facts() {
        let ready = downloaded()
            .with_installation(InstallationStatus::Ready)
            .with_update(UpdateStatus::UpToDate);
        assert_eq!(
            play_facts(&ready, Some("AMD Radeon RX 7900 XTX ")),
            ["Glide", "AMD Radeon RX 7900 XTX", "Up to date"]
        );
        // Only what is known: no card, nothing checked yet.
        let unknown = ready
            .clone()
            .with_update(UpdateStatus::Unknown)
            .with_settings(LaunchSettingsView::new(
                RendererPreferenceView::DirectDraw,
                true,
                false,
            ));
        assert_eq!(play_facts(&unknown, Some(" ")), ["DirectDraw"]);
        for (update, fact) in [
            (UpdateStatus::Available, "Update available"),
            (UpdateStatus::Checking, "Checking for updates"),
            (UpdateStatus::CheckFailed, "Update check failed"),
        ] {
            assert_eq!(
                play_facts(&ready.clone().with_update(update), None)[1],
                fact
            );
        }
    }

    #[test]
    fn a_finished_update_is_checked_again_before_it_is_offered_again() {
        let ready = downloaded()
            .with_installation(InstallationStatus::Ready)
            .with_launch_preflight(true);
        let running = OperationView::mutating(
            OperationPhase::Promotion,
            OperationStatusView::Running,
            "Updating",
        )
        .with_job(ActiveJobView::Update);
        let done = update_outcome(OperationStatusView::Succeeded);
        // The success lands while the update still says Available.
        let landed = ready
            .clone()
            .with_update(UpdateStatus::Available)
            .with_operation(Some(done.clone()));
        let state = recheck(None, Some(&running), &landed);
        assert_eq!(state, Some(Recheck::Waiting));
        assert_eq!(play_update(&landed, state), PlayUpdate::Rechecking);
        // The check runs.
        let checking = landed.clone().with_update(UpdateStatus::Checking);
        let state = recheck(state, Some(&done), &checking);
        assert_eq!(state, Some(Recheck::Checking));
        assert_eq!(play_update(&checking, state), PlayUpdate::Rechecking);
        // Up to date: done.
        let current = landed.clone().with_update(UpdateStatus::UpToDate);
        assert_eq!(recheck(state, Some(&done), &current), None);
        // A newer update after the check is offered again.
        let newer = landed.clone().with_update(UpdateStatus::Available);
        let state = recheck(Some(Recheck::Checking), Some(&done), &newer);
        assert_eq!(state, None);
        assert_eq!(play_update(&newer, state), PlayUpdate::Offered);
        // Another operation ends it.
        assert_eq!(recheck(Some(Recheck::Waiting), Some(&done), &ready), None);
    }

    #[test]
    fn a_successful_client_check_rechecks_before_offering_another_update() {
        let running = OperationView::mutating(
            OperationPhase::Verification,
            OperationStatusView::Running,
            "Checking game files",
        )
        .with_job(ActiveJobView::InstallProjectDiablo);
        let done = OperationView::mutating(
            OperationPhase::Promotion,
            OperationStatusView::Succeeded,
            "Game file check finished",
        )
        .with_job(ActiveJobView::InstallProjectDiablo);
        let landed = ready(UpdateStatus::Available).with_operation(Some(done.clone()));
        let state = recheck(None, Some(&running), &landed);
        assert_eq!(state, Some(Recheck::Waiting));
        assert_eq!(play_update(&landed, state), PlayUpdate::Rechecking);

        let checking = landed.clone().with_update(UpdateStatus::Checking);
        let state = recheck(state, Some(&done), &checking);
        assert_eq!(state, Some(Recheck::Checking));
        assert_eq!(play_update(&checking, state), PlayUpdate::Rechecking);

        let state = recheck(state, Some(&done), &landed);
        assert_eq!(state, None);
        assert_eq!(play_update(&landed, state), PlayUpdate::Offered);
    }

    #[test]
    fn repair_says_how_the_installation_stands() {
        let ready = downloaded()
            .with_installation(InstallationStatus::Ready)
            .with_update(UpdateStatus::UpToDate);
        let rows = repair_rows(&ready);
        assert_eq!(
            rows.iter().map(|row| row.label).collect::<Vec<_>>(),
            [
                "Diablo II, Lord of Destruction and Project Diablo 2",
                "Project Diablo 2 updates",
                "This computer"
            ]
        );
        assert!(rows.iter().all(|row| row.tone == EvidenceTone::Verified));
        assert_eq!(rows[0].detail, "Installed and checked");
        for (installation, detail) in [
            (
                InstallationStatus::RepairRequired,
                "Unfinished work was recorded: Check again finishes or undoes it",
            ),
            (
                InstallationStatus::StageInterrupted(InterruptedStage::Prefix),
                "An install step was interrupted: Start over resolves it",
            ),
            (
                InstallationStatus::NeedsClient,
                "Not completely installed: Continue installation goes on where it stopped",
            ),
        ] {
            let row = &repair_rows(&ready.clone().with_installation(installation))[0];
            assert_eq!(row.detail, detail, "{installation:?}");
            assert_ne!(row.tone, EvidenceTone::Verified);
        }
        let update = &repair_rows(&ready.clone().with_update(UpdateStatus::Available))[1];
        assert_eq!(update.detail, "An update is available");
        let gone = ready.clone().with_game_folder(Some(GameFolderView {
            path: PathBuf::from("/games/Diablo II"),
            available: false,
        }));
        assert_eq!(repair_rows(&gone)[0].tone, EvidenceTone::Failure);
        let missing = ready.clone().with_host(HostView::Unsupported);
        assert_eq!(repair_rows(&missing)[2].tone, EvidenceTone::Failure);
        // Check again waits for anything that runs, and for the game.
        assert!(check_again_available(&ready));
        assert!(!check_again_available(
            &ready.clone().with_game(GameView::Running)
        ));
        assert!(!check_again_available(&running(
            ready,
            ActiveJobView::Update
        )));
    }

    #[test]
    fn the_game_folder_is_the_managed_one_or_the_one_used_in_place() {
        assert_eq!(game_files_folder(&fresh()), None, "not installed yet");
        let installed = fresh().with_installation(InstallationStatus::Ready);
        assert_eq!(
            game_files_folder(&installed),
            Some(PathBuf::from(
                "/home/deck/.pd2launcher/game/prefix/drive_c/Program Files (x86)/Diablo II"
            ))
        );
        assert!(
            game_files_folder(&fresh().with_installation(InstallationStatus::NeedsClient))
                .is_some()
        );
        let in_place = |available| {
            installed.clone().with_game_folder(Some(GameFolderView {
                path: PathBuf::from("/games/Diablo II"),
                available,
            }))
        };
        assert_eq!(
            game_files_folder(&in_place(true)),
            Some(PathBuf::from("/games/Diablo II"))
        );
        assert_eq!(game_files_folder(&in_place(false)), None);
        assert_eq!(
            game_files_folder(&installed.with_host(HostView::Checking)),
            None
        );
    }

    #[test]
    fn download_lists_its_items_each_with_its_own_state() {
        use DownloadItem::{Diablo, Environment, ProjectDiablo, Windows};
        use DownloadItemState::{Done, NotNeeded, Running, Waiting};
        let rows = |snapshot: &UiSnapshot| {
            download_rows(snapshot)
                .into_iter()
                .map(|row| (row.item, row.state))
                .collect::<Vec<_>>()
        };
        let at = |snapshot: UiSnapshot, phase| {
            snapshot
                .with_active_job(Some(ActiveJobView::Download))
                .with_operation(Some(
                    OperationView::mutating(phase, OperationStatusView::Running, "Downloading")
                        .with_job(ActiveJobView::Download),
                ))
        };

        // Before the start: what comes down, the game environment only for
        // Blizzard's downloader, which runs in it.
        assert_eq!(
            rows(&fresh()),
            [
                (Windows, Waiting),
                (Environment, Waiting),
                (Diablo, Waiting),
                (ProjectDiablo, Waiting)
            ]
        );
        assert_eq!(
            rows(&fresh().with_environment_ready(true))[1],
            (Environment, Done)
        );
        // While it runs: done up to the item its phase works on.
        assert_eq!(
            rows(&at(fresh(), OperationPhase::RuntimeAcquisition)),
            [
                (Windows, Running),
                (Environment, Waiting),
                (Diablo, Waiting),
                (ProjectDiablo, Waiting)
            ]
        );
        let environment = at(fresh(), OperationPhase::PrefixInitialization);
        let environment = environment.clone().with_operation(Some(
            environment
                .operation
                .clone()
                .unwrap()
                .with_environment(EnvironmentProgress::new(
                    EnvironmentPart::WebComponents,
                    &EnvironmentPart::ALL,
                )),
        ));
        let shown = download_rows(&environment);
        assert_eq!(shown[0].state, Done);
        assert_eq!(shown[1].state, Running);
        assert_eq!(shown[1].detail, "Adding web components (2 of 4)");
        assert_eq!(
            rows(&at(fresh(), OperationPhase::ExpansionDownload)),
            [
                (Windows, Done),
                (Environment, Done),
                (Diablo, Running),
                (ProjectDiablo, Waiting)
            ]
        );
        let checking = download_rows(&at(fresh(), OperationPhase::Verification));
        assert_eq!(checking[3].state, Running);
        assert_eq!(checking[3].detail, "Checking the downloads…");
        // Verified: all done, and the step's result holds.
        assert_eq!(
            rows(&downloaded()),
            [
                (Windows, Done),
                (Environment, Done),
                (Diablo, Done),
                (ProjectDiablo, Done)
            ]
        );
        assert_eq!(
            download_rows(&downloaded())[2].detail,
            "Downloaded and checked"
        );

        // Installer files from a folder are copied; no downloader runs.
        let folder = fresh().with_installer_media(InstallerMediaView::Validated(PathBuf::from(
            "/media/installers",
        )));
        assert_eq!(
            rows(&folder),
            [
                (Windows, Waiting),
                (Diablo, Waiting),
                (ProjectDiablo, Waiting)
            ]
        );
        assert_eq!(
            download_rows(&at(folder, OperationPhase::BaseGameDownload))[1].detail,
            "Copying from your installer files…"
        );
        // The player's own Diablo II needs no download.
        let existing =
            fresh().with_installer_media(InstallerMediaView::Existing(ExistingInstallView {
                path: PathBuf::from("/games/Diablo II"),
                problem: None,
                copy_bytes: 1,
                in_place_possible: true,
                project_diablo: false,
            }));
        let shown = download_rows(&existing);
        assert_eq!(
            rows(&existing),
            [
                (Windows, Waiting),
                (Diablo, NotNeeded),
                (ProjectDiablo, Waiting)
            ]
        );
        assert_eq!(
            shown[1].detail,
            "Not needed: you're using your own at /games/Diablo II"
        );
    }

    #[test]
    fn the_game_environment_names_its_running_part() {
        let all = EnvironmentPart::ALL;
        for (part, line) in [
            (EnvironmentPart::Windows, "Setting up Windows (1 of 4)"),
            (
                EnvironmentPart::WebComponents,
                "Adding web components (2 of 4)",
            ),
            (EnvironmentPart::Dotnet, "Adding .NET (3 of 4)"),
            (
                EnvironmentPart::LauncherSupport,
                "Adding official launcher support (4 of 4)",
            ),
        ] {
            assert_eq!(
                environment_part_line(EnvironmentProgress::new(part, &all)),
                line
            );
        }
        // An environment that lacks only some parts runs just those.
        let missing = [EnvironmentPart::Dotnet, EnvironmentPart::LauncherSupport];
        assert_eq!(
            environment_part_line(EnvironmentProgress::new(
                EnvironmentPart::LauncherSupport,
                &missing
            )),
            "Adding official launcher support (2 of 2)"
        );
        let operation = OperationView::mutating(
            OperationPhase::PrefixInitialization,
            OperationStatusView::Running,
            "Setting up the game environment",
        );
        assert_eq!(operation.environment_line(), None);
        assert_eq!(
            operation
                .with_environment(EnvironmentProgress::new(EnvironmentPart::Dotnet, &missing))
                .environment_line()
                .as_deref(),
            Some("Adding .NET (1 of 2)")
        );
    }

    #[test]
    fn existing_install_problems_are_named_in_player_terms() {
        for (problem, words) in [
            (
                ExistingProblemView::NoExpansion,
                "Lord of Destruction isn't installed here",
            ),
            (
                ExistingProblemView::MissingFile("d2music.mpq"),
                "d2music.mpq",
            ),
            (ExistingProblemView::Links, "links to other places"),
            (ExistingProblemView::NotDiablo, "Game.exe"),
        ] {
            assert!(problem.message().contains(words), "{problem:?}");
        }
    }
}
