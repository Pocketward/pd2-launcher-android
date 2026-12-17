//! What the last checks read of the game's files, so that an opening reads
//! only the files that changed since.
//!
//! A record holds what a file's bytes are (its [`FileIdentity`]) with the
//! file's [`Stamp`], never whether the file is good: every check compares
//! the identity with the official file of its own time. A file that is
//! missing or cannot be read has no record. Damage that leaves the stamp as
//! it was shows only to a check that reads every file.

use std::{
    collections::BTreeMap,
    fs::File,
    io,
    os::unix::fs::MetadataExt,
    time::{Duration, SystemTime, UNIX_EPOCH},
};

use serde::{Deserialize, Serialize};

use super::FileIdentity;

/// Raise it when a [`Reading`] gives other identities for the same bytes:
/// the records of another format count for nothing.
const FORMAT: u32 = 1;

/// A file whose stamp is newer than this when it is read gets no record: a
/// write right after the read could leave the same time (exFAT and FAT keep
/// times in steps of up to 2 s).
const SETTLED: Duration = Duration::from_secs(2);

/// Which files a check reads.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum ReadScope {
    /// Those without a record of what they are now.
    Changed,
    Everything,
}

/// How a file's bytes become its identity.
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "snake_case")]
pub(super) enum Reading {
    Sha256,
    Md5,
    Members,
    /// An archive's members without those that differ per install.
    KeyedMembers,
}

/// What any write to a file, and any other file in its place, changes. A
/// program can set the modified time back, but not the changed one.
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub(super) struct Stamp {
    inode: u64,
    size: u64,
    /// Seconds and nanoseconds since 1970.
    modified: (i64, i64),
    changed: (i64, i64),
}

impl Stamp {
    pub(super) fn of(file: &File) -> io::Result<Self> {
        let metadata = file.metadata()?;
        Ok(Self {
            inode: metadata.ino(),
            size: metadata.len(),
            modified: (metadata.mtime(), metadata.mtime_nsec()),
            changed: (metadata.ctime(), metadata.ctime_nsec()),
        })
    }

    pub(super) const fn size(&self) -> u64 {
        self.size
    }

    /// The file had not changed for [`SETTLED`] at `now`.
    fn settled(&self, now: SystemTime) -> bool {
        let Some(before) = now
            .checked_sub(SETTLED)
            .and_then(|time| time.duration_since(UNIX_EPOCH).ok())
        else {
            return false;
        };
        let before = (
            i64::try_from(before.as_secs()).unwrap_or(i64::MAX),
            i64::from(before.subsec_nanos()),
        );
        self.changed < before && self.modified < before
    }
}

#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
struct FileRead {
    stamp: Stamp,
    reading: Reading,
    identity: FileIdentity,
}

/// The files that the last checks read, by their path below the game folder.
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub(crate) struct FileReads {
    format: u32,
    files: BTreeMap<String, FileRead>,
}

impl Default for FileReads {
    fn default() -> Self {
        Self {
            format: FORMAT,
            files: BTreeMap::new(),
        }
    }
}

impl FileReads {
    /// The records as stored; none when they have another format.
    pub(crate) fn current(self) -> Self {
        if self.format == FORMAT {
            self
        } else {
            Self::default()
        }
    }

    /// What `path` was when it was last read by `reading`, if its stamp
    /// still is the one it had then.
    pub(super) fn known(
        &self,
        path: &str,
        reading: Reading,
        stamp: &Stamp,
    ) -> Option<&FileIdentity> {
        self.files
            .get(path)
            .filter(|read| read.reading == reading && read.stamp == *stamp)
            .map(|read| &read.identity)
    }

    /// `path` was read, which began at `began` with the file as `stamp`, and
    /// is `identity`; `after`: its stamp once read.
    pub(super) fn record(
        &mut self,
        path: &str,
        reading: Reading,
        (stamp, after): (Stamp, Option<Stamp>),
        began: SystemTime,
        identity: &FileIdentity,
    ) {
        if after == Some(stamp) && stamp.settled(began) {
            self.files.insert(
                path.to_owned(),
                FileRead {
                    stamp,
                    reading,
                    identity: identity.clone(),
                },
            );
        } else {
            self.forget(path);
        }
    }

    pub(super) fn forget(&mut self, path: &str) {
        self.files.remove(path);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_file_written_just_before_its_read_is_not_settled() {
        let file = tempfile::tempfile().unwrap();
        let stamp = Stamp::of(&file).unwrap();
        assert!(!stamp.settled(SystemTime::now()));
        assert!(stamp.settled(SystemTime::now() + Duration::from_secs(3)));
        // A clock set back says nothing about the file.
        assert!(!stamp.settled(SystemTime::now() - Duration::from_secs(3600)));
    }

    #[test]
    fn records_of_another_format_count_for_nothing() {
        let mut reads = FileReads::default();
        let file = tempfile::tempfile().unwrap();
        let stamp = Stamp::of(&file).unwrap();
        let identity = FileIdentity {
            size: 0,
            digest: "md5:".to_owned(),
        };
        reads.record(
            "Game.exe",
            Reading::Md5,
            (stamp, Some(stamp)),
            SystemTime::now() + Duration::from_secs(3),
            &identity,
        );
        assert!(reads.known("Game.exe", Reading::Md5, &stamp).is_some());
        // The same bytes read another way are another identity.
        assert!(reads.known("Game.exe", Reading::Sha256, &stamp).is_none());
        assert_eq!(reads.clone().current(), reads);
        reads.format += 1;
        assert_eq!(reads.current(), FileReads::default());
    }
}
