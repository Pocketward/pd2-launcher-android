//! Check game files: each file of Diablo II, Lord of Destruction and
//! Project Diablo 2 against its official copy. Good, Different or Missing,
//! with its part. It only reports: it never blocks Play and never repairs.
//!
//! Diablo II's and Lord of Destruction's files are compared with a fixed
//! reference (`game_file_reference.json`), made one time from a native
//! install of the pinned installers (the ignored test
//! `generate_the_reference_from_a_native_install` below), never at run time.
//! An archive (`.mpq`) is compared by its members as it stores them
//! ([`crate::blizzard::RawMember`]; a member in sectors without the few
//! bytes Blizzard's installer leaves after its last sector): their count
//! and one digest ([`members_digest`]). The native install stores the
//! members it adds as Blizzard's installer does, so a real Blizzard install
//! and a native install read the same. Its own metadata members are left out (Blizzard's
//! installer and the native install keep `(attributes)` differently), and
//! in the two archives that get the CD key and the owner name
//! (`d2data.mpq` and `d2char.mpq`) those members too, since they differ
//! per install. Every other file is compared whole by its size and SHA-256. Project Diablo 2's files are compared
//! with the accepted manifest by MD5, as the audit's client check does;
//! the files that the player or the official launcher changes by design are
//! checked only for presence. Any other file is not looked at.
//!
//! Every file opens beneath the game folder without following a link
//! ([`GameTree::open_regular`]); a file that cannot be opened or read (a
//! link, a folder in its place, a read error) is Unreadable, never
//! Different: only a file whose bytes were read has an identity the player
//! can choose to ignore ([`IgnoredFiles`]).

use std::{
    collections::BTreeMap,
    fs::File,
    io::{self, Read},
    sync::OnceLock,
};

use md5::Md5;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use crate::{
    audit::{AcceptedClientManifest, GameTree, is_known_protected, is_official_launcher_file},
    blizzard::{
        Archive, BASE_GAME_PLAN, BASE_KEY_MEMBER, EXPANSION_KEY_MEMBER, EXPANSION_PLAN,
        OWNER_MEMBER, RawMember,
    },
    manifest::hex,
};

const REFERENCE_JSON: &str = include_str!("game_file_reference.json");

/// The archive's own metadata members, left out of every archive: they
/// describe the archive, not the game's data.
const METADATA_MEMBERS: [&str; 3] = ["(attributes)", "(listfile)", "(signature)"];

/// The members of the keyed archives that differ per install: the CD keys
/// and the owner name, which the install writes.
const PER_INSTALL_MEMBERS: [&str; 3] = [BASE_KEY_MEMBER, EXPANSION_KEY_MEMBER, OWNER_MEMBER];

/// Whether the archive `path` gets the CD key and the owner name.
fn is_keyed(path: &str) -> bool {
    [BASE_GAME_PLAN.container, EXPANSION_PLAN.container]
        .iter()
        .any(|container| container.eq_ignore_ascii_case(path))
}

/// The game part a file belongs to.
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum GamePart {
    D2,
    Lod,
    Pd2,
}

impl GamePart {
    /// The part the player decides on for this file.
    pub(crate) const fn file_part(self) -> FilePart {
        match self {
            Self::D2 | Self::Lod => FilePart::Game,
            Self::Pd2 => FilePart::Pd2,
        }
    }
}

/// The two parts whose mismatched files the player ignores or fixes, each
/// fixed from its own backend: the game (Diablo II and Lord of
/// Destruction, from Blizzard's installer) and Project Diablo 2 (from
/// PD2's file server).
#[derive(Clone, Copy, Debug, Deserialize, Eq, Ord, PartialEq, PartialOrd, Serialize)]
#[serde(rename_all = "snake_case")]
pub(crate) enum FilePart {
    Game,
    Pd2,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum FileState {
    Good,
    /// Read whole, and not the official file.
    Different,
    Missing,
    /// There, but it could not be opened as a regular file or read.
    Unreadable,
}

/// What the check read of a Different file: its size and the digest it
/// compared (`sha256:…`, `md5:…` or `members:<count>:…`). The same bytes
/// give the same identity; Ignore records it.
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct FileIdentity {
    pub(crate) size: u64,
    pub(crate) digest: String,
}

/// One file the check looked at.
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct CheckedFile {
    pub(crate) part: GamePart,
    /// Below the game folder, as the reference or the manifest names it
    /// (`Game.exe`, `ProjectD2/Game.exe`).
    pub(crate) path: String,
    pub(crate) state: FileState,
    /// Set exactly when the file is Different.
    pub(crate) identity: Option<FileIdentity>,
}

impl CheckedFile {
    /// A file as the check reports it; a Different one with an identity
    /// made from its path.
    #[cfg(test)]
    pub(crate) fn sample(part: GamePart, path: &str, state: FileState) -> Self {
        Self {
            part,
            path: path.to_owned(),
            state,
            identity: (state == FileState::Different).then(|| FileIdentity {
                size: path.len() as u64,
                digest: format!("sha256:{}", hex(&Sha256::digest(path.as_bytes()))),
            }),
        }
    }

    /// A file the player may ignore: read whole, and different.
    pub(crate) fn ignorable(&self) -> bool {
        self.state == FileState::Different && self.identity.is_some()
    }
}

/// The player ignored these mismatched files, by part: each with the
/// identity it had then. A file is ignored only while it still has that
/// identity; a changed file is asked about again. Ignoring never turns a
/// check off.
#[derive(Clone, Debug, Default, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct IgnoredFiles {
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    game: BTreeMap<String, FileIdentity>,
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pd2: BTreeMap<String, FileIdentity>,
}

/// Ignore needs every not-good file of the part to be a readable mismatch.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) struct NotIgnorable;

impl IgnoredFiles {
    fn of(&self, part: FilePart) -> &BTreeMap<String, FileIdentity> {
        match part {
            FilePart::Game => &self.game,
            FilePart::Pd2 => &self.pd2,
        }
    }

    /// `file` is Different with the identity the player ignored.
    pub(crate) fn ignores(&self, file: &CheckedFile) -> bool {
        file.state == FileState::Different
            && file.identity.is_some()
            && self.of(file.part.file_part()).get(&file.path) == file.identity.as_ref()
    }

    /// Ignore the not-good files of `part` among `files`, as they are now:
    /// they replace what was ignored of that part. Refused unless there is
    /// one and every one is a readable mismatch.
    pub(crate) fn ignore(
        &self,
        part: FilePart,
        files: &[CheckedFile],
    ) -> Result<Self, NotIgnorable> {
        let mut ignored = BTreeMap::new();
        for file in files
            .iter()
            .filter(|file| file.part.file_part() == part && file.state != FileState::Good)
        {
            match (&file.identity, file.ignorable()) {
                (Some(identity), true) => {
                    ignored.insert(file.path.clone(), identity.clone());
                }
                _ => return Err(NotIgnorable),
            }
        }
        if ignored.is_empty() {
            return Err(NotIgnorable);
        }
        let mut next = self.clone();
        match part {
            FilePart::Game => next.game = ignored,
            FilePart::Pd2 => next.pd2 = ignored,
        }
        Ok(next)
    }
}

/// The check was stopped before its end.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) struct Stopped;

/// What one check found.
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct GameFileReport {
    pub(crate) files: Vec<CheckedFile>,
    /// Project Diablo 2's files were compared with its current manifest;
    /// without one, only Diablo II's and Lord of Destruction's were.
    pub(crate) pd2_checked: bool,
}

/// How long the check waits for PD2's current manifest.
pub(crate) const MANIFEST_WAIT: std::time::Duration = std::time::Duration::from_secs(20);

/// `fetch` on its own thread, waited for at most `wait`: `None` when it
/// fails, takes longer, or cannot start. `stopped` ends the wait at once;
/// the thread then ends by itself (its own request time limit).
pub(crate) fn fetch_within<T: Send + 'static>(
    fetch: impl FnOnce() -> Option<T> + Send + 'static,
    wait: std::time::Duration,
    stopped: &dyn Fn() -> bool,
) -> Result<Option<T>, Stopped> {
    use std::sync::mpsc::{RecvTimeoutError, sync_channel};
    let (sender, receiver) = sync_channel(1);
    if std::thread::Builder::new()
        .name("pd2-game-file-manifest".to_owned())
        .spawn(move || {
            let _ = sender.send(fetch());
        })
        .is_err()
    {
        return Ok(None);
    }
    let deadline = std::time::Instant::now() + wait;
    loop {
        if stopped() {
            return Err(Stopped);
        }
        let left = deadline.saturating_duration_since(std::time::Instant::now());
        if left.is_zero() {
            return Ok(None);
        }
        match receiver.recv_timeout(left.min(std::time::Duration::from_millis(20))) {
            Ok(found) => return Ok(found),
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => return Ok(None),
        }
    }
}

/// The official Diablo II and Lord of Destruction files.
#[derive(Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Reference {
    pub(crate) files: Vec<ReferenceFile>,
}

/// One file in the game folder's root.
#[derive(Debug, Deserialize, Eq, PartialEq, Serialize)]
pub(crate) struct ReferenceFile {
    pub(crate) path: String,
    /// The install script that writes it last.
    pub(crate) part: GamePart,
    #[serde(flatten)]
    pub(crate) identity: Identity,
}

#[derive(Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(untagged)]
pub(crate) enum Identity {
    Whole {
        size: u64,
        sha256: String,
    },
    /// The archive's comparable members: their count and
    /// [`members_digest`].
    Members {
        members_sha256: String,
        members: u32,
        /// Other layouts of the same members that are just as correct. Our
        /// native install before 2026-11-08 stored the members it adds to
        /// the keyed archives uncompressed, where Blizzard's installer
        /// compresses them: the same content, other stored bytes. Read once
        /// from such an install; the test `generate_the_reference_from_a_native_install`
        /// keeps them.
        #[serde(default, skip_serializing_if = "Vec::is_empty")]
        older_layouts: Vec<Layout>,
    },
}

/// An archive's comparable members in one layout: their count and
/// [`members_digest`].
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct Layout {
    pub(crate) members_sha256: String,
    pub(crate) members: u32,
}

/// The embedded reference, parsed once.
pub(crate) fn reference() -> &'static Reference {
    static REFERENCE: OnceLock<Reference> = OnceLock::new();
    REFERENCE.get_or_init(|| {
        serde_json::from_str(REFERENCE_JSON).expect("the embedded game-file reference is valid")
    })
}

/// An archive's members as the reference compares them: sorted, without
/// the metadata members and, for a `keyed` archive, the members that
/// differ per install.
pub(crate) fn comparable_members(members: &[RawMember], keyed: bool) -> Vec<RawMember> {
    let left_out: Vec<(u32, u32)> = METADATA_MEMBERS
        .iter()
        .chain(if keyed { &PER_INSTALL_MEMBERS[..] } else { &[] })
        .map(|name| {
            (
                crate::blizzard::mpq_hash(name, 1),
                crate::blizzard::mpq_hash(name, 2),
            )
        })
        .collect();
    members
        .iter()
        .filter(|member| !left_out.contains(&(member.hash_a, member.hash_b)))
        .copied()
        .collect()
}

/// The archive's comparable members as the reference keeps them: their
/// count, and the hex SHA-256 over this encoding of each, in sorted order
/// (all little-endian, 54 bytes per member, nothing between members):
/// `hash_a` u32, `hash_b` u32, `locale` u16, `flags` u32, `size` u64, then
/// the 32 bytes of the SHA-256 of its stored bytes (as
/// [`crate::blizzard::RawMember`] reads them).
pub(crate) fn members_digest(members: &[RawMember], keyed: bool) -> (u32, String) {
    let comparable = comparable_members(members, keyed);
    let mut hasher = Sha256::new();
    for member in &comparable {
        hasher.update(member.hash_a.to_le_bytes());
        hasher.update(member.hash_b.to_le_bytes());
        hasher.update(member.locale.to_le_bytes());
        hasher.update(member.flags.to_le_bytes());
        hasher.update(u64::from(member.size).to_le_bytes());
        hasher.update(member.sha256_raw);
    }
    (
        u32::try_from(comparable.len()).unwrap_or(u32::MAX),
        hex(&hasher.finalize()),
    )
}

/// How one file is compared.
enum Expected<'a> {
    Whole {
        size: u64,
        sha256: &'a str,
    },
    /// Any of these (count, digest) pairs: the reference's layout first.
    Members {
        accepted: Vec<(u32, &'a str)>,
        keyed: bool,
    },
    Md5([u8; 16]),
    /// Only that it is there.
    Present,
}

/// [`check_against`] with the embedded reference and, when there is one,
/// PD2's current manifest.
pub(crate) fn check(
    game: &GameTree<'_>,
    manifest: Option<&AcceptedClientManifest>,
    stopped: &dyn Fn() -> bool,
    progress: &mut dyn FnMut(u64, u64),
) -> Result<GameFileReport, Stopped> {
    Ok(GameFileReport {
        files: check_against(reference(), game, manifest, stopped, progress)?,
        pd2_checked: manifest.is_some(),
    })
}

/// Every file of `reference` and `manifest` in `game`, in that order;
/// without a manifest, only the reference's. `progress` gets the bytes
/// read and the bytes to read; `stopped` ends the check between reads.
pub(crate) fn check_against(
    reference: &Reference,
    game: &GameTree<'_>,
    manifest: Option<&AcceptedClientManifest>,
    stopped: &dyn Fn() -> bool,
    progress: &mut dyn FnMut(u64, u64),
) -> Result<Vec<CheckedFile>, Stopped> {
    let mut planned: Vec<(GamePart, String, Expected<'_>)> = reference
        .files
        .iter()
        .map(|file| {
            let expected = match &file.identity {
                Identity::Whole { size, sha256 } => Expected::Whole {
                    size: *size,
                    sha256,
                },
                Identity::Members {
                    members_sha256,
                    members,
                    older_layouts,
                } => Expected::Members {
                    accepted: std::iter::once((*members, members_sha256.as_str()))
                        .chain(
                            older_layouts
                                .iter()
                                .map(|layout| (layout.members, layout.members_sha256.as_str())),
                        )
                        .collect(),
                    keyed: is_keyed(&file.path),
                },
            };
            (file.part, file.path.clone(), expected)
        })
        .collect();
    for (path, digest) in manifest.into_iter().flat_map(AcceptedClientManifest::files) {
        let expected =
            if is_known_protected(path.as_str()) || is_official_launcher_file(path.as_str()) {
                Expected::Present
            } else {
                Expected::Md5(digest.bytes())
            };
        planned.push((
            GamePart::Pd2,
            format!("ProjectD2/{}", path.as_str()),
            expected,
        ));
    }

    // Every file's size first, for the total. Every file but one only
    // looked for is read whole, a different one too: its identity is what
    // Ignore records. Each file is open only while it is looked at.
    let mut sized = Vec::with_capacity(planned.len());
    let mut total = 0;
    for (part, path, expected) in planned {
        let read = match open(game, &path) {
            Err(state) => Err(state),
            Ok((_, length)) => match &expected {
                Expected::Present => Err(FileState::Good),
                _ => {
                    total += length;
                    Ok(length)
                }
            },
        };
        sized.push((part, path, expected, read));
    }

    let mut done = 0;
    progress(done, total);
    let mut checked = Vec::with_capacity(sized.len());
    for (part, path, expected, read) in sized {
        // `Err`: the state is known without a read. A file that changed
        // since its size was taken is read as it is now.
        let (state, identity) = match read
            .and_then(|length| open(game, &path).map(|(file, now)| (file, length, now)))
        {
            Err(state) => (state, None),
            Ok((file, length, now)) => {
                let base = done;
                let found = read_state(file, now, &expected, stopped, &mut |read| {
                    progress(base + read.min(length), total);
                })?;
                done = base + length;
                progress(done, total);
                found
            }
        };
        checked.push(CheckedFile {
            part,
            path,
            state,
            identity,
        });
    }
    Ok(checked)
}

/// `path` open to read, and its size; Missing or Unreadable when it
/// cannot be.
fn open(game: &GameTree<'_>, path: &str) -> Result<(File, u64), FileState> {
    match game.open_regular(path) {
        Err(error) if error.kind() == io::ErrorKind::NotFound => Err(FileState::Missing),
        Err(_) => Err(FileState::Unreadable),
        Ok(file) => match file.metadata() {
            Ok(metadata) => Ok((file, metadata.len())),
            Err(_) => Err(FileState::Unreadable),
        },
    }
}

/// Good, Different with its identity, or Unreadable: `file` (of `size`
/// bytes) against `expected`.
fn read_state(
    file: File,
    size: u64,
    expected: &Expected<'_>,
    stopped: &dyn Fn() -> bool,
    progress: &mut dyn FnMut(u64),
) -> Result<(FileState, Option<FileIdentity>), Stopped> {
    let found = |same: bool, digest: String| {
        if same {
            (FileState::Good, None)
        } else {
            (FileState::Different, Some(FileIdentity { size, digest }))
        }
    };
    let unreadable = (FileState::Unreadable, None);
    Ok(match expected {
        Expected::Whole {
            size: expected_size,
            sha256,
        } => match digest::<Sha256>(file, stopped, progress)? {
            None => unreadable,
            Some(digest) => found(
                size == *expected_size && digest == *sha256,
                format!("sha256:{digest}"),
            ),
        },
        Expected::Md5(md5) => match digest::<Md5>(file, stopped, progress)? {
            None => unreadable,
            Some(digest) => found(digest == hex(md5), format!("md5:{digest}")),
        },
        Expected::Members { accepted, keyed } => {
            use crate::blizzard::MpqError;
            let Ok(whole) = file.try_clone() else {
                return Ok(unreadable);
            };
            let members = match Archive::open(file) {
                Ok(archive) => archive.raw_members(stopped, progress),
                Err(error) => Err(error),
            };
            match members {
                Ok(members) => {
                    let (count, sha256) = members_digest(&members, *keyed);
                    let same = accepted
                        .iter()
                        .any(|(members, digest)| *members == count && *digest == sha256);
                    found(same, format!("members:{count}:{sha256}"))
                }
                Err(MpqError::Stopped) => return Err(Stopped),
                // Not an archive this reads, or one cut short: by its
                // bytes, Unreadable only when those cannot be read.
                Err(_) => {
                    let mut whole = whole;
                    if io::Seek::rewind(&mut whole).is_err() {
                        return Ok(unreadable);
                    }
                    match digest::<Sha256>(whole, stopped, progress)? {
                        None => unreadable,
                        Some(digest) => found(false, format!("sha256:{digest}")),
                    }
                }
            }
        }
        Expected::Present => (FileState::Good, None),
    })
}

/// The hex digest of `file`'s bytes; `None` when a read fails.
fn digest<D: Digest>(
    mut file: File,
    stopped: &dyn Fn() -> bool,
    progress: &mut dyn FnMut(u64),
) -> Result<Option<String>, Stopped> {
    let mut hasher = D::new();
    let mut buffer = vec![0_u8; 1 << 20];
    let mut read = 0;
    loop {
        if stopped() {
            return Err(Stopped);
        }
        let count = match file.read(&mut buffer) {
            Ok(0) => break,
            Ok(count) => count,
            Err(error) if error.kind() == io::ErrorKind::Interrupted => continue,
            Err(_) => return Ok(None),
        };
        hasher.update(&buffer[..count]);
        read += count as u64;
        progress(read);
    }
    Ok(Some(hex(&hasher.finalize())))
}

#[cfg(test)]
mod tests {
    use std::path::Path;

    use super::*;
    use crate::{
        RelativeGamePath,
        audit::{ClientFileExpectation, Md5Digest},
        blizzard::build_test_archive,
        safe_fs::Directory,
    };

    fn sha256(data: &[u8]) -> String {
        hex(&Sha256::digest(data))
    }

    fn md5(data: &[u8]) -> Md5Digest {
        Md5Digest::parse_hex(&hex(&Md5::digest(data))).unwrap()
    }

    fn manifest(files: &[(&str, &[u8])]) -> AcceptedClientManifest {
        AcceptedClientManifest::new(files.iter().map(|(path, data)| {
            ClientFileExpectation::new(RelativeGamePath::parse(path).unwrap(), md5(data))
        }))
        .unwrap()
    }

    fn members_of(bytes: &[u8], keyed: bool) -> Identity {
        let mut file = tempfile::NamedTempFile::new().unwrap();
        io::Write::write_all(&mut file, bytes).unwrap();
        let archive = Archive::open(file.reopen().unwrap()).unwrap();
        let (members, members_sha256) =
            members_digest(&archive.raw_members(&|| false, &mut |_| {}).unwrap(), keyed);
        Identity::Members {
            members_sha256,
            members,
            older_layouts: Vec::new(),
        }
    }

    /// A game folder with every file as the reference and the manifest
    /// name it, the keyed archive with one install's key and owner.
    struct Fixture {
        folder: tempfile::TempDir,
        reference: Reference,
        manifest: AcceptedClientManifest,
    }

    const PD2_GAME: &[u8] = b"pd2 game.exe";
    const PD2_DLL: &[u8] = b"ProjectDiablo.dll";

    fn keyed_archive(key: &[u8]) -> Vec<u8> {
        build_test_archive(
            &[
                (r"data\global\a.txt", b"official", false),
                (r"data\global\b.bin", &[7_u8; 5000], true),
                (BASE_KEY_MEMBER, key, false),
                (OWNER_MEMBER, b"Player", false),
            ],
            16,
            3,
        )
    }

    fn fixture() -> Fixture {
        let folder = tempfile::tempdir().unwrap();
        std::fs::write(folder.path().join("Game.exe"), b"d2 game").unwrap();
        std::fs::write(folder.path().join("Patch_D2.mpq"), b"lod patch").unwrap();
        std::fs::write(folder.path().join("d2data.mpq"), keyed_archive(b"KEY-ONE")).unwrap();
        std::fs::create_dir(folder.path().join("ProjectD2")).unwrap();
        std::fs::write(folder.path().join("ProjectD2/Game.exe"), PD2_GAME).unwrap();
        std::fs::write(folder.path().join("ProjectD2/ProjectDiablo.dll"), PD2_DLL).unwrap();
        // Changed by the player by design.
        std::fs::write(folder.path().join("ProjectD2/loot.filter"), b"my filter").unwrap();
        // Neither in the reference nor in the manifest.
        std::fs::write(folder.path().join("BnetLog.txt"), b"log").unwrap();
        let reference = Reference {
            files: vec![
                ReferenceFile {
                    path: "Game.exe".to_owned(),
                    part: GamePart::D2,
                    identity: Identity::Whole {
                        size: 7,
                        sha256: sha256(b"d2 game"),
                    },
                },
                ReferenceFile {
                    path: "patch_d2.mpq".to_owned(),
                    part: GamePart::Lod,
                    identity: Identity::Whole {
                        size: 9,
                        sha256: sha256(b"lod patch"),
                    },
                },
                ReferenceFile {
                    path: "d2data.mpq".to_owned(),
                    part: GamePart::D2,
                    identity: members_of(&keyed_archive(b"OTHER-INSTALL-KEY"), true),
                },
            ],
        };
        let manifest = manifest(&[
            ("Game.exe", PD2_GAME),
            ("ProjectDiablo.dll", PD2_DLL),
            ("loot.filter", b"the official filter"),
        ]);
        Fixture {
            folder,
            reference,
            manifest,
        }
    }

    impl Fixture {
        fn files(&self) -> Vec<CheckedFile> {
            let directory = Directory::open(self.folder.path()).unwrap();
            let game = GameTree::external(&directory);
            check_against(
                &self.reference,
                &game,
                Some(&self.manifest),
                &|| false,
                &mut |_, _| {},
            )
            .unwrap()
        }

        fn check(&self) -> Vec<(GamePart, String, FileState)> {
            self.files()
                .into_iter()
                .map(|file| (file.part, file.path, file.state))
                .collect()
        }

        fn state(&self, path: &str) -> FileState {
            self.check()
                .into_iter()
                .find(|(_, found, _)| found == path)
                .unwrap()
                .2
        }

        fn path(&self, relative: &str) -> std::path::PathBuf {
            self.folder.path().join(relative)
        }
    }

    #[test]
    fn an_official_install_is_good_whatever_its_key_and_name_case() {
        let fixture = fixture();
        assert_eq!(
            fixture.check(),
            vec![
                (GamePart::D2, "Game.exe".to_owned(), FileState::Good),
                // On disk `Patch_D2.mpq`: Windows programs match names
                // without regard to case.
                (GamePart::Lod, "patch_d2.mpq".to_owned(), FileState::Good),
                (GamePart::D2, "d2data.mpq".to_owned(), FileState::Good),
                (
                    GamePart::Pd2,
                    "ProjectD2/Game.exe".to_owned(),
                    FileState::Good
                ),
                (
                    GamePart::Pd2,
                    "ProjectD2/ProjectDiablo.dll".to_owned(),
                    FileState::Good
                ),
                // Only that it is there.
                (
                    GamePart::Pd2,
                    "ProjectD2/loot.filter".to_owned(),
                    FileState::Good
                ),
            ]
        );
    }

    #[test]
    fn without_a_manifest_only_diablo_ii_and_lord_of_destruction_are_checked() {
        let fixture = fixture();
        let directory = Directory::open(fixture.folder.path()).unwrap();
        let game = GameTree::external(&directory);
        let checked =
            check_against(&fixture.reference, &game, None, &|| false, &mut |_, _| {}).unwrap();
        assert_eq!(
            checked
                .iter()
                .map(|file| (file.part, file.state))
                .collect::<Vec<_>>(),
            vec![
                (GamePart::D2, FileState::Good),
                (GamePart::Lod, FileState::Good),
                (GamePart::D2, FileState::Good),
            ]
        );
    }

    #[test]
    fn the_current_manifest_comes_from_its_fetch_or_not_at_all() {
        let current = manifest(&[("Game.exe", PD2_GAME), ("ProjectDiablo.dll", PD2_DLL)]);
        let fetched = fetch_within(move || Some(current), MANIFEST_WAIT, &|| false).unwrap();
        let fixture = fixture();
        let directory = Directory::open(fixture.folder.path()).unwrap();
        let game = GameTree::external(&directory);
        // A fake fetch of the current manifest: the PD2 part runs.
        let report = GameFileReport {
            files: check_against(
                &fixture.reference,
                &game,
                fetched.as_ref(),
                &|| false,
                &mut |_, _| {},
            )
            .unwrap(),
            pd2_checked: fetched.is_some(),
        };
        assert!(report.pd2_checked);
        assert_eq!(
            report
                .files
                .iter()
                .filter(|file| file.part == GamePart::Pd2)
                .count(),
            2
        );
        // A failed or slow fetch: none, and a stop ends the wait.
        assert_eq!(
            fetch_within(|| None::<u8>, MANIFEST_WAIT, &|| false),
            Ok(None)
        );
        let slow = || {
            std::thread::sleep(std::time::Duration::from_millis(300));
            Some(1_u8)
        };
        assert_eq!(
            fetch_within(slow, std::time::Duration::from_millis(30), &|| false),
            Ok(None)
        );
        let started = std::time::Instant::now();
        assert_eq!(fetch_within(slow, MANIFEST_WAIT, &|| true), Err(Stopped));
        assert!(started.elapsed() < std::time::Duration::from_millis(250));
    }

    /// PD2's current manifest from PD2's own server, as the check fetches
    /// it: one try, read only, nothing written.
    /// `cargo test --lib the_current_manifest_comes_from -- --ignored --nocapture`.
    #[test]
    #[ignore = "fetches PD2's manifest from its server"]
    fn the_current_manifest_comes_from_pd2s_server() {
        let folder = tempfile::tempdir().unwrap();
        let layout = crate::transaction::UpdateLayout::new(folder.path());
        let started = std::time::Instant::now();
        let manifest = fetch_within(
            move || {
                let mut source = crate::network::SystemPd2Source::with_client_base(
                    crate::manifest::Pd2ClientBase::BuiltIn,
                )
                .ok()?;
                let manifest = crate::update::VerifiedUpdater::with_layout(layout, &mut source)
                    .with_retry_policy(crate::network::RetryPolicy::once())
                    .check()
                    .ok()?;
                manifest.accepted().ok()
            },
            MANIFEST_WAIT,
            &|| false,
        )
        .unwrap()
        .expect("PD2's current manifest");
        eprintln!(
            "game-file check: PD2's current manifest, {} files, in {:.1} s",
            manifest.files().count(),
            started.elapsed().as_secs_f64()
        );
        assert!(std::fs::read_dir(folder.path()).unwrap().next().is_none());
    }

    #[test]
    fn each_part_reports_a_different_or_missing_file() {
        let fixture = fixture();
        std::fs::write(fixture.path("Game.exe"), b"D2 GAME").unwrap();
        std::fs::remove_file(fixture.path("Patch_D2.mpq")).unwrap();
        std::fs::write(fixture.path("ProjectD2/Game.exe"), b"modded").unwrap();
        std::fs::remove_file(fixture.path("ProjectD2/ProjectDiablo.dll")).unwrap();
        assert_eq!(fixture.state("Game.exe"), FileState::Different);
        assert_eq!(fixture.state("patch_d2.mpq"), FileState::Missing);
        assert_eq!(fixture.state("ProjectD2/Game.exe"), FileState::Different);
        assert_eq!(
            fixture.state("ProjectD2/ProjectDiablo.dll"),
            FileState::Missing
        );
        std::fs::remove_file(fixture.path("ProjectD2/loot.filter")).unwrap();
        assert_eq!(fixture.state("ProjectD2/loot.filter"), FileState::Missing);
        std::fs::remove_file(fixture.path("d2data.mpq")).unwrap();
        assert_eq!(fixture.state("d2data.mpq"), FileState::Missing);
    }

    #[test]
    fn an_archives_metadata_members_do_not_count() {
        let data = [9_u8; 3000];
        let members: [(&str, &[u8], bool); 2] = [
            (r"data\global\a.txt", b"official", false),
            (r"data\global\b.bin", &data, true),
        ];
        let without = build_test_archive(&members, 16, 3);
        let with = build_test_archive(
            &[
                members[0],
                ("(attributes)", b"crc32 and times", false),
                members[1],
                ("(listfile)", b"data\\global\\a.txt", false),
            ],
            16,
            3,
        );
        assert_eq!(members_of(&without, false), members_of(&with, false));
        assert_eq!(members_of(&without, true), members_of(&with, true));
        // The key and owner members count, but in a keyed archive.
        let keyed = build_test_archive(
            &[members[0], members[1], (OWNER_MEMBER, b"Player", false)],
            16,
            3,
        );
        assert_ne!(members_of(&without, false), members_of(&keyed, false));
        assert_eq!(members_of(&without, true), members_of(&keyed, true));
    }

    /// The archive `PD2_GAME_FILE_CHECK_ARCHIVE` (such as a `d2sfx.mpq`
    /// from another install) against the reference's archive of the same
    /// name, read only: it must be Good.
    /// `cargo test --release --lib an_archive_from_another -- --ignored --nocapture`.
    #[test]
    #[ignore = "needs an archive from another install"]
    fn an_archive_from_another_install_matches_the_reference() {
        let path = std::path::PathBuf::from(
            std::env::var_os("PD2_GAME_FILE_CHECK_ARCHIVE").expect("an archive"),
        );
        let name = path.file_name().unwrap().to_str().unwrap();
        let file = reference()
            .files
            .iter()
            .find(|file| file.path.eq_ignore_ascii_case(name))
            .expect("an archive the reference names");
        let found = members_of(&std::fs::read(&path).unwrap(), is_keyed(name));
        eprintln!(
            "game-file check: {} is {}",
            path.display(),
            if found == file.identity {
                "Good"
            } else {
                "Different"
            }
        );
        assert_eq!(found, file.identity);
    }

    #[test]
    fn a_keyed_archive_with_another_member_or_no_archive_is_different() {
        let fixture = fixture();
        let changed = build_test_archive(
            &[
                (r"data\global\a.txt", b"modded!!", false),
                (r"data\global\b.bin", &[7_u8; 5000], true),
                (BASE_KEY_MEMBER, b"KEY-ONE", false),
                (OWNER_MEMBER, b"Player", false),
            ],
            16,
            3,
        );
        std::fs::write(fixture.path("d2data.mpq"), changed).unwrap();
        assert_eq!(fixture.state("d2data.mpq"), FileState::Different);
        std::fs::write(fixture.path("d2data.mpq"), b"not an archive").unwrap();
        assert_eq!(fixture.state("d2data.mpq"), FileState::Different);
    }

    /// Our native install before 2026-11-08 stored the added members
    /// uncompressed: the same content as Blizzard's installer writes, other
    /// stored bytes. Its digest as an older layout makes it Good; without
    /// it, it is Different; a changed member stays Different.
    #[test]
    fn an_older_layout_of_a_keyed_archive_is_good_when_the_reference_lists_it() {
        let uncompressed = |a: &[u8]| {
            build_test_archive(
                &[
                    (r"data\global\a.txt", a, false),
                    (r"data\global\b.bin", &[7_u8; 5000], false),
                    (BASE_KEY_MEMBER, b"KEY-TWO", false),
                    (OWNER_MEMBER, b"Someone", false),
                ],
                16,
                3,
            )
        };
        let mut folder = fixture();
        std::fs::write(folder.path("d2data.mpq"), uncompressed(b"official")).unwrap();
        assert_eq!(folder.state("d2data.mpq"), FileState::Different);

        let Identity::Members {
            members_sha256,
            members,
            ..
        } = members_of(&uncompressed(b"official"), true)
        else {
            unreachable!()
        };
        let older = Layout {
            members_sha256,
            members,
        };
        for file in &mut folder.reference.files {
            if let Identity::Members { older_layouts, .. } = &mut file.identity {
                older_layouts.push(older.clone());
            }
        }
        assert_eq!(folder.state("d2data.mpq"), FileState::Good);
        // The reference's own layout stays Good.
        std::fs::write(folder.path("d2data.mpq"), keyed_archive(b"KEY-ONE")).unwrap();
        assert_eq!(folder.state("d2data.mpq"), FileState::Good);
        // A changed member matches no layout.
        std::fs::write(folder.path("d2data.mpq"), uncompressed(b"modded!!")).unwrap();
        assert_eq!(folder.state("d2data.mpq"), FileState::Different);
        // The field round-trips and is left out when empty.
        let json = reference_json(&folder.reference);
        assert!(json.contains("older_layouts"));
        let back: Reference = serde_json::from_str(&json).unwrap();
        assert_eq!(back, folder.reference);
        assert!(!reference_json(&fixture().reference).contains("older_layouts"));
    }

    #[test]
    fn a_link_or_a_folder_in_place_of_a_file_is_unreadable() {
        let fixture = fixture();
        std::fs::remove_file(fixture.path("Game.exe")).unwrap();
        let outside = tempfile::NamedTempFile::new().unwrap();
        std::fs::write(outside.path(), b"d2 game").unwrap();
        std::os::unix::fs::symlink(outside.path(), fixture.path("Game.exe")).unwrap();
        assert_eq!(fixture.state("Game.exe"), FileState::Unreadable);
        std::fs::remove_file(fixture.path("ProjectD2/loot.filter")).unwrap();
        std::fs::create_dir(fixture.path("ProjectD2/loot.filter")).unwrap();
        assert_eq!(
            fixture.state("ProjectD2/loot.filter"),
            FileState::Unreadable
        );
        assert!(
            fixture
                .files()
                .iter()
                .filter(|file| file.state == FileState::Unreadable)
                .all(|file| file.identity.is_none() && !file.ignorable())
        );
    }

    #[test]
    fn a_different_file_has_the_identity_of_its_bytes_whatever_its_size() {
        let fixture = fixture();
        let identity = |path: &str| {
            fixture
                .files()
                .into_iter()
                .find(|file| file.path == path)
                .unwrap()
                .identity
        };
        assert_eq!(identity("Game.exe"), None);
        // Another size is read whole too.
        std::fs::write(fixture.path("Game.exe"), b"a longer d2 game").unwrap();
        assert_eq!(
            identity("Game.exe"),
            Some(FileIdentity {
                size: 16,
                digest: format!("sha256:{}", sha256(b"a longer d2 game")),
            })
        );
        std::fs::write(fixture.path("ProjectD2/Game.exe"), b"modded").unwrap();
        assert_eq!(
            identity("ProjectD2/Game.exe"),
            Some(FileIdentity {
                size: 6,
                digest: format!("md5:{}", hex(&Md5::digest(b"modded"))),
            })
        );
        // An archive by its members; not an archive, by its bytes.
        let changed = keyed_archive(b"KEY-ONE")
            .into_iter()
            .rev()
            .collect::<Vec<u8>>();
        std::fs::write(fixture.path("d2data.mpq"), &changed).unwrap();
        assert_eq!(
            identity("d2data.mpq").unwrap().digest,
            format!("sha256:{}", sha256(&changed))
        );
        let modded = build_test_archive(&[(r"data\global\a.txt", b"modded", false)], 16, 3);
        std::fs::write(fixture.path("d2data.mpq"), &modded).unwrap();
        assert!(
            identity("d2data.mpq")
                .unwrap()
                .digest
                .starts_with("members:1:")
        );
    }

    #[test]
    fn ignored_files_hold_only_while_their_identity_does() {
        let fixture = fixture();
        std::fs::write(fixture.path("Game.exe"), b"D2 GAME").unwrap();
        std::fs::write(fixture.path("ProjectD2/Game.exe"), b"modded").unwrap();
        let files = fixture.files();
        let ignored = IgnoredFiles::default()
            .ignore(FilePart::Game, &files)
            .unwrap();
        let file = |files: &[CheckedFile], path: &str| {
            files.iter().find(|file| file.path == path).unwrap().clone()
        };
        assert!(ignored.ignores(&file(&files, "Game.exe")));
        // Only the part ignored.
        assert!(!ignored.ignores(&file(&files, "ProjectD2/Game.exe")));
        let json = serde_json::to_string(&ignored).unwrap();
        assert_eq!(
            serde_json::from_str::<IgnoredFiles>(&json).unwrap(),
            ignored
        );
        // Changed again: asked again.
        std::fs::write(fixture.path("Game.exe"), b"D2 GAMF").unwrap();
        assert!(!ignored.ignores(&file(&fixture.files(), "Game.exe")));
        // A missing file is never ignorable, nor a part without problems.
        std::fs::remove_file(fixture.path("ProjectD2/ProjectDiablo.dll")).unwrap();
        assert_eq!(
            ignored.ignore(FilePart::Pd2, &fixture.files()),
            Err(NotIgnorable)
        );
        std::fs::write(fixture.path("Game.exe"), b"d2 game").unwrap();
        assert_eq!(
            ignored.ignore(FilePart::Game, &fixture.files()),
            Err(NotIgnorable)
        );
    }

    #[test]
    fn progress_counts_the_bytes_read_and_a_stop_ends_the_check() {
        let fixture = fixture();
        let directory = Directory::open(fixture.folder.path()).unwrap();
        let game = GameTree::external(&directory);
        let mut seen = Vec::new();
        check_against(
            &fixture.reference,
            &game,
            Some(&fixture.manifest),
            &|| false,
            &mut |done, total| seen.push((done, total)),
        )
        .unwrap();
        let archive = std::fs::metadata(fixture.path("d2data.mpq")).unwrap().len();
        // loot.filter is only looked for.
        let total = 7 + 9 + archive + (PD2_GAME.len() + PD2_DLL.len()) as u64;
        assert_eq!(seen.first(), Some(&(0, total)));
        assert_eq!(seen.last(), Some(&(total, total)));
        assert!(seen.windows(2).all(|pair| pair[0].0 <= pair[1].0));
        assert_eq!(
            check_against(
                &fixture.reference,
                &game,
                Some(&fixture.manifest),
                &|| true,
                &mut |_, _| {}
            ),
            Err(Stopped)
        );
    }

    #[test]
    fn the_embedded_reference_has_the_fast_installs_files() {
        let reference = reference();
        let names: Vec<&str> = reference
            .files
            .iter()
            .map(|file| file.path.as_str())
            .collect();
        assert_eq!(names.len(), 17, "{names:?}");
        for (path, part) in [("d2data.mpq", GamePart::D2), ("d2char.mpq", GamePart::Lod)] {
            let file = reference
                .files
                .iter()
                .find(|file| file.path == path)
                .unwrap();
            assert_eq!(file.part, part);
            let Identity::Members {
                members_sha256,
                members,
                ..
            } = &file.identity
            else {
                panic!("{path} is compared by its members");
            };
            assert!(*members > 1000, "{path}: {members} members");
            assert_eq!(members_sha256.len(), 64);
        }
        // Every archive by its members, every other file whole.
        for file in &reference.files {
            assert_eq!(
                matches!(file.identity, Identity::Members { .. }),
                file.path.to_ascii_lowercase().ends_with(".mpq"),
                "{}",
                file.path
            );
        }
        assert_eq!(
            reference
                .files
                .iter()
                .filter(|file| matches!(file.identity, Identity::Whole { .. }))
                .count(),
            6
        );
    }

    /// The pinned installers' Diablo II and Lord of Destruction files, as
    /// a temporary native install of them writes them. With
    /// `PD2_DIRECT_DOWNLOAD_PAYLOADS=<cache/artifacts>`, it writes
    /// `src/game_file_reference.json`. Each file's part is the last install
    /// script to write it (Lord of Destruction's after Diablo II's).
    /// `cargo test --release --lib generate_the_reference -- --ignored --nocapture`.
    #[test]
    #[ignore = "installs the kept payloads and writes the game-file reference"]
    fn generate_the_reference_from_a_native_install() {
        crate::install::with_disposable_native_install(write_reference_from_native_install);
    }

    fn write_reference_from_native_install(payloads: &Path, game: &Path) {
        use crate::blizzard::{
            BASE_GAME_PLAN, EXPANSION_PLAN, Operation, SCRIPT_MEMBER, read_script,
        };
        // Which script writes each root file last, and the keyed archives.
        let mut parts = std::collections::BTreeMap::new();
        let mut keyed = Vec::new();
        for (folder, part, expected) in [
            ("d2-payload", GamePart::D2, BASE_GAME_PLAN),
            ("lod-payload", GamePart::Lod, EXPANSION_PLAN),
        ] {
            let tome = Archive::open(
                File::open(payloads.join(folder).join("Installer Tome.mpq")).unwrap(),
            )
            .unwrap();
            let script = String::from_utf8(tome.member(SCRIPT_MEMBER).unwrap()).unwrap();
            for operation in read_script(&script).unwrap() {
                match operation {
                    Operation::Delete { name } => {
                        parts.remove(&name.to_ascii_lowercase());
                    }
                    Operation::Extract { to, .. } => {
                        parts.insert(to.to_ascii_lowercase(), part);
                    }
                    Operation::Add { container, .. } => {
                        parts.insert(container.to_ascii_lowercase(), part);
                    }
                    Operation::Key { .. } | Operation::Owner { .. } => {}
                }
            }
            keyed.push(expected.container.to_ascii_lowercase());
        }
        let mut names: Vec<String> = std::fs::read_dir(game)
            .unwrap()
            .map(|entry| entry.unwrap().file_name().into_string().unwrap())
            .collect();
        names.sort_by_key(|name| name.to_ascii_lowercase());
        let written: Vec<&String> = parts.keys().collect();
        let found: Vec<String> = names.iter().map(|name| name.to_ascii_lowercase()).collect();
        assert_eq!(
            written,
            found.iter().collect::<Vec<_>>(),
            "the folder holds what the scripts write"
        );
        let files = names
            .iter()
            .map(|name| {
                let path = game.join(name);
                let lower = name.to_ascii_lowercase();
                let identity = if lower.ends_with(".mpq") {
                    let archive = Archive::open(File::open(&path).unwrap()).unwrap();
                    let raw = archive.raw_members(&|| false, &mut |_| {}).unwrap();
                    let is_keyed_here = keyed.contains(&lower);
                    assert_eq!(is_keyed(name), is_keyed_here, "{name}");
                    let (members, members_sha256) = members_digest(&raw, is_keyed_here);
                    if is_keyed_here {
                        assert_eq!(
                            members_digest(&raw, false).0,
                            members + 2,
                            "{name}: one key, one owner"
                        );
                    }
                    // Older layouts are not in this install: kept from the reference.
                    let older_layouts = reference()
                        .files
                        .iter()
                        .find(|file| file.path.eq_ignore_ascii_case(name))
                        .and_then(|file| match &file.identity {
                            Identity::Members { older_layouts, .. } => Some(older_layouts.clone()),
                            Identity::Whole { .. } => None,
                        })
                        .unwrap_or_default();
                    Identity::Members {
                        members_sha256,
                        members,
                        older_layouts,
                    }
                } else {
                    let data = std::fs::read(&path).unwrap();
                    Identity::Whole {
                        size: data.len() as u64,
                        sha256: sha256(&data),
                    }
                };
                ReferenceFile {
                    path: name.clone(),
                    part: parts[&lower],
                    identity,
                }
            })
            .collect();
        let reference = Reference { files };
        let out = Path::new(env!("CARGO_MANIFEST_DIR")).join("src/game_file_reference.json");
        std::fs::write(&out, reference_json(&reference)).unwrap();
        eprintln!(
            "game-file reference: {} files from {} into {}",
            reference.files.len(),
            game.display(),
            out.display()
        );
    }

    /// Diablo II's and Lord of Destruction's files of the game folder
    /// `PD2_GAME_FILE_CHECK_FOLDER` against the embedded reference, read
    /// only, timed: every one must be Good. For a cross-check of the
    /// reference with another install.
    /// `cargo test --release --lib reference_matches -- --ignored --nocapture`.
    #[test]
    #[ignore = "needs an installed game folder"]
    fn the_reference_matches_an_installed_game_folder() {
        let folder = std::path::PathBuf::from(
            std::env::var_os("PD2_GAME_FILE_CHECK_FOLDER").expect("a game folder"),
        );
        let directory = Directory::open(&folder).unwrap();
        let game = GameTree::external(&directory);
        let started = std::time::Instant::now();
        let mut bytes = 0;
        // Without a manifest: only the reference's files.
        let checked = check(&game, None, &|| false, &mut |_, total| bytes = total)
            .unwrap()
            .files;
        let elapsed = started.elapsed();
        assert_eq!(checked.len(), reference().files.len());
        let different: Vec<_> = checked
            .iter()
            .filter(|file| file.state != FileState::Good)
            .collect();
        eprintln!(
            "game-file check: {} Diablo II and Lord of Destruction files of {} in {:.1} s ({} bytes)",
            reference().files.len(),
            folder.display(),
            elapsed.as_secs_f64(),
            bytes
        );
        assert!(different.is_empty(), "{different:?}");
    }

    /// The reference as committed: one file per line, so a change reads as
    /// a diff.
    fn reference_json(reference: &Reference) -> String {
        let mut out = String::from("{\n  \"files\": [\n");
        for (index, file) in reference.files.iter().enumerate() {
            let separator = if index + 1 == reference.files.len() {
                ""
            } else {
                ","
            };
            out.push_str(&format!(
                "    {}{separator}\n",
                serde_json::to_string(file).unwrap()
            ));
        }
        out.push_str("  ]\n}\n");
        out
    }
}
