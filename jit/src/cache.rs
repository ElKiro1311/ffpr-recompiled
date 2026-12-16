//! Persistent ASLR-safe on-device relocatable JIT code cache (`<userdir>/jit_cache/`).
//!
//! Format: append-only binary log `<cache_dir>/ninahjit-v<version>-<arch>-<build id of the game>.bin`.
//! Each record stores the unpatched relocatable machine code + `(offset, helper_id)` table.
//! On reload, `patch_relocs` fills in current-process helper addresses so cached code is
//! 100% ASLR-safe across restarts, and truncated tail records are safely ignored.

use crate::arena::{CodeTable, WxArena};
use crate::cpu::SeNtFn64;
use crate::lower::{patch_relocs, CompiledCode};
use crate::memory::HELPER_COUNT;
use std::fs::{self, File, OpenOptions};
use std::io::{BufReader, Read, Seek, SeekFrom, Write};
use std::path::PathBuf;
use std::sync::Mutex;

const CACHE_MAGIC: &[u8; 8] = b"NINAHJT1";
const CACHE_VERSION: u32 = 11;
const RECORD_MAGIC: u32 = 0x5245_4331; // "REC1"

pub const FLAG_EH: u32 = 4;

/// Functions on their way to the arena together.
#[derive(Default)]
struct Batch {
    entries: Vec<(u64, bool)>,
    codes: Vec<Vec<u8>>,
    bytes: usize,
}
impl Batch {
    fn push(&mut self, va: u64, has_eh: bool, code: Vec<u8>) {
        self.bytes += code.len();
        self.entries.push((va, has_eh));
        self.codes.push(code);
    }
    fn emit(&mut self, arena: &WxArena, nt_table: &CodeTable) -> bool {
        if self.codes.is_empty() {
            return true;
        }
        let Ok(ptrs) = arena.emit_all(&self.codes) else { return false };
        for (&(va, has_eh), p) in self.entries.iter().zip(ptrs) {
            let func: SeNtFn64 = unsafe { core::mem::transmute(p) };
            nt_table.insert_tagged(va, func, has_eh);
        }
        *self = Self::default();
        true
    }
}

pub struct DiskCache {
    path: PathBuf,
    writer: Mutex<Option<File>>,
}

impl DiskCache {
    pub fn open_and_load(
        cache_dir: &str,
        build_id: &str,
        pe_size: u64,
        arena: &WxArena,
        nt_table: &CodeTable,
    ) -> (Option<Self>, usize) {
        if cache_dir.is_empty() {
            return (None, 0);
        }
        let dir = PathBuf::from(cache_dir);
        if fs::create_dir_all(&dir).is_err() {
            return (None, 0);
        }
        // Code made for a processor with more instructions must not reach one without them.
        #[cfg(target_arch = "aarch64")]
        let arch = format!(
            "aarch64{}{:?}",
            if crate::lower::host_has_lse() { "Lse" } else { "" },
            crate::lower::host_order()
        );
        #[cfg(not(target_arch = "aarch64"))]
        let arch = std::env::consts::ARCH;
        let path = dir.join(format!("ninahjit-v{CACHE_VERSION}-{arch}-{build_id}.bin"));
        // Code from an earlier translator, or for another build of the game, would only take space.
        if let Ok(files) = fs::read_dir(&dir) {
            for f in files.flatten() {
                let n = f.file_name().to_string_lossy().into_owned();
                if n.starts_with("ninahjit-v") && f.path() != path {
                    let _ = fs::remove_file(f.path());
                }
            }
        }

        let mut loaded = 0usize;
        let mut valid_len = 0u64;
        let mut header_ok = false;
        let mut batch = Batch::default();

        if let Ok(f) = File::open(&path) {
            let mut f = BufReader::with_capacity(1 << 20, f);
            let mut hdr = [0u8; 24];
            if f.read_exact(&mut hdr).is_ok()
                && &hdr[0..8] == CACHE_MAGIC
                && u32::from_le_bytes(hdr[8..12].try_into().unwrap()) == CACHE_VERSION
                && u32::from_le_bytes(hdr[12..16].try_into().unwrap()) == HELPER_COUNT as u32
                && u64::from_le_bytes(hdr[16..24].try_into().unwrap()) == pe_size
            {
                header_ok = true;
                valid_len = 24;
                let mut rec_hdr = [0u8; 24];
                while f.read_exact(&mut rec_hdr).is_ok() {
                    let rmagic = u32::from_le_bytes(rec_hdr[0..4].try_into().unwrap());
                    if rmagic != RECORD_MAGIC {
                        break;
                    }
                    let va = u64::from_le_bytes(rec_hdr[4..12].try_into().unwrap());
                    let flags = u32::from_le_bytes(rec_hdr[12..16].try_into().unwrap());
                    let code_len = u32::from_le_bytes(rec_hdr[16..20].try_into().unwrap()) as usize;
                    let reloc_count = u32::from_le_bytes(rec_hdr[20..24].try_into().unwrap()) as usize;
                    if code_len == 0 || code_len > 4 * 1024 * 1024 || reloc_count > 65536 {
                        break;
                    }
                    let mut rel_buf = vec![0u8; reloc_count * 8];
                    if f.read_exact(&mut rel_buf).is_err() {
                        break;
                    }
                    let mut code_buf = vec![0u8; code_len];
                    if f.read_exact(&mut code_buf).is_err() {
                        break;
                    }
                    let mut relocs = Vec::with_capacity(reloc_count);
                    for i in 0..reloc_count {
                        let off = u32::from_le_bytes(rel_buf[i * 8..i * 8 + 4].try_into().unwrap());
                        let id = u32::from_le_bytes(rel_buf[i * 8 + 4..i * 8 + 8].try_into().unwrap());
                        relocs.push((off, id));
                    }
                    if patch_relocs(&mut code_buf, &relocs, nt_table).is_err() {
                        break;
                    }
                    batch.push(va, (flags & FLAG_EH) != 0, code_buf);
                    if batch.bytes > 1 << 20 && !batch.emit(arena, nt_table) {
                        break;
                    }
                    loaded += 1;
                    valid_len += 24 + (reloc_count as u64) * 8 + (code_len as u64);
                }
            }
        }
        batch.emit(arena, nt_table);

        let writer = if header_ok {
            let mut f = OpenOptions::new().read(true).write(true).open(&path).ok();
            if let Some(ref mut file) = f {
                let _ = file.set_len(valid_len);
                let _ = file.seek(SeekFrom::End(0));
            }
            f
        } else {
            let mut f = OpenOptions::new()
                .create(true)
                .truncate(true)
                .write(true)
                .open(&path)
                .ok();
            if let Some(ref mut file) = f {
                let mut hdr = [0u8; 24];
                hdr[0..8].copy_from_slice(CACHE_MAGIC);
                hdr[8..12].copy_from_slice(&CACHE_VERSION.to_le_bytes());
                hdr[12..16].copy_from_slice(&(HELPER_COUNT as u32).to_le_bytes());
                hdr[16..24].copy_from_slice(&pe_size.to_le_bytes());
                if file.write_all(&hdr).is_err() {
                    f = None;
                }
            }
            f
        };

        eprintln!(
            "[jit] cache path={} loaded={} bytes={}",
            path.display(),
            loaded,
            valid_len
        );

        (
            Some(Self {
                path,
                writer: Mutex::new(writer),
            }),
            loaded,
        )
    }

    pub fn append(&self, va: u64, flags: u32, unpatched: &CompiledCode) {
        let Ok(mut guard) = self.writer.lock() else {
            return;
        };
        let Some(ref mut f) = *guard else {
            return;
        };
        let mut buf = Vec::with_capacity(24 + unpatched.relocs.len() * 8 + unpatched.bytes.len());
        buf.extend_from_slice(&RECORD_MAGIC.to_le_bytes());
        buf.extend_from_slice(&va.to_le_bytes());
        buf.extend_from_slice(&flags.to_le_bytes());
        buf.extend_from_slice(&(unpatched.bytes.len() as u32).to_le_bytes());
        buf.extend_from_slice(&(unpatched.relocs.len() as u32).to_le_bytes());
        for &(off, id) in &unpatched.relocs {
            buf.extend_from_slice(&off.to_le_bytes());
            buf.extend_from_slice(&id.to_le_bytes());
        }
        buf.extend_from_slice(&unpatched.bytes);
        if f.write_all(&buf).is_err() {
            *guard = None;
        }
    }

    pub fn path(&self) -> &PathBuf {
        &self.path
    }
}
