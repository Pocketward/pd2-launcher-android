//! The MPQ archives of Diablo II's installers and game: reading members of
//! the Installer Tome (stored or zlib, no encryption), adding members to a
//! game archive in place, and listing a game archive's members as they are
//! stored (for the game-file check).
//!
//! Added assets are compressed as Blizzard's installer stores them ([`pack`]).
//! License records are stored uncompressed for Battle.net's license reader.
//!
//! An addition never breaks the archive: the member data goes after the
//! archive's current end, then the new hash and block tables after it, and
//! the header that points at them is written last. Until that write the old
//! header still names the old tables, which are untouched.
//!
//! Written for this engine from the MPQ format (the hash function and the
//! table cipher are the format's own), as libd2's `formats/mpq` reads it
//! (MIT, Copyright (c) 2026 jaenster; `LICENSE-libd2` beside this file).

use std::{
    fs::File,
    io::{self, Write},
    os::unix::fs::FileExt,
    sync::OnceLock,
};

use flate2::{Compress, Compression, FlushCompress};
use sha2::{Digest, Sha256};
use zeroize::Zeroizing;

const MAGIC: &[u8; 4] = b"MPQ\x1a";
const EXISTS: u32 = 0x8000_0000;
const COMPRESSED: u32 = 0x0000_0200;
const IMPLODED: u32 = 0x0000_0100;
const ENCRYPTED: u32 = 0x0001_0000;
const SINGLE_UNIT: u32 = 0x0100_0000;
const SECTOR_CRC: u32 = 0x0400_0000;
const EMPTY: u32 = 0xffff_ffff;
const DELETED: u32 = 0xffff_fffe;
/// The most a member read into memory may hold.
const MEMORY_LIMIT: u64 = 64 * 1024 * 1024;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum MpqError {
    /// Not an MPQ this code reads: no header at the start, another format,
    /// tables beyond 4 GiB, or a table outside the file.
    Format,
    /// The member is not in the archive.
    Missing,
    /// The member is encrypted, imploded, or compressed with anything but
    /// zlib, or its data does not decompress to its size.
    Unsupported,
    /// The hash table has no free entry for a new member.
    Full,
    /// Reading or writing the file failed.
    Io,
    /// The caller stopped a listing.
    Stopped,
}

impl From<io::Error> for MpqError {
    fn from(_: io::Error) -> Self {
        Self::Io
    }
}

/// The format's 0x500-word table for hashing names and ciphering tables.
fn crypt_table() -> &'static [u32; 0x500] {
    static TABLE: OnceLock<[u32; 0x500]> = OnceLock::new();
    TABLE.get_or_init(|| {
        let mut table = [0_u32; 0x500];
        let mut seed = 0x0010_0001_u32;
        for first in 0..0x100 {
            for round in 0..5 {
                seed = (seed * 125 + 3) % 0x2a_aaab;
                let high = (seed & 0xffff) << 16;
                seed = (seed * 125 + 3) % 0x2a_aaab;
                table[first + round * 0x100] = high | (seed & 0xffff);
            }
        }
        table
    })
}

/// The format's string hash of `name` (upper case, `/` as `\`) for `kind`:
/// 0 the table index, 1 and 2 the two checks, 3 a table key.
pub(crate) fn hash(name: &str, kind: u32) -> u32 {
    let table = crypt_table();
    let (mut seed1, mut seed2) = (0x7fed_7fed_u32, 0xeeee_eeee_u32);
    for byte in name.bytes() {
        let byte = match byte.to_ascii_uppercase() {
            b'/' => b'\\',
            other => other,
        };
        seed1 = table[(kind as usize) * 0x100 + usize::from(byte)] ^ seed1.wrapping_add(seed2);
        seed2 = u32::from(byte)
            .wrapping_add(seed1)
            .wrapping_add(seed2)
            .wrapping_add(seed2 << 5)
            .wrapping_add(3);
    }
    seed1
}

fn cipher(words: &mut [u32], mut key: u32, decrypt: bool) {
    let table = crypt_table();
    let mut seed = 0xeeee_eeee_u32;
    for word in words {
        seed = seed.wrapping_add(table[0x400 + (key & 0xff) as usize]);
        let plain = if decrypt {
            *word ^ key.wrapping_add(seed)
        } else {
            *word
        };
        *word ^= key.wrapping_add(seed);
        key = ((!key << 21).wrapping_add(0x1111_1111)) | (key >> 11);
        seed = plain
            .wrapping_add(seed)
            .wrapping_add(seed << 5)
            .wrapping_add(3);
    }
}

#[derive(Clone, Copy, Debug)]
struct HashEntry {
    name1: u32,
    name2: u32,
    locale: u16,
    platform: u16,
    block: u32,
}

#[derive(Clone, Copy, Debug)]
struct BlockEntry {
    offset: u32,
    stored: u32,
    size: u32,
    flags: u32,
}

/// One member as the archive stores it: its hash-table entry, its block's
/// flags and size, and the SHA-256 of its stored bytes (not decrypted, not
/// decompressed).
#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub(crate) struct RawMember {
    pub(crate) hash_a: u32,
    pub(crate) hash_b: u32,
    pub(crate) locale: u16,
    pub(crate) flags: u32,
    /// The member's size when read.
    pub(crate) size: u32,
    pub(crate) sha256_raw: [u8; 32],
}

/// One open archive.
pub(crate) struct Archive {
    file: File,
    header: [u8; 32],
    header_size: u32,
    sector: u64,
    hashes: Vec<HashEntry>,
    blocks: Vec<BlockEntry>,
}

/// Where an addition puts everything.
struct AddPlan {
    hashes: Vec<HashEntry>,
    blocks: Vec<BlockEntry>,
    offsets: Vec<u64>,
    hash_at: u64,
}

/// How a new member must be stored. License records have their own reader
/// in Battle.net and must remain uncompressed, including their block flags.
#[derive(Clone, Copy)]
pub(crate) enum Storage {
    Compressed,
    Stored,
}

/// One member to add, with the storage required by its reader.
pub(crate) struct NewMember<'a> {
    pub(crate) name: &'a str,
    pub(crate) data: &'a [u8],
    pub(crate) storage: Storage,
}

impl Archive {
    /// Read the header and tables of the archive at the start of `file`.
    pub(crate) fn open(file: File) -> Result<Self, MpqError> {
        let length = file.metadata()?.len();
        let mut header = [0_u8; 44];
        let read = file.read_at(&mut header, 0)?;
        if read < 32 || &header[..4] != MAGIC {
            return Err(MpqError::Format);
        }
        let word = |at: usize| {
            u32::from_le_bytes([header[at], header[at + 1], header[at + 2], header[at + 3]])
        };
        let header_size = word(4);
        let version = u16::from_le_bytes([header[12], header[13]]);
        let shift = u16::from_le_bytes([header[14], header[15]]);
        match (version, header_size) {
            (0, 32) => {}
            // Format 1 adds high bits for tables and blocks past 4 GiB;
            // none may be used.
            (1, 44) if read == 44 && header[32..44].iter().all(|byte| *byte == 0) => {}
            _ => return Err(MpqError::Format),
        }
        if shift > 16 {
            return Err(MpqError::Format);
        }
        let (hash_at, block_at) = (u64::from(word(16)), u64::from(word(20)));
        let (hash_count, block_count) = (word(24) as usize, word(28) as usize);
        if hash_count == 0
            || !hash_count.is_power_of_two()
            || hash_at + hash_count as u64 * 16 > length
            || block_at + block_count as u64 * 16 > length
        {
            return Err(MpqError::Format);
        }
        let hashes = read_table(&file, hash_at, hash_count, hash("(hash table)", 3))?
            .as_chunks::<4>()
            .0
            .iter()
            .map(|entry| HashEntry {
                name1: entry[0],
                name2: entry[1],
                locale: entry[2] as u16,
                platform: (entry[2] >> 16) as u16,
                block: entry[3],
            })
            .collect();
        let blocks = read_table(&file, block_at, block_count, hash("(block table)", 3))?
            .as_chunks::<4>()
            .0
            .iter()
            .map(|entry| BlockEntry {
                offset: entry[0],
                stored: entry[1],
                size: entry[2],
                flags: entry[3],
            })
            .collect();
        Ok(Self {
            file,
            header: header[..32].try_into().map_err(|_| MpqError::Format)?,
            header_size,
            sector: 512 << shift,
            hashes,
            blocks,
        })
    }

    /// The index of the hash entry for `name`, the neutral one first.
    fn lookup(&self, name: &str) -> Option<usize> {
        let count = self.hashes.len();
        let (start, name1, name2) = (hash(name, 0) as usize % count, hash(name, 1), hash(name, 2));
        let mut found = None;
        for step in 0..count {
            let index = (start + step) % count;
            let entry = self.hashes[index];
            if entry.block == EMPTY {
                break;
            }
            if entry.block != DELETED && entry.name1 == name1 && entry.name2 == name2 {
                if entry.locale == 0 && entry.platform == 0 {
                    return Some(index);
                }
                found = found.or(Some(index));
            }
        }
        found
    }

    fn block(&self, name: &str) -> Result<BlockEntry, MpqError> {
        let entry = self.lookup(name).ok_or(MpqError::Missing)?;
        let block = *self
            .blocks
            .get(self.hashes[entry].block as usize)
            .ok_or(MpqError::Format)?;
        if block.flags & EXISTS == 0 {
            return Err(MpqError::Missing);
        }
        if block.flags & (ENCRYPTED | IMPLODED) != 0 {
            return Err(MpqError::Unsupported);
        }
        Ok(block)
    }

    /// The size of member `name`.
    pub(crate) fn size(&self, name: &str) -> Result<u64, MpqError> {
        Ok(u64::from(self.block(name)?.size))
    }

    /// Copy member `name` to `out`, a sector at a time; the bytes copied.
    pub(crate) fn copy_member(
        &self,
        name: &str,
        out: &mut dyn Write,
        mut progress: impl FnMut(u64),
    ) -> Result<u64, MpqError> {
        let block = self.block(name)?;
        let (offset, stored, size) = (
            u64::from(block.offset),
            u64::from(block.stored),
            u64::from(block.size),
        );
        if block.flags & COMPRESSED == 0 {
            if stored < size {
                return Err(MpqError::Format);
            }
            let mut buffer = vec![0_u8; 1 << 20];
            let mut done = 0;
            while done < size {
                let length = (size - done).min(buffer.len() as u64) as usize;
                self.file
                    .read_exact_at(&mut buffer[..length], offset + done)?;
                out.write_all(&buffer[..length])?;
                done += length as u64;
                progress(done);
            }
            return Ok(size);
        }
        if block.flags & SINGLE_UNIT != 0 {
            let raw = self.read(offset, stored)?;
            let data = if stored == size {
                raw
            } else {
                inflate(&raw, size)?
            };
            out.write_all(&data)?;
            progress(size);
            return Ok(size);
        }
        let sectors = size.div_ceil(self.sector);
        let entries = sectors + 1 + u64::from(block.flags & SECTOR_CRC != 0);
        let table = self.read(offset, entries * 4)?;
        let table: Vec<u64> = table
            .as_chunks::<4>()
            .0
            .iter()
            .map(|word| u64::from(u32::from_le_bytes(*word)))
            .collect();
        let mut done = 0;
        for sector in 0..sectors as usize {
            let (start, end) = (table[sector], table[sector + 1]);
            let want = (size - done).min(self.sector);
            if end < start || end > stored {
                return Err(MpqError::Format);
            }
            let raw = self.read(offset + start, end - start)?;
            let data = if raw.len() as u64 == want {
                raw
            } else {
                inflate(&raw, want)?
            };
            out.write_all(&data)?;
            done += want;
            progress(done);
        }
        Ok(size)
    }

    /// Member `name` in memory (at most 64 MiB).
    pub(crate) fn member(&self, name: &str) -> Result<Vec<u8>, MpqError> {
        let size = self.size(name)?;
        if size > MEMORY_LIMIT {
            return Err(MpqError::Unsupported);
        }
        let mut out = Vec::with_capacity(size as usize);
        self.copy_member(name, &mut out, |_| {})?;
        Ok(out)
    }

    fn read(&self, at: u64, length: u64) -> Result<Vec<u8>, MpqError> {
        if length > MEMORY_LIMIT {
            return Err(MpqError::Format);
        }
        let mut buffer = vec![0_u8; length as usize];
        self.file.read_exact_at(&mut buffer, at)?;
        Ok(buffer)
    }

    /// Every member the hash table names, sorted, with the SHA-256 of the
    /// bytes its block stores. Nothing is decrypted
    /// or decompressed, so any compression or encryption reads the same.
    /// Entries whose block is gone are left out.
    /// `progress` gets the stored bytes read so far; `stopped` ends the
    /// listing between reads.
    pub(crate) fn raw_members(
        &self,
        stopped: &dyn Fn() -> bool,
        progress: &mut dyn FnMut(u64),
    ) -> Result<Vec<RawMember>, MpqError> {
        let mut members = Vec::new();
        let mut buffer = vec![0_u8; 1 << 20];
        let mut done = 0;
        for entry in &self.hashes {
            if entry.block == EMPTY || entry.block == DELETED {
                continue;
            }
            let block = *self
                .blocks
                .get(entry.block as usize)
                .ok_or(MpqError::Format)?;
            if block.flags & EXISTS == 0 {
                continue;
            }
            let mut hasher = Sha256::new();
            let offset = u64::from(block.offset);
            let stored = u64::from(block.stored);
            let mut read = 0;
            while read < stored {
                if stopped() {
                    return Err(MpqError::Stopped);
                }
                let length = (stored - read).min(buffer.len() as u64) as usize;
                self.file
                    .read_exact_at(&mut buffer[..length], offset + read)?;
                hasher.update(&buffer[..length]);
                read += length as u64;
                done += length as u64;
                progress(done);
            }
            members.push(RawMember {
                hash_a: entry.name1,
                hash_b: entry.name2,
                locale: entry.locale,
                flags: block.flags,
                size: block.size,
                sha256_raw: hasher.finalize().into(),
            });
        }
        members.sort_unstable();
        Ok(members)
    }

    /// Whether member `name` is in the archive.
    #[cfg(test)]
    pub(crate) fn contains(&self, name: &str) -> bool {
        self.block(name).is_ok()
    }

    /// Whether `members` can be added: every slot and offset found, nothing
    /// written. An archive that is refused or full fails here.
    pub(crate) fn check_add(&self, members: &[NewMember<'_>]) -> Result<(), MpqError> {
        let packed = self.pack_all(members)?;
        self.plan_add(members, &packed).map(drop)
    }

    /// Each member in its requested storage format.
    fn pack_all(&self, members: &[NewMember<'_>]) -> Result<Vec<Packed>, MpqError> {
        members
            .iter()
            .map(|member| match member.storage {
                Storage::Compressed => pack(member.data, self.sector as usize),
                Storage::Stored => Ok(Packed {
                    bytes: Zeroizing::new(member.data.to_vec()),
                    flags: EXISTS,
                }),
            })
            .collect()
    }

    /// The tables after adding `members` as `packed`, and where everything goes.
    fn plan_add(&self, members: &[NewMember<'_>], packed: &[Packed]) -> Result<AddPlan, MpqError> {
        let mut end = self.file.metadata()?.len();
        let mut hashes = self.hashes.clone();
        let mut blocks = self.blocks.clone();
        let mut offsets = Vec::with_capacity(members.len());
        for (member, packed) in members.iter().zip(packed) {
            let size = u32::try_from(member.data.len()).map_err(|_| MpqError::Unsupported)?;
            let stored = u32::try_from(packed.bytes.len()).map_err(|_| MpqError::Unsupported)?;
            let offset = u32::try_from(end).map_err(|_| MpqError::Format)?;
            offsets.push(end);
            end += u64::from(stored);
            let block = u32::try_from(blocks.len()).map_err(|_| MpqError::Format)?;
            blocks.push(BlockEntry {
                offset,
                stored,
                size,
                flags: packed.flags,
            });
            let slot = insertion_slot(&hashes, member.name).ok_or(MpqError::Full)?;
            hashes[slot] = HashEntry {
                name1: hash(member.name, 1),
                name2: hash(member.name, 2),
                locale: 0,
                platform: 0,
                block,
            };
        }
        let hash_at = end;
        let block_at = hash_at + hashes.len() as u64 * 16;
        let archive_end = block_at + blocks.len() as u64 * 16;
        for value in [archive_end, hash_at, block_at, blocks.len() as u64] {
            u32::try_from(value).map_err(|_| MpqError::Format)?;
        }
        Ok(AddPlan {
            hashes,
            blocks,
            offsets,
            hash_at,
        })
    }

    /// Add `members` as [`pack`] stores them, replacing any with the same
    /// name: the data after the archive's end, then the new tables, then
    /// the header.
    pub(crate) fn add(&mut self, members: &[NewMember<'_>]) -> Result<(), MpqError> {
        let packed = self.pack_all(members)?;
        let AddPlan {
            hashes,
            blocks,
            offsets,
            hash_at,
        } = self.plan_add(members, &packed)?;
        for (packed, offset) in packed.iter().zip(offsets) {
            self.file.write_all_at(&packed.bytes, offset)?;
        }
        let mut hash_words: Vec<u32> = hashes
            .iter()
            .flat_map(|entry| {
                [
                    entry.name1,
                    entry.name2,
                    u32::from(entry.locale) | u32::from(entry.platform) << 16,
                    entry.block,
                ]
            })
            .collect();
        cipher(&mut hash_words, hash("(hash table)", 3), false);
        self.file
            .write_all_at(&words_to_bytes(&hash_words), hash_at)?;
        let block_at = hash_at + hash_words.len() as u64 * 4;
        let mut block_words: Vec<u32> = blocks
            .iter()
            .flat_map(|entry| [entry.offset, entry.stored, entry.size, entry.flags])
            .collect();
        cipher(&mut block_words, hash("(block table)", 3), false);
        self.file
            .write_all_at(&words_to_bytes(&block_words), block_at)?;
        let archive_end = block_at + block_words.len() as u64 * 4;
        self.file.sync_all()?;
        let mut header = self.header;
        let mut put = |at: usize, value: u64| -> Result<(), MpqError> {
            let value = u32::try_from(value).map_err(|_| MpqError::Format)?;
            header[at..at + 4].copy_from_slice(&value.to_le_bytes());
            Ok(())
        };
        put(8, archive_end)?;
        put(16, hash_at)?;
        put(20, block_at)?;
        put(28, blocks.len() as u64)?;
        debug_assert!(self.header_size >= 32);
        self.file.write_all_at(&header, 0)?;
        self.file.sync_all()?;
        self.header = header;
        self.hashes = hashes;
        self.blocks = blocks;
        Ok(())
    }
}

/// A member's stored bytes and its block flags.
struct Packed {
    /// The key and the owner name go in as members too: wiped after use.
    bytes: Zeroizing<Vec<u8>>,
    flags: u32,
}

/// `data` as Blizzard's installer (its Storm, with zlib 1.2.3) stores an
/// added member, found from a real Blizzard install:
/// every sector of the 45 sectored members it adds had the same size.
/// - A member of one sector or less: one compressed unit ([`unit`]).
/// - A larger one: sectors of `sector` bytes, each a [`unit`], after a
///   table of their offsets, then a checksum block ([`checksums`]). The
///   table has one more entry than the sectors need: the end of that block.
///   Two Wine runs of Blizzard's installer (2026-11-08) wrote the same bytes
///   as this for each of the 46 members it adds, the checksum blocks too.
fn pack(data: &[u8], sector: usize) -> Result<Packed, MpqError> {
    if data.len() <= sector {
        return Ok(Packed {
            bytes: unit(data)?,
            flags: EXISTS | COMPRESSED | SINGLE_UNIT,
        });
    }
    let sectors = data.len().div_ceil(sector);
    let mut table = Vec::with_capacity(sectors + 2);
    let mut sums = Vec::with_capacity(sectors);
    let mut body = Zeroizing::new(Vec::with_capacity(data.len()));
    let start = (sectors + 2) * 4;
    for chunk in data.chunks(sector) {
        table.push(u32::try_from(start + body.len()).map_err(|_| MpqError::Unsupported)?);
        let stored = unit(chunk)?;
        sums.push(if stored.len() == chunk.len() {
            adler32(chunk)
        } else {
            0
        });
        body.extend_from_slice(&stored);
    }
    let checksums = checksums(&sums);
    let to = |at: usize| u32::try_from(start + at).map_err(|_| MpqError::Unsupported);
    table.extend([to(body.len())?, to(body.len() + checksums.len())?]);
    body.extend_from_slice(&checksums);
    let mut bytes = Zeroizing::new(Vec::with_capacity(start + body.len()));
    bytes.extend(words_to_bytes(&table));
    bytes.extend_from_slice(&body);
    Ok(Packed {
        bytes,
        flags: EXISTS | COMPRESSED,
    })
}

/// One compressed unit as Storm writes it: the zlib mask byte and zlib's
/// deflate at level 6, its window as large as the unit needs (Storm's rule;
/// zlib takes 8 bits as 9); the bytes as they are when that is not smaller.
fn unit(data: &[u8]) -> Result<Zeroizing<Vec<u8>>, MpqError> {
    let window = match data.len() {
        0..=0x200 => 9,
        0x201..=0x400 => 10,
        0x401..=0x800 => 11,
        0x801..=0x1000 => 12,
        0x1001..=0x2000 => 13,
        0x2001..=0x4000 => 14,
        _ => 15,
    };
    let mut deflate = Compress::new_with_window_bits(Compression::new(6), true, window);
    let mut packed = Zeroizing::new(Vec::with_capacity(data.len() + 64));
    packed.push(0x02);
    loop {
        let rest = &data[deflate.total_in() as usize..];
        let status = deflate
            .compress_vec(rest, &mut packed, FlushCompress::Finish)
            .map_err(|_| MpqError::Unsupported)?;
        if status == flate2::Status::StreamEnd {
            break;
        }
        let more = packed.len().max(64);
        packed.reserve(more);
    }
    Ok(if packed.len() < data.len() {
        packed
    } else {
        Zeroizing::new(data.to_vec())
    })
}

/// The checksum block of a member in sectors, as Blizzard's installer writes
/// it: one word for each sector, the [`adler32`] of a sector stored as it is
/// and 0 for a compressed one; nothing when all are 0. The words go in
/// Storm's sparse form ([`sparse`]) after its mask byte 0x20, or as they
/// are when that is not smaller (the rule of [`unit`]; a guess: no member
/// of the installs had a block that did not get smaller).
fn checksums(sums: &[u32]) -> Vec<u8> {
    if sums.iter().all(|&sum| sum == 0) {
        return Vec::new();
    }
    let words = words_to_bytes(sums);
    let mut packed = vec![0x20];
    packed.extend(sparse(&words));
    if packed.len() < words.len() {
        packed
    } else {
        words
    }
}

/// Adler-32 from 0 (zlib's `adler32(0, ..)`), not from zlib's usual 1.
fn adler32(data: &[u8]) -> u32 {
    const MODULUS: u32 = 65_521;
    let (mut low, mut high) = (0_u32, 0_u32);
    for chunk in data.chunks(5_552) {
        for &byte in chunk {
            low += u32::from(byte);
            high += low;
        }
        low %= MODULUS;
        high %= MODULUS;
    }
    high << 16 | low
}

/// Storm's sparse compression: the size as a big-endian word, then runs.
/// A byte `n` below 0x80 is `n + 3` zero bytes; a byte `0x80 | n` is the
/// next `n + 1` bytes as they are. Up to 2 zero bytes between other bytes
/// stay in a literal run. Runs are as long as possible from the start: a
/// literal run of 0x81 bytes is written as 1 byte and then 0x80 bytes, and a
/// zero run of 131 to 133 bytes as 3 bytes and then the rest, so that no
/// run is shorter than its form allows. 1 or 2 zero bytes at the very end
/// join the literal run before them (a guess: no install had that case).
/// Checked against every checksum block of the two Wine installs.
fn sparse(data: &[u8]) -> Vec<u8> {
    let mut out = (data.len() as u32).to_be_bytes().to_vec();
    let mut at = 0;
    while at < data.len() {
        // The literal bytes up to the next run of 3 or more zeros, and that run.
        let mut literal_end = at;
        let mut scan = at;
        while scan < data.len() {
            if data[scan] != 0 {
                scan += 1;
                literal_end = scan;
                continue;
            }
            let zeros = data[scan..].iter().take_while(|&&byte| byte == 0).count();
            if zeros >= 3 {
                break;
            }
            scan += zeros;
            if scan == data.len() {
                literal_end = scan;
            }
        }
        let mut literal = &data[at..literal_end];
        while literal.len() > 0x81 {
            out.push(0xff);
            out.extend_from_slice(&literal[..0x80]);
            literal = &literal[0x80..];
        }
        if literal.len() == 0x81 {
            out.extend([0x80, literal[0]]);
            literal = &literal[1..];
        }
        if !literal.is_empty() {
            out.push(0x80 | (literal.len() - 1) as u8);
            out.extend_from_slice(literal);
        }
        at = literal_end;
        let mut zeros = data[at..].iter().take_while(|&&byte| byte == 0).count();
        at += zeros;
        while zeros > 0x85 {
            out.push(0x7f);
            zeros -= 0x82;
        }
        if zeros > 0x82 {
            out.push(0);
            zeros -= 3;
        }
        if zeros >= 3 {
            out.push((zeros - 3) as u8);
        }
    }
    out
}

/// The entry `name` replaces, or the first free one on its probe path.
fn insertion_slot(hashes: &[HashEntry], name: &str) -> Option<usize> {
    let count = hashes.len();
    let (start, name1, name2) = (hash(name, 0) as usize % count, hash(name, 1), hash(name, 2));
    let mut free = None;
    for step in 0..count {
        let index = (start + step) % count;
        let entry = hashes[index];
        if entry.block == EMPTY {
            return free.or(Some(index));
        }
        if entry.block == DELETED {
            free = free.or(Some(index));
        } else if entry.name1 == name1
            && entry.name2 == name2
            && entry.locale == 0
            && entry.platform == 0
        {
            return Some(index);
        }
    }
    free
}

fn read_table(file: &File, at: u64, entries: usize, key: u32) -> Result<Vec<u32>, MpqError> {
    let mut bytes = vec![0_u8; entries * 16];
    file.read_exact_at(&mut bytes, at)?;
    let mut words: Vec<u32> = bytes
        .as_chunks::<4>()
        .0
        .iter()
        .map(|word| u32::from_le_bytes(*word))
        .collect();
    cipher(&mut words, key, true);
    Ok(words)
}

fn words_to_bytes(words: &[u32]) -> Vec<u8> {
    words.iter().flat_map(|word| word.to_le_bytes()).collect()
}

/// One compressed unit: a mask byte, then zlib data (the only one used).
fn inflate(raw: &[u8], size: u64) -> Result<Vec<u8>, MpqError> {
    let (Some(&0x02), Some(data)) = (raw.first(), raw.get(1..)) else {
        return Err(MpqError::Unsupported);
    };
    let out = miniz_oxide::inflate::decompress_to_vec_zlib_with_limit(data, size as usize)
        .map_err(|_| MpqError::Unsupported)?;
    if out.len() as u64 != size {
        return Err(MpqError::Unsupported);
    }
    Ok(out)
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;

    /// A synthetic format-0 archive with `members` (name, data, compressed
    /// in sectors when `zlib`), and its hash table of `slots` entries.
    pub(crate) fn build(
        members: &[(&str, &[u8], bool)],
        slots: usize,
        sector_shift: u16,
    ) -> Vec<u8> {
        let sector = 512_usize << sector_shift;
        let mut out = vec![0_u8; 32];
        let mut blocks = Vec::new();
        for (_, data, zlib) in members {
            let offset = out.len() as u32;
            if *zlib {
                let sectors = data.len().div_ceil(sector);
                let mut table = Vec::new();
                let mut body = Vec::new();
                let mut at = (sectors + 1) * 4;
                for chunk in data.chunks(sector) {
                    table.push(at as u32);
                    let mut packed = vec![0x02];
                    packed.extend(miniz_oxide::deflate::compress_to_vec_zlib(chunk, 6));
                    let unit = if packed.len() < chunk.len() {
                        packed
                    } else {
                        chunk.to_vec()
                    };
                    at += unit.len();
                    body.extend(unit);
                }
                table.push(at as u32);
                out.extend(words_to_bytes(&table));
                out.extend(body);
                blocks.push([offset, at as u32, data.len() as u32, EXISTS | COMPRESSED]);
            } else {
                out.extend_from_slice(data);
                blocks.push([offset, data.len() as u32, data.len() as u32, EXISTS]);
            }
        }
        let mut hashes = vec![[EMPTY, EMPTY, 0xffff_ffff, EMPTY]; slots];
        for (block, (name, _, _)) in members.iter().enumerate() {
            let mut index = hash(name, 0) as usize % slots;
            while hashes[index][3] != EMPTY {
                index = (index + 1) % slots;
            }
            hashes[index] = [hash(name, 1), hash(name, 2), 0, block as u32];
        }
        let hash_at = out.len();
        let mut words: Vec<u32> = hashes.concat();
        cipher(&mut words, hash("(hash table)", 3), false);
        out.extend(words_to_bytes(&words));
        let block_at = out.len();
        let mut words: Vec<u32> = blocks.concat();
        cipher(&mut words, hash("(block table)", 3), false);
        out.extend(words_to_bytes(&words));
        let length = out.len();
        let mut header = Vec::new();
        header.extend_from_slice(MAGIC);
        header.extend(words_to_bytes(&[32, length as u32]));
        header.extend(0_u16.to_le_bytes());
        header.extend(sector_shift.to_le_bytes());
        header.extend(words_to_bytes(&[
            hash_at as u32,
            block_at as u32,
            slots as u32,
            blocks.len() as u32,
        ]));
        out[..32].copy_from_slice(&header);
        out
    }

    fn open(bytes: &[u8]) -> (tempfile::NamedTempFile, Archive) {
        let mut file = tempfile::NamedTempFile::new().unwrap();
        file.write_all(bytes).unwrap();
        let archive = Archive::open(file.reopen().unwrap()).unwrap();
        (file, archive)
    }

    fn payload(length: usize, seed: u8) -> Vec<u8> {
        (0..length)
            .map(|index| ((index / 7) as u8).wrapping_mul(13).wrapping_add(seed))
            .collect()
    }

    #[test]
    fn the_format_hash_and_cipher_match_known_values() {
        // The format's well-known table keys.
        assert_eq!(hash("(hash table)", 3), 0xc3af_3770);
        assert_eq!(hash("(block table)", 3), 0xec83_b3a3);
        // Case and separators do not matter.
        assert_eq!(hash(r"data\global\x.wav", 1), hash("DATA/GLOBAL/X.WAV", 1));
        let mut words = [1_u32, 2, 3, 0xdead_beef];
        cipher(&mut words, 0x1234_5678, false);
        assert_ne!(words, [1, 2, 3, 0xdead_beef]);
        cipher(&mut words, 0x1234_5678, true);
        assert_eq!(words, [1, 2, 3, 0xdead_beef]);
    }

    #[test]
    fn stored_and_zlib_members_are_read() {
        let stored = payload(10_000, 1);
        let packed = payload(20_000, 2);
        let bytes = build(
            &[
                (r"Common\a.mpq", &stored, false),
                (r"PC\b.dll", &packed, true),
            ],
            16,
            3,
        );
        let (_file, archive) = open(&bytes);
        assert_eq!(archive.member(r"common\A.MPQ").unwrap(), stored);
        assert_eq!(archive.member(r"PC\b.dll").unwrap(), packed);
        let mut seen = Vec::new();
        let mut copied = Vec::new();
        archive
            .copy_member(r"PC\b.dll", &mut copied, |done| seen.push(done))
            .unwrap();
        assert_eq!(copied, packed);
        assert_eq!(seen.last(), Some(&20_000));
        assert_eq!(archive.member("missing").unwrap_err(), MpqError::Missing);
    }

    #[test]
    fn added_members_replace_by_name_and_keep_the_others() {
        let first = payload(3_000, 3);
        let second = payload(5_000, 4);
        let bytes = build(&[("a.dll", &first, false), ("b.dll", &second, true)], 8, 3);
        let (file, mut archive) = open(&bytes);
        let new = payload(1_234, 5);
        let key = payload(72, 6);
        archive
            .add(&[
                NewMember {
                    name: "a.dll",
                    data: &new,
                    storage: Storage::Compressed,
                },
                NewMember {
                    name: r"data\global\sfx\cursor\wavindx.wav",
                    data: &key,
                    storage: Storage::Stored,
                },
            ])
            .unwrap();
        let reopened = Archive::open(file.reopen().unwrap()).unwrap();
        assert_eq!(reopened.member("a.dll").unwrap(), new);
        assert_eq!(reopened.member("b.dll").unwrap(), second);
        assert_eq!(
            reopened
                .member(r"DATA\GLOBAL\SFX\CURSOR\WAVINDX.WAV")
                .unwrap(),
            key
        );
        // Added again: the same entry, not a second one.
        let mut archive = reopened;
        archive
            .add(&[NewMember {
                name: "a.dll",
                data: &first,
                storage: Storage::Compressed,
            }])
            .unwrap();
        let reopened = Archive::open(file.reopen().unwrap()).unwrap();
        assert_eq!(reopened.member("a.dll").unwrap(), first);
        assert_eq!(
            reopened
                .hashes
                .iter()
                .filter(|entry| entry.block != EMPTY)
                .count(),
            3
        );
    }

    #[test]
    fn a_stop_before_the_header_leaves_the_old_archive() {
        let first = payload(3_000, 7);
        let bytes = build(&[("a.dll", &first, false)], 8, 3);
        let (file, mut archive) = open(&bytes);
        archive
            .add(&[NewMember {
                name: "b.dll",
                data: &payload(100, 8),
                storage: Storage::Compressed,
            }])
            .unwrap();
        // The bytes as they were before the header write: the old header.
        let mut stopped = std::fs::read(file.path()).unwrap();
        stopped[..32].copy_from_slice(&bytes[..32]);
        let (_file, before) = open(&stopped);
        assert_eq!(before.member("a.dll").unwrap(), first);
        assert!(!before.contains("b.dll"));
    }

    #[test]
    fn raw_members_hash_the_stored_bytes_of_each_named_block() {
        let stored = payload(3_000, 10);
        let packed = payload(20_000, 11);
        let bytes = build(&[("a.dll", &stored, false), ("b.dll", &packed, true)], 8, 3);
        let (file, mut archive) = open(&bytes);
        let mut seen = Vec::new();
        let members = archive
            .raw_members(&|| false, &mut |done| seen.push(done))
            .unwrap();
        assert_eq!(members.len(), 2);
        let a = members
            .iter()
            .find(|member| (member.hash_a, member.hash_b) == (hash("a.dll", 1), hash("a.dll", 2)))
            .unwrap();
        assert_eq!(a.size, 3_000);
        assert_eq!(a.flags, EXISTS);
        assert_eq!(a.sha256_raw, <[u8; 32]>::from(Sha256::digest(&stored)));
        // The zlib member: the hash of its stored (packed) bytes, not of
        // its data.
        let b = members.iter().find(|member| member.size == 20_000).unwrap();
        assert_eq!(b.flags, EXISTS | COMPRESSED);
        assert_ne!(b.sha256_raw, <[u8; 32]>::from(Sha256::digest(&packed)));
        assert!(members.windows(2).all(|pair| pair[0] < pair[1]));
        assert_eq!(
            seen.last().copied(),
            Some(
                archive
                    .blocks
                    .iter()
                    .map(|block| u64::from(block.stored))
                    .sum()
            )
        );
        // A replaced member: only the block its entry names now counts.
        archive
            .add(&[NewMember {
                name: "a.dll",
                data: b"new",
                storage: Storage::Compressed,
            }])
            .unwrap();
        let reopened = Archive::open(file.reopen().unwrap()).unwrap();
        let after = reopened.raw_members(&|| false, &mut |_| {}).unwrap();
        assert_eq!(after.len(), 2);
        assert!(after.contains(b));
        assert!(after.iter().any(|member| member.size == 3
            && member.sha256_raw == <[u8; 32]>::from(Sha256::digest(b"new"))));
        assert_eq!(
            reopened.raw_members(&|| true, &mut |_| {}).unwrap_err(),
            MpqError::Stopped
        );
    }

    /// Bytes that do not pack (xorshift).
    fn noise(length: usize, mut seed: u64) -> Vec<u8> {
        (0..length)
            .map(|_| {
                seed ^= seed << 13;
                seed ^= seed >> 7;
                seed ^= seed << 17;
                seed as u8
            })
            .collect()
    }

    /// Text that zlib packs, but not to nothing.
    fn text(length: usize) -> Vec<u8> {
        (0..)
            .flat_map(|i: u64| format!("{} {};", i % 97, (i * i) % 1009).into_bytes())
            .take(length)
            .collect()
    }

    #[test]
    fn a_unit_is_the_c_zlib_s_deflate_as_storm_writes_it() {
        // zlib 1.2.3 (the zlib in Blizzard's installer), level 6, a 12-bit
        // window, after the mask byte; neither miniz_oxide nor zlib-ng
        // writes these bytes.
        let packed = unit(&text(4096)).unwrap();
        assert_eq!(packed.len(), 1998);
        assert_eq!(
            format!("{:x}", Sha256::digest(&*packed)),
            "0839d8e73c84f796daec701bdb41dd499e844b334efe415ec916e44239b712cf"
        );
        // Bytes that do not get smaller stay as they are.
        let noise = noise(4096, 12);
        assert_eq!(*unit(&noise).unwrap(), noise);
    }

    #[test]
    fn added_members_are_packed_as_blizzard_s_installer_packs_them() {
        let bytes = build(&[("a.dll", &payload(100, 1), false)], 8, 3);
        let (file, mut archive) = open(&bytes);
        let mut large = text(3 * 4096);
        large.extend(noise(4096, 13));
        large.extend(noise(57, 14));
        let small = text(2_000);
        archive
            .add(&[
                NewMember {
                    name: "large.dll",
                    data: &large,
                    storage: Storage::Compressed,
                },
                NewMember {
                    name: "small.pif",
                    data: &small,
                    storage: Storage::Compressed,
                },
            ])
            .unwrap();
        let reopened = Archive::open(file.reopen().unwrap()).unwrap();
        assert_eq!(reopened.member("large.dll").unwrap(), large);
        assert_eq!(reopened.member("small.pif").unwrap(), small);
        let block = reopened.block("large.dll").unwrap();
        assert_eq!(block.flags, EXISTS | COMPRESSED);
        let raw = reopened
            .read(u64::from(block.offset), u64::from(block.stored))
            .unwrap();
        let words: Vec<u32> = raw[..7 * 4]
            .as_chunks::<4>()
            .0
            .iter()
            .map(|word| u32::from_le_bytes(*word))
            .collect();
        // Five sectors, six offsets and the end of the checksum block.
        assert_eq!(words[0], 7 * 4);
        assert_eq!(words[6], block.stored);
        // The noise sector as it is, the short last one too (not smaller);
        // so these two have checksums.
        assert_eq!(words[4] - words[3], 4096);
        assert_eq!(words[5] - words[4], 57);
        assert_eq!(
            raw[words[5] as usize..],
            checksums(&[0, 0, 0, adler32(&noise(4096, 13)), adler32(&noise(57, 14))])
        );
        let small = reopened.block("small.pif").unwrap();
        assert_eq!(small.flags, EXISTS | COMPRESSED | SINGLE_UNIT);
        assert!(small.stored < small.size);
    }

    #[test]
    fn raw_members_hash_the_checksum_block_too() {
        let mut data = text(3 * 4096);
        data.extend(noise(1_000, 15));
        let packed = pack(&data, 4096).unwrap();
        let listed = |stored: &[u8]| {
            let bytes = build(&[("a.dll", b"x", false)], 8, 3);
            let (file, archive) = open(&bytes);
            drop(archive);
            // The packed member at the end, then its block in place of a.dll's.
            let mut all = std::fs::read(file.path()).unwrap();
            let offset = all.len() as u32;
            all.extend_from_slice(stored);
            let (_file, mut archive) = open(&all);
            archive.blocks[0] = BlockEntry {
                offset,
                stored: stored.len() as u32,
                size: data.len() as u32,
                flags: EXISTS | COMPRESSED,
            };
            archive.raw_members(&|| false, &mut |_| {}).unwrap()[0]
        };
        let mut changed = packed.bytes.to_vec();
        *changed.last_mut().unwrap() ^= 1;
        assert_ne!(listed(&packed.bytes), listed(&changed));
    }

    #[test]
    fn checksum_blocks_are_the_ones_blizzard_s_installer_wrote() {
        // Words and blocks of members that Blizzard's installer added in
        // two Wine runs (2026-11-08); the long blocks by their length and
        // first 20 bytes.
        let sums = |count: usize, set: &[(usize, u32)]| {
            let mut sums = vec![0; count];
            for &(at, sum) in set {
                sums[at] = sum;
            }
            sums
        };
        let hex = |bytes: &[u8]| {
            bytes
                .iter()
                .map(|byte| format!("{byte:02x}"))
                .collect::<String>()
        };
        for (count, set, block) in [
            (14, &[(13, 0xbd49_1124)][..], "20000000383183241149bd"),
            (65, &[(54, 0x04f4_f2c8)], "20000001047f5383c8f2f40425"),
            (
                245,
                &[(244, 0xbf4b_1130)],
                "20000003d47f7f7f7f7f7f7f3f8330114bbf",
            ),
            (
                288,
                &[(287, 0xac1e_10e3)],
                "20000004807f7f7f7f7f7f7f7f6983e3101eac",
            ),
        ] {
            assert_eq!(hex(&checksums(&sums(count, set))), block);
        }
        for (count, set, length, head) in [
            (
                76,
                &[
                    (2, 0x732e_4c3b),
                    (11, 0x9bbb_dcdf),
                    (12, 0x6f40_035d),
                    (13, 0xa426_1df3),
                    (68, 0xae8c_ee20),
                    (69, 0x9984_16e6),
                    (73, 0xfa62_daee),
                    (74, 0x4189_1e39),
                    (75, 0xd254_4a6c),
                ][..],
                50,
                "200000013005833b4c2e731d8bdfdcbb9b5d0340",
            ),
            (
                104,
                &[
                    (21, 0x86a1_dca9),
                    (22, 0x687b_e62e),
                    (23, 0xa2ce_f702),
                    (24, 0x6376_16b9),
                    (96, 0xae8c_ee20),
                    (97, 0x9984_16e6),
                    (101, 0xfa62_daee),
                    (102, 0x4189_1e39),
                    (103, 0xd198_4a2e),
                ],
                49,
                "20000001a0518fa9dca1862ee67b6802f7cea2b9",
            ),
        ] {
            let block = checksums(&sums(count, set));
            assert_eq!((block.len(), hex(&block[..20])), (length, head.to_owned()));
        }
        // No raw sector, no block.
        assert!(checksums(&[0; 9]).is_empty());
        // Adler-32 from 0, as zlib's adler32(0, ..) gives it.
        assert_eq!(adler32(b"Wikipedia"), 0x11dd_0397);
        let long: Vec<u8> = (0..40).flat_map(|_| 0..=255_u8).collect();
        assert_eq!(adler32(&long), 0xcc75_ed1d);
    }

    #[test]
    fn sparse_runs_have_their_longest_forms() {
        let unpack = |packed: &[u8]| {
            let size = u32::from_be_bytes(packed[..4].try_into().unwrap()) as usize;
            let (mut out, mut at) = (Vec::new(), 4);
            while at < packed.len() {
                let byte = packed[at] as usize;
                at += 1;
                if byte & 0x80 != 0 {
                    let count = (byte & 0x7f) + 1;
                    out.extend_from_slice(&packed[at..at + count]);
                    at += count;
                } else {
                    out.extend(std::iter::repeat_n(0, byte + 3));
                }
            }
            assert_eq!(out.len(), size);
            out
        };
        let mut data = vec![1_u8; 0x81];
        data.extend([0; 132]);
        data.extend([5, 0, 0, 6, 0, 0]);
        let packed = sparse(&data);
        assert_eq!(unpack(&packed), data);
        assert_eq!(packed[4..6], [0x80, 1]);
        assert_eq!(packed[6], 0xff);
        // 132 zeros: 3, then 129.
        assert_eq!(packed[6 + 1 + 0x80..6 + 1 + 0x80 + 2], [0, 126]);
        // Short zero runs stay in the literal run, also at the end.
        assert_eq!(packed[6 + 1 + 0x80 + 2..], [0x85, 5, 0, 0, 6, 0, 0]);
        for length in 0..300 {
            let data: Vec<u8> = (0..length).map(|at| u8::from(at % 7 == 0)).collect();
            assert_eq!(unpack(&sparse(&data)), data);
        }
    }

    #[test]
    fn a_full_table_and_unsupported_members_fail_closed() {
        let data = payload(10, 9);
        let bytes = build(&[("a", &data, false), ("b", &data, false)], 2, 3);
        let (file, mut archive) = open(&bytes);
        let new = [NewMember {
            name: "c",
            data: &data,
            storage: Storage::Compressed,
        }];
        assert_eq!(archive.check_add(&new).unwrap_err(), MpqError::Full);
        assert_eq!(archive.add(&new).unwrap_err(), MpqError::Full);
        // Refused before any write.
        assert_eq!(std::fs::read(file.path()).unwrap(), bytes);
        assert!(Archive::open(tempfile::tempfile().unwrap()).is_err());
        let mut broken = bytes.clone();
        broken[0] = b'X';
        let mut file = tempfile::NamedTempFile::new().unwrap();
        file.write_all(&broken).unwrap();
        assert_eq!(
            Archive::open(file.reopen().unwrap()).err(),
            Some(MpqError::Format)
        );
        // A compressed unit with another method than zlib.
        assert_eq!(
            inflate(&[0x08, 1, 2], 10).unwrap_err(),
            MpqError::Unsupported
        );
    }
}
