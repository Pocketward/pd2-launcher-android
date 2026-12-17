//! The installation check as the player follows it: four parts in order
//! (the system, the runtime, the game and PD2) and the next legal step.
//! A mismatch of the game or of PD2 is the player's choice of Ignore or Fix,
//! each part on its own; a missing or unreadable file is never ignorable.
//! An available PD2 update is reported apart from damage.

use serde::{Deserialize, Serialize};

use crate::{
    InstallationStatus, UpdateStatus,
    game_file_check::{CheckedFile, FilePart, FileState},
    presentation::{
        ActiveJobView, GameFileCheckView, HostView, OperationPhase, OperationView, UiSnapshot,
    },
};

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub(crate) struct InstallationCheck {
    pub(crate) system: SystemCheck,
    pub(crate) runtime: RuntimeCheck,
    pub(crate) game: PartCheck,
    pub(crate) pd2: PartCheck,
    /// A newer PD2 is available: never damage, never a decision.
    pub(crate) pd2_update_available: bool,
    pub(crate) next: NextStep,
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(tag = "state", rename_all = "snake_case")]
pub(crate) enum SystemCheck {
    Checking,
    Supported,
    /// `reason`: a stable code.
    Unsupported {
        reason: String,
    },
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum RuntimeCheck {
    Good,
    Missing,
    NeedsRepair,
}

/// The game's or PD2's files: the worst state of the files that need the
/// player, and every file that is not good (ignored ones too).
#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(tag = "state", rename_all = "snake_case")]
pub(crate) enum PartCheck {
    NotChecked,
    Good,
    Mismatch {
        files: Vec<PartFile>,
    },
    Missing {
        files: Vec<PartFile>,
    },
    Unreadable {
        files: Vec<PartFile>,
    },
    /// Every file that is not good was ignored as it is now.
    Ignored {
        files: Vec<PartFile>,
    },
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub(crate) struct PartFile {
    /// Below the game folder (`Game.exe`, `ProjectD2/Game.exe`).
    pub(crate) path: String,
    pub(crate) state: PartFileState,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum PartFileState {
    Different,
    Missing,
    Unreadable,
    Ignored,
}

/// What the player may do about one part's files. Fix is always offered;
/// Ignore only when every file that needs the player is a readable
/// mismatch. `needs`: what the part's last Fix stopped for, which its next
/// Fix needs first.
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize)]
pub(crate) struct Decision {
    pub(crate) ignore: bool,
    pub(crate) fix: bool,
    pub(crate) needs: Option<FixNeeds>,
}

/// What a part's Fix needs before it can run again.
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum FixNeeds {
    /// The game's CD keys could not be read from its archives (or the ones
    /// the player gave were refused): the player enters both, and the Fix
    /// runs with them.
    Keys,
    /// PD2's files belong to a newer PD2: its update, then the same check.
    Update,
}

impl FixNeeds {
    /// What the part's last Fix, when it did not succeed, stopped for.
    fn project(snapshot: &UiSnapshot, part: FilePart) -> Option<Self> {
        let operation = snapshot
            .operation()
            .filter(|op| op.status().is_terminal())?;
        let failure = operation.failure()?;
        match (part, operation.job()?) {
            (FilePart::Game, ActiveJobView::FixGame)
                if failure == "game-keys-unreadable"
                    || failure.starts_with("base-game-key-")
                    || failure.starts_with("expansion-key-") =>
            {
                Some(Self::Keys)
            }
            // A file the manifest does not name may come with the update,
            // when there is one.
            (FilePart::Pd2, ActiveJobView::FixPd2)
                if failure == "pd2-update-required"
                    || (failure == "fix-file-not-in-manifest"
                        && snapshot.update() == UpdateStatus::Available) =>
            {
                Some(Self::Update)
            }
            _ => None,
        }
    }
}

/// The next legal step.
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize, Deserialize)]
#[serde(tag = "step", rename_all = "snake_case")]
pub(crate) enum NextStep {
    /// A check or a job runs.
    Waiting,
    /// The system is unsupported: only Check again.
    Blocked,
    /// Work was interrupted or the installation cannot be read: Repair.
    Repair,
    FixRuntime,
    /// The game is not installed: Fast Install or Import.
    ChooseSource,
    /// The files were not checked yet, or the check failed: check them.
    Check,
    /// `game`, `pd2`: the parts that need the player, each with its own
    /// prompt.
    Decide {
        game: Option<Decision>,
        pd2: Option<Decision>,
    },
    Play,
}

impl InstallationCheck {
    pub(crate) fn project(snapshot: &UiSnapshot) -> Self {
        let system = SystemCheck::project(snapshot);
        let runtime = RuntimeCheck::project(snapshot);
        let report = match snapshot.file_check() {
            Some((
                _,
                GameFileCheckView::Done {
                    pd2_checked,
                    problems,
                    ..
                },
            )) => Some((*pd2_checked, problems.as_slice())),
            _ => None,
        };
        let game_missing = matches!(
            snapshot.installation(),
            InstallationStatus::NeedsBaseGame | InstallationStatus::NeedsExpansion
        );
        let game = if game_missing {
            PartCheck::Missing { files: Vec::new() }
        } else {
            report.map_or(PartCheck::NotChecked, |(_, problems)| {
                PartCheck::project(snapshot, FilePart::Game, problems)
            })
        };
        let pd2 = match report {
            Some((true, problems)) if !game_missing => {
                PartCheck::project(snapshot, FilePart::Pd2, problems)
            }
            _ => PartCheck::NotChecked,
        };
        let next = NextStep::project(snapshot, &system, runtime, &game, &pd2, report.is_some());
        Self {
            system,
            runtime,
            game,
            pd2,
            pd2_update_available: snapshot.update() == UpdateStatus::Available,
            next,
        }
    }

    /// The decision on `part` the player may take now.
    pub(crate) fn decision(&self, part: FilePart) -> Option<Decision> {
        match self.next {
            NextStep::Decide { game, pd2 } => match part {
                FilePart::Game => game,
                FilePart::Pd2 => pd2,
            },
            _ => None,
        }
    }
}

impl SystemCheck {
    fn project(snapshot: &UiSnapshot) -> Self {
        let auditing = snapshot.operation().is_some_and(|op| {
            op.phase() == OperationPhase::HostAudit && !op.status().is_terminal()
        });
        match snapshot.host() {
            HostView::Checking => Self::Checking,
            _ if auditing => Self::Checking,
            HostView::Supported => Self::Supported,
            HostView::Unsupported => Self::Unsupported {
                reason: if !snapshot.system().missing.is_empty() {
                    "missing-prerequisites"
                } else {
                    snapshot
                        .operation()
                        .filter(|op| op.phase() == OperationPhase::HostAudit)
                        .and_then(OperationView::failure)
                        .unwrap_or("host-unsupported")
                }
                .to_owned(),
            },
        }
    }
}

impl RuntimeCheck {
    fn project(snapshot: &UiSnapshot) -> Self {
        if snapshot.installation() == InstallationStatus::NeedsRuntime {
            Self::NeedsRepair
        } else if snapshot.environment_ready() {
            Self::Good
        } else {
            Self::Missing
        }
    }
}

impl PartCheck {
    fn project(snapshot: &UiSnapshot, part: FilePart, problems: &[CheckedFile]) -> Self {
        let ignored = snapshot.ignored_files();
        let files: Vec<(PartFile, &CheckedFile)> = problems
            .iter()
            .filter(|file| file.part.file_part() == part && file.state != FileState::Good)
            .map(|file| {
                let state = if ignored.ignores(file) {
                    PartFileState::Ignored
                } else {
                    match file.state {
                        FileState::Missing => PartFileState::Missing,
                        FileState::Unreadable => PartFileState::Unreadable,
                        FileState::Different | FileState::Good => PartFileState::Different,
                    }
                };
                (
                    PartFile {
                        path: file.path.clone(),
                        state,
                    },
                    file,
                )
            })
            .collect();
        let has = |state| files.iter().any(|(file, _)| file.state == state);
        let missing = has(PartFileState::Missing);
        let unreadable = has(PartFileState::Unreadable);
        let different = has(PartFileState::Different);
        let files: Vec<PartFile> = files.into_iter().map(|(file, _)| file).collect();
        if missing {
            Self::Missing { files }
        } else if unreadable {
            Self::Unreadable { files }
        } else if different {
            Self::Mismatch { files }
        } else if files.is_empty() {
            Self::Good
        } else {
            Self::Ignored { files }
        }
    }

    /// The player's choice on this part, when it needs one: Ignore only for
    /// readable mismatches.
    fn decision(&self, needs: Option<FixNeeds>) -> Option<Decision> {
        match self {
            Self::Mismatch { .. } => Some(Decision {
                ignore: true,
                fix: true,
                needs,
            }),
            Self::Missing { .. } | Self::Unreadable { .. } => Some(Decision {
                ignore: false,
                fix: true,
                needs,
            }),
            Self::NotChecked | Self::Good | Self::Ignored { .. } => None,
        }
    }
}

impl NextStep {
    fn project(
        snapshot: &UiSnapshot,
        system: &SystemCheck,
        runtime: RuntimeCheck,
        game: &PartCheck,
        pd2: &PartCheck,
        checked: bool,
    ) -> Self {
        match system {
            SystemCheck::Checking => return Self::Waiting,
            SystemCheck::Unsupported { .. } => return Self::Blocked,
            SystemCheck::Supported => {}
        }
        let check_running = matches!(
            snapshot.file_check(),
            Some((_, GameFileCheckView::Running { .. }))
        );
        if snapshot.active_job().is_some() || check_running {
            return Self::Waiting;
        }
        let installation = snapshot.installation();
        if super::landing::Installed::recovery_active(snapshot)
            || snapshot.location_unavailable()
            || snapshot.game_folder_unavailable()
            || matches!(
                installation,
                InstallationStatus::RepairRequired
                    | InstallationStatus::Indeterminate
                    | InstallationStatus::StageInterrupted(_)
            )
        {
            return Self::Repair;
        }
        if matches!(game, PartCheck::Missing { files } if files.is_empty()) {
            // Fast Install and Import set up the runtime too.
            return Self::ChooseSource;
        }
        if runtime != RuntimeCheck::Good {
            return Self::FixRuntime;
        }
        if !checked {
            return Self::Check;
        }
        let (game, pd2) = (
            game.decision(FixNeeds::project(snapshot, FilePart::Game)),
            pd2.decision(FixNeeds::project(snapshot, FilePart::Pd2)),
        );
        if game.is_some() || pd2.is_some() {
            return Self::Decide { game, pd2 };
        }
        if installation == InstallationStatus::Ready {
            Self::Play
        } else {
            Self::Repair
        }
    }
}

/// The paths of `part`'s files that need the player (not good, not
/// ignored): what its Fix repairs.
pub(crate) fn files_to_fix(snapshot: &UiSnapshot, part: FilePart) -> Vec<String> {
    let Some((_, GameFileCheckView::Done { problems, .. })) = snapshot.file_check() else {
        return Vec::new();
    };
    problems
        .iter()
        .filter(|file| {
            file.part.file_part() == part
                && file.state != FileState::Good
                && !snapshot.ignored_files().ignores(file)
        })
        .map(|file| file.path.clone())
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        game_file_check::{FileIdentity, GamePart, IgnoredFiles},
        presentation::{ActiveJobView, GameFolderView, OperationStatusView, Prerequisite},
    };

    fn file(part: GamePart, path: &str, state: FileState) -> CheckedFile {
        CheckedFile {
            part,
            path: path.to_owned(),
            state,
            identity: (state == FileState::Different).then(|| FileIdentity {
                size: 7,
                digest: format!("sha256:{path}"),
            }),
        }
    }

    fn installed() -> UiSnapshot {
        UiSnapshot::initial()
            .with_host(HostView::Supported)
            .with_operation(None)
            .with_installation(InstallationStatus::Ready)
            .with_environment_ready(true)
    }

    fn checked(snapshot: UiSnapshot, problems: Vec<CheckedFile>) -> UiSnapshot {
        snapshot.with_startup_file_check(Some(GameFileCheckView::Done {
            bytes: 100,
            pd2_checked: true,
            checked: 10,
            good: 10 - problems.len() as u32,
            problems,
        }))
    }

    fn project(snapshot: &UiSnapshot) -> InstallationCheck {
        InstallationCheck::project(snapshot)
    }

    #[test]
    fn a_good_installation_plays_after_its_check() {
        assert_eq!(project(&installed()).next, NextStep::Check);
        let check = project(&checked(installed(), Vec::new()));
        assert_eq!(check.system, SystemCheck::Supported);
        assert_eq!(check.runtime, RuntimeCheck::Good);
        assert_eq!(check.game, PartCheck::Good);
        assert_eq!(check.pd2, PartCheck::Good);
        assert_eq!(check.next, NextStep::Play);
    }

    #[test]
    fn the_system_is_checked_first_and_an_unsupported_one_blocks_everything() {
        assert_eq!(
            project(&UiSnapshot::initial()).system,
            SystemCheck::Checking
        );
        assert_eq!(project(&UiSnapshot::initial()).next, NextStep::Waiting);
        let auditing = installed().with_operation(Some(OperationView::read_only(
            OperationPhase::HostAudit,
            OperationStatusView::Running,
            "Checking this device",
        )));
        assert_eq!(project(&auditing).next, NextStep::Waiting);

        let mut system = UiSnapshot::initial().system().clone();
        system.missing = vec![Prerequisite::VulkanDriver];
        let unsupported = checked(
            installed(),
            vec![file(GamePart::D2, "Game.exe", FileState::Different)],
        )
        .with_host(HostView::Unsupported)
        .with_system(system);
        let check = project(&unsupported);
        assert_eq!(
            check.system,
            SystemCheck::Unsupported {
                reason: "missing-prerequisites".to_owned()
            }
        );
        // No decision, no Play: only Check again.
        assert_eq!(check.next, NextStep::Blocked);
        let failed = installed()
            .with_host(HostView::Unsupported)
            .with_operation(Some(
                OperationView::read_only(
                    OperationPhase::HostAudit,
                    OperationStatusView::Failed,
                    "Launcher service could not establish safe evidence",
                )
                .with_failure("launcher-state-unavailable"),
            ));
        assert_eq!(
            project(&failed).system,
            SystemCheck::Unsupported {
                reason: "launcher-state-unavailable".to_owned()
            }
        );
    }

    #[test]
    fn the_runtime_is_good_missing_or_needs_repair_and_is_never_ignorable() {
        let missing = checked(installed().with_environment_ready(false), Vec::new());
        assert_eq!(project(&missing).runtime, RuntimeCheck::Missing);
        assert_eq!(project(&missing).next, NextStep::FixRuntime);
        let repair = checked(
            installed().with_installation(InstallationStatus::NeedsRuntime),
            vec![file(GamePart::D2, "Game.exe", FileState::Different)],
        );
        assert_eq!(project(&repair).runtime, RuntimeCheck::NeedsRepair);
        // The runtime comes before the game's decision.
        assert_eq!(project(&repair).next, NextStep::FixRuntime);
    }

    #[test]
    fn a_missing_game_chooses_its_source() {
        for status in [
            InstallationStatus::NeedsBaseGame,
            InstallationStatus::NeedsExpansion,
        ] {
            let fresh = installed()
                .with_installation(status)
                .with_environment_ready(false);
            let check = project(&fresh);
            assert_eq!(check.game, PartCheck::Missing { files: Vec::new() });
            assert_eq!(check.pd2, PartCheck::NotChecked);
            assert_eq!(check.next, NextStep::ChooseSource);
        }
    }

    #[test]
    fn each_part_gets_its_own_decision_and_ignore_only_for_readable_mismatches() {
        let check = project(&checked(
            installed(),
            vec![
                file(GamePart::D2, "Game.exe", FileState::Different),
                file(GamePart::Lod, "d2exp.mpq", FileState::Different),
                file(GamePart::Pd2, "ProjectD2/Game.exe", FileState::Missing),
            ],
        ));
        assert_eq!(
            check.game,
            PartCheck::Mismatch {
                files: vec![
                    PartFile {
                        path: "Game.exe".to_owned(),
                        state: PartFileState::Different
                    },
                    PartFile {
                        path: "d2exp.mpq".to_owned(),
                        state: PartFileState::Different
                    },
                ]
            }
        );
        assert_eq!(
            check.pd2,
            PartCheck::Missing {
                files: vec![PartFile {
                    path: "ProjectD2/Game.exe".to_owned(),
                    state: PartFileState::Missing
                }]
            }
        );
        assert_eq!(
            check.next,
            NextStep::Decide {
                game: Some(Decision {
                    ignore: true,
                    fix: true,
                    needs: None
                }),
                pd2: Some(Decision {
                    ignore: false,
                    fix: true,
                    needs: None
                }),
            }
        );
        assert_eq!(GamePart::Lod.file_part(), FilePart::Game);
    }

    #[test]
    fn missing_or_unreadable_files_are_never_ignorable_beside_a_mismatch() {
        for (state, expected) in [
            (FileState::Missing, "missing"),
            (FileState::Unreadable, "unreadable"),
        ] {
            let check = project(&checked(
                installed(),
                vec![
                    file(GamePart::D2, "Game.exe", FileState::Different),
                    file(GamePart::D2, "d2data.mpq", state),
                ],
            ));
            let json = serde_json::to_value(&check.game).unwrap();
            assert_eq!(json["state"], expected);
            assert_eq!(
                check.decision(FilePart::Game),
                Some(Decision {
                    ignore: false,
                    fix: true,
                    needs: None
                })
            );
            assert_eq!(check.decision(FilePart::Pd2), None);
        }
    }

    #[test]
    fn ignored_files_are_shown_as_ignored_until_they_change() {
        let problems = vec![file(
            GamePart::Pd2,
            "ProjectD2/Game.exe",
            FileState::Different,
        )];
        let ignored = IgnoredFiles::default()
            .ignore(FilePart::Pd2, &problems)
            .unwrap();
        let check = project(&checked(installed(), problems).with_ignored_files(ignored.clone()));
        assert_eq!(
            check.pd2,
            PartCheck::Ignored {
                files: vec![PartFile {
                    path: "ProjectD2/Game.exe".to_owned(),
                    state: PartFileState::Ignored
                }]
            }
        );
        assert_eq!(check.next, NextStep::Play);
        // The file changed: asked again.
        let mut changed = file(GamePart::Pd2, "ProjectD2/Game.exe", FileState::Different);
        changed.identity = Some(FileIdentity {
            size: 8,
            digest: "sha256:other".to_owned(),
        });
        let check = project(&checked(installed(), vec![changed]).with_ignored_files(ignored));
        assert!(matches!(check.pd2, PartCheck::Mismatch { .. }));
        assert_eq!(
            check.decision(FilePart::Pd2),
            Some(Decision {
                ignore: true,
                fix: true,
                needs: None
            })
        );
    }

    #[test]
    fn a_pd2_update_is_not_damage() {
        let ready = checked(installed(), Vec::new()).with_update(UpdateStatus::Available);
        let check = project(&ready);
        assert!(check.pd2_update_available);
        assert_eq!(check.pd2, PartCheck::Good);
        assert_eq!(check.next, NextStep::Play);
    }

    #[test]
    fn without_pd2s_manifest_pd2_is_not_checked() {
        let snapshot = installed().with_startup_file_check(Some(GameFileCheckView::Done {
            bytes: 1,
            pd2_checked: false,
            checked: 1,
            good: 1,
            problems: Vec::new(),
        }));
        let check = project(&snapshot);
        assert_eq!(check.game, PartCheck::Good);
        assert_eq!(check.pd2, PartCheck::NotChecked);
    }

    #[test]
    fn a_running_check_or_job_waits_and_damage_beyond_files_repairs() {
        let running = installed().with_game_file_check(Some(GameFileCheckView::Running {
            done_bytes: 1,
            total_bytes: 2,
        }));
        assert_eq!(project(&running).next, NextStep::Waiting);
        let job = checked(installed(), Vec::new()).with_active_job(Some(ActiveJobView::FixGame));
        assert_eq!(project(&job).next, NextStep::Waiting);
        for snapshot in [
            installed().with_installation(InstallationStatus::RepairRequired),
            installed().with_journal(true),
            installed().with_game_folder(Some(GameFolderView {
                path: "/games/Diablo II".into(),
                available: false,
            })),
        ] {
            assert_eq!(project(&snapshot).next, NextStep::Repair);
        }
        let failed = installed()
            .with_startup_file_check(Some(GameFileCheckView::Failed("game-file-check-stopped")));
        assert_eq!(project(&failed).next, NextStep::Check);
    }

    #[test]
    fn a_stopped_fix_says_what_its_next_fix_needs() {
        let stopped = |job, failure: &'static str| {
            checked(
                installed(),
                vec![
                    file(GamePart::D2, "Game.exe", FileState::Different),
                    file(GamePart::Pd2, "ProjectD2/D2.dll", FileState::Different),
                ],
            )
            .with_operation(Some(
                OperationView::mutating(
                    OperationPhase::Repair,
                    OperationStatusView::Failed,
                    "Operation complete",
                )
                .with_job(job)
                .with_failure(failure),
            ))
        };
        let needs = |snapshot: &UiSnapshot, part| {
            project(snapshot)
                .decision(part)
                .and_then(|decision| decision.needs)
        };
        let keys = stopped(ActiveJobView::FixGame, "game-keys-unreadable");
        assert_eq!(needs(&keys, FilePart::Game), Some(FixNeeds::Keys));
        assert_eq!(needs(&keys, FilePart::Pd2), None);
        let refused = stopped(ActiveJobView::FixGame, "expansion-key-not-valid");
        assert_eq!(needs(&refused, FilePart::Game), Some(FixNeeds::Keys));
        let update = stopped(ActiveJobView::FixPd2, "pd2-update-required");
        assert_eq!(needs(&update, FilePart::Pd2), Some(FixNeeds::Update));
        assert_eq!(needs(&update, FilePart::Game), None);
        let not_listed = stopped(ActiveJobView::FixPd2, "fix-file-not-in-manifest");
        assert_eq!(needs(&not_listed, FilePart::Pd2), None);
        assert_eq!(
            needs(
                &not_listed.with_update(UpdateStatus::Available),
                FilePart::Pd2
            ),
            Some(FixNeeds::Update)
        );
        let other = stopped(ActiveJobView::FixPd2, "pd2-download-failed");
        assert_eq!(needs(&other, FilePart::Pd2), None);
    }

    #[test]
    fn files_to_fix_are_the_parts_open_files() {
        let problems = vec![
            file(GamePart::D2, "Game.exe", FileState::Different),
            file(GamePart::Pd2, "ProjectD2/a.dll", FileState::Different),
            file(GamePart::Pd2, "ProjectD2/b.dll", FileState::Unreadable),
        ];
        let ignored = IgnoredFiles::default()
            .ignore(FilePart::Game, &problems)
            .unwrap();
        let snapshot = checked(installed(), problems).with_ignored_files(ignored);
        assert!(files_to_fix(&snapshot, FilePart::Game).is_empty());
        assert_eq!(
            files_to_fix(&snapshot, FilePart::Pd2),
            ["ProjectD2/a.dll", "ProjectD2/b.dll"]
        );
    }
}
