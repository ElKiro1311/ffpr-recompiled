//! Clean-room `libninahjit.so` entrypoint: on-device x86-64 -> ARM64/x86-64 Cranelift JIT
//! for multi-module Win64 PE images (zero copyrighted game bytes).

pub mod ahead;
pub mod arena;
pub mod cache;
pub mod cpu;
pub mod decoder;
pub mod lower;
pub mod lower_ext;
pub mod memory;
#[cfg(test)]
mod difftest;
#[cfg(test)]
mod offline;

use crate::arena::{CodeTable, WxArena};
use crate::cache::{DiskCache, FLAG_EH};
use crate::cpu::*;
use crate::decoder::MappedPe;
use core::ffi::{c_char, c_void, CStr};
use crate::lower::CompiledCode;
use std::collections::HashSet;
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Condvar, Mutex, OnceLock, RwLock};

struct JitEngine {
    images: RwLock<Vec<MappedPe>>,
    nt_table: CodeTable,
    arena: WxArena,
    /// Functions that a thread of the game is compiling, because it needs them now.
    compiling: Mutex<HashSet<u64>>,
    compiled: Condvar,
    cache: RwLock<Option<DiskCache>>,
    compiled_count: AtomicU64,
    cache_loaded_count: AtomicU64,
}

impl JitEngine {
    fn new() -> Self {
        Self {
            images: RwLock::new(Vec::new()),
            nt_table: CodeTable::new(),
            arena: WxArena::new(),
            compiling: Mutex::new(HashSet::new()),
            compiled: Condvar::new(),
            cache: RwLock::new(None),
            compiled_count: AtomicU64::new(0),
            cache_loaded_count: AtomicU64::new(0),
        }
    }

    #[inline(always)]
    pub(crate) fn nt_fast_lookup(&self, target: u64) -> Option<(SeNtFn64, bool)> {
        if let Some(hit) = self.nt_table.get_tagged(target) {
            return Some(hit);
        }
        self.find_or_compile(target)
    }

    fn find_or_compile(&self, target: u64) -> Option<(SeNtFn64, bool)> {
        {
            let mut busy = self.compiling.lock().unwrap();
            loop {
                if let Some(hit) = self.nt_table.get_tagged(target) {
                    return Some(hit);
                }
                if busy.insert(target) {
                    break;
                }
                busy = self.compiled.wait(busy).unwrap();
            }
        }
        if let Some((code, has_eh)) = self.translate(target) {
            self.publish(vec![(target, has_eh, code)], true);
        }
        self.compiling.lock().unwrap().remove(&target);
        self.compiled.notify_all();
        self.nt_table.get_tagged(target)
    }

    fn translate(&self, target: u64) -> Option<(CompiledCode, bool)> {
        let imgs = self.images.read().unwrap();
        let pe = imgs.iter().find(|p| p.contains_code(target))?;
        let has_eh = pe.is_eh_entry(target);
        let decoded = match decoder::decode_function(pe, target, 0) {
            Ok(d) => d,
            Err(e) => {
                eprintln!("[jit] decode_err target=0x{target:x} err={e}");
                return None;
            }
        };
        match lower::compile_function(&decoded, 0, true, has_eh) {
            Ok(c) => Some((c, has_eh)),
            Err(e) => {
                eprintln!("[jit] compile_err target=0x{target:x} err={e}");
                None
            }
        }
    }

    /// Writes compiled functions to the disk cache and to memory, next to each other, and makes them callable.
    /// Those that another thread has finished in the meantime are left out, unless `wanted`.
    fn publish(&self, batch: Vec<(u64, bool, CompiledCode)>, wanted: bool) {
        let mut entries = Vec::with_capacity(batch.len());
        let mut codes = Vec::with_capacity(batch.len());
        let cache = self.cache.read().unwrap();
        for (target, has_eh, code) in batch {
            if !wanted && self.nt_table.get_tagged(target).is_some() {
                continue;
            }
            // (the cache keeps the code as it was before patching)
            if let Some(dc) = cache.as_ref() {
                dc.append(target, if has_eh { FLAG_EH } else { 0 }, &code);
            }
            let mut patched = code.bytes;
            if let Err(e) = lower::patch_relocs(&mut patched, &code.relocs, &self.nt_table) {
                eprintln!("[jit] reloc_err target=0x{target:x} err={e}");
                continue;
            }
            entries.push((target, has_eh));
            codes.push(patched);
        }
        if codes.is_empty() {
            return;
        }
        match self.arena.emit_all(&codes) {
            Ok(ptrs) => {
                for (&(target, has_eh), p) in entries.iter().zip(ptrs) {
                    let func: SeNtFn64 = unsafe { core::mem::transmute(p) };
                    self.nt_table.insert_tagged(target, func, has_eh);
                }
                self.compiled_count.fetch_add(entries.len() as u64, Ordering::Relaxed);
            }
            Err(e) => eprintln!("[jit] arena_err err={e}"),
        }
    }

    /// Translates the functions of `list` that are not there yet, in the order of the list.
    /// `pause_ms` is slept between batches (0 = no pause); each batch is published
    /// (and so saved to the disk cache) before the pause, so closing midway keeps it.
    fn translate_ahead(&self, list: &[u64], next: &AtomicUsize, pause_ms: u32) {
        const STEP: usize = 16;
        let mut first = true;
        loop {
            if !first && pause_ms > 0 {
                std::thread::sleep(std::time::Duration::from_millis(pause_ms as u64));
            }
            first = false;
            let from = next.fetch_add(STEP, Ordering::Relaxed);
            if from >= list.len() {
                return;
            }
            let mut batch = Vec::with_capacity(STEP);
            for &target in &list[from..list.len().min(from + STEP)] {
                if self.nt_table.get_tagged(target).is_none() {
                    if let Some((code, has_eh)) = self.translate(target) {
                        batch.push((target, has_eh, code));
                    }
                }
            }
            self.publish(batch, false);
        }
    }
}

/// Tells builds of a game apart: the translated code of one is of no use to another.
/// The code bytes of every image are in it, so bytes changed before the first translation (walk.c) give
/// another identity, and with them no change (walk off) the identity is the one players already have.
pub(crate) fn build_id(images: &[MappedPe]) -> String {
    let mut h = 0xCBF2_9CE4_8422_2325u64;
    for pe in images {
        let code = unsafe { core::slice::from_raw_parts(pe.bytes.add((pe.code_lo - pe.base) as usize), (pe.code_hi - pe.code_lo) as usize) };
        for w in code.chunks_exact(8) {
            h = (h ^ u64::from_le_bytes(w.try_into().unwrap())).wrapping_mul(0x9E37_79B9_7F4A_7C15);
            h ^= h >> 32;
        }
        h = h.wrapping_add(pe.size as u64);
    }
    format!("{h:016x}")
}

static ENGINE: OnceLock<JitEngine> = OnceLock::new();

fn engine() -> &'static JitEngine {
    ENGINE.get_or_init(JitEngine::new)
}

#[inline(always)]
pub(crate) fn nt_fast_lookup_global(entry: u64) -> Option<(SeNtFn64, bool)> {
    engine().nt_fast_lookup(entry)
}

// ============================================================================
// Clean-room C ABI (`runtime/src/w64_jit.h`)
// ============================================================================

/// An access at `pc` was misaligned (SIGBUS). `regs`: x0 to x30 and SP. Returns 0 if it is not from compiled
/// code, 1 if it is done (go on after it), 2 if it can be tried again.
///
/// The instruction loses its order from then on: what does not fit in 16 bytes is data being copied, not
/// something that threads use to talk to each other.
#[cfg(target_arch = "aarch64")]
#[no_mangle]
pub unsafe extern "C" fn w64_jit_misaligned(pc: usize, regs: *mut u64) -> i32 {
    misaligned(&engine().arena, pc, regs)
}

#[cfg(target_arch = "aarch64")]
pub(crate) unsafe fn misaligned(arena: &arena::WxArena, pc: usize, regs: *mut u64) -> i32 {
    if !arena.contains(pc) {
        return 0;
    }
    let Some(m) = lower::decode_ordered((pc as *const u32).read_volatile()) else {
        return 2; // (another thread has just been here)
    };
    let at = (*regs.add(m.base)).wrapping_add(m.offset as u64);
    if m.store {
        let v = if m.reg == 31 { 0 } else { *regs.add(m.reg) };
        std::sync::atomic::fence(Ordering::SeqCst);
        match m.bytes {
            2 => (at as *mut u16).write_unaligned(v as u16),
            4 => (at as *mut u32).write_unaligned(v as u32),
            _ => (at as *mut u64).write_unaligned(v),
        }
    } else {
        let v = match m.bytes {
            2 => (at as *const u16).read_unaligned() as u64,
            4 => (at as *const u32).read_unaligned() as u64,
            _ => (at as *const u64).read_unaligned(),
        };
        std::sync::atomic::fence(Ordering::SeqCst);
        let unused = 64 - 8 * m.bytes as u32;
        let v = match m.signed {
            None => v,
            Some(true) => ((v << unused) as i64 >> unused) as u64,
            Some(false) => ((v << unused) as i64 >> unused) as u32 as u64,
        };
        if m.reg != 31 {
            *regs.add(m.reg) = v;
        }
    }
    arena.patch(pc, m.plain);
    1
}

#[no_mangle]
pub unsafe extern "C" fn w64_jit_set_eh_hook(eh_call_fn: *mut c_void) {
    memory::EH_CALL_HOOK.store(eh_call_fn, Ordering::Release);
}

#[no_mangle]
pub unsafe extern "C" fn w64_jit_init(
    image_base: u64,
    image_bytes: *const u8,
    image_size: usize,
) -> i32 {
    if image_bytes.is_null() || image_size == 0 {
        return -1;
    }
    let eng = engine();
    let pe = MappedPe::from_memory(image_base, image_bytes, image_size);
    eng.nt_table.clear();
    eprintln!(
        "[jit] init base=0x{:x} size=0x{:x} code=0x{:x}..0x{:x} pdata={} eh={}",
        pe.base,
        pe.size,
        pe.code_lo,
        pe.code_hi,
        pe.pdata.len(),
        pe.eh_funcs.len()
    );
    let mut imgs = eng.images.write().unwrap();
    imgs.clear();
    imgs.push(pe);
    0
}

#[no_mangle]
pub unsafe extern "C" fn w64_jit_add_image(
    image_base: u64,
    image_bytes: *const u8,
    image_size: usize,
) -> i32 {
    if image_bytes.is_null() || image_size == 0 {
        return -1;
    }
    let eng = engine();
    let pe = MappedPe::from_memory(image_base, image_bytes, image_size);
    eprintln!(
        "[jit] add_image base=0x{:x} size=0x{:x} code=0x{:x}..0x{:x} pdata={} eh={}",
        pe.base,
        pe.size,
        pe.code_lo,
        pe.code_hi,
        pe.pdata.len(),
        pe.eh_funcs.len()
    );
    eng.images.write().unwrap().push(pe);
    0
}

/// Opens the cache of translated code, once every image is there. `id_out` (17 bytes) gets the game's build id.
#[no_mangle]
pub unsafe extern "C" fn w64_jit_open_cache(cache_dir: *const c_char, id_out: *mut c_char) {
    let eng = engine();
    let imgs = eng.images.read().unwrap();
    let id = build_id(&imgs);
    if !id_out.is_null() {
        core::ptr::copy_nonoverlapping(id.as_ptr() as *const c_char, id_out, 16);
        *id_out.add(16) = 0;
    }
    let dir = if cache_dir.is_null() { "" } else { CStr::from_ptr(cache_dir).to_str().unwrap_or("") };
    let size = imgs.iter().map(|p| p.size as u64).sum();
    let (dc, loaded) = DiskCache::open_and_load(dir, &id, size, &eng.arena, &eng.nt_table);
    eng.cache_loaded_count.store(loaded as u64, Ordering::Relaxed);
    *eng.cache.write().unwrap() = dc;
}

/// Translates functions that the game is known to use, in threads of low priority, so that it finds them ready.
/// `list`: 32-bit offsets from 0x140000000, in the order in which the game came to need them.
/// `requested_threads`: 0 = factory (see `ahead::factory_threads`), 1..=12 = that many threads.
/// `pause_ms`: slept between batches (clamped by `ahead::clamp_pause`); reported back through `done`.
#[no_mangle]
pub unsafe extern "C" fn w64_jit_translate_ahead(list: *const u8, size: usize, requested_threads: i32, pause_ms: u32, done: extern "C" fn(count: u32, ms: u32, threads: u32, pause_ms: u32)) {
    let bytes = core::slice::from_raw_parts(list, size);
    let list: Arc<Vec<u64>> = Arc::new(
        bytes.chunks_exact(4).map(|b| 0x1_4000_0000 + u32::from_le_bytes(b.try_into().unwrap()) as u64)
            .filter(|&t| engine().nt_table.get_tagged(t).is_none()).collect(),
    );
    if list.is_empty() {
        return;
    }
    let available = std::thread::available_parallelism().map_or(2, |n| n.get());
    let threads = ahead::resolve_threads(requested_threads, available);
    let pause_ms = ahead::clamp_pause(pause_ms);
    let (next, left) = (Arc::new(AtomicUsize::new(0)), Arc::new(AtomicUsize::new(threads)));
    let start = std::time::Instant::now();
    for _ in 0..threads {
        let (list, next, running) = (list.clone(), next.clone(), left.clone());
        let t = std::thread::Builder::new().name("translate".into()).stack_size(16 << 20).spawn(move || {
            libc::setpriority(libc::PRIO_PROCESS, 0, 10); // (only this thread)
            engine().translate_ahead(&list, &next, pause_ms);
            if running.fetch_sub(1, Ordering::AcqRel) == 1 {
                done(list.len() as u32, start.elapsed().as_millis() as u32, threads as u32, pause_ms);
            }
        });
        if t.is_err() {
            left.fetch_sub(1, Ordering::AcqRel);
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn w64_jit_call(c: *mut SeCpu, mut target: u64) -> i32 {
    if c.is_null() {
        return SE_TARGET;
    }
    let eng = engine();
    loop {
        let Some((func, has_eh)) = eng.nt_fast_lookup(target) else {
            if let Some(disp) = (*c).dispatch {
                return disp(c, target);
            }
            (*c).rip = target;
            (*c).error = SE_TARGET;
            return SE_TARGET;
        };
        let rc = memory::invoke_jit(c, target, func, has_eh);
        if rc == SE_TAIL_PENDING && (*c).error == SE_OK {
            target = (*c).rip;
            continue;
        }
        return rc;
    }
}

/// Direct continuation entry (skips EH push since caller's landing pad is already active).
#[no_mangle]
pub unsafe extern "C" fn w64_jit_call_raw(c: *mut SeCpu, mut target: u64) -> i32 {
    if c.is_null() {
        return SE_TARGET;
    }
    let eng = engine();
    let Some((func, _)) = eng.nt_fast_lookup(target) else {
        (*c).rip = target;
        (*c).error = SE_TARGET;
        return SE_TARGET;
    };
    let mut rc = func(c);
    while rc == SE_TAIL_PENDING && (*c).error == SE_OK {
        target = (*c).rip;
        let Some((f2, eh2)) = eng.nt_fast_lookup(target) else {
            if let Some(disp) = (*c).dispatch {
                return disp(c, target);
            }
            (*c).rip = target;
            (*c).error = SE_TARGET;
            return SE_TARGET;
        };
        rc = memory::invoke_jit(c, target, f2, eh2);
    }
    rc
}

/// Debugging (fault handlers): guest entry of the compiled function that contains `pc`, 0 if none.
#[no_mangle]
pub unsafe extern "C" fn w64_jit_find_host(pc: usize, host_entry: *mut usize) -> u64 {
    match engine().nt_table.find_host(pc) {
        Some((va, p)) => {
            if !host_entry.is_null() {
                *host_entry = p;
            }
            va
        }
        None => 0,
    }
}

#[no_mangle]
pub extern "C" fn w64_jit_stats(compiled_out: *mut u64, cached_out: *mut u64) {
    let eng = engine();
    if !compiled_out.is_null() {
        unsafe { *compiled_out = eng.compiled_count.load(Ordering::Relaxed); }
    }
    if !cached_out.is_null() {
        unsafe { *cached_out = eng.cache_loaded_count.load(Ordering::Relaxed); }
    }
}
