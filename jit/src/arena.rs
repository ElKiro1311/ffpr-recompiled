//! W^X executable code arena (Android 10-15 SELinux & 16 KiB page safe) +
//! lock-free compiled-function lookup table.

use crate::cpu::SeNtFn64;
use std::collections::HashMap;
use std::ptr;
use std::sync::atomic::{AtomicPtr, AtomicU64, AtomicUsize, Ordering};
use std::sync::Mutex;

const CACHE_SLOTS: usize = 1 << 18; // 262,144 slots (~4 MiB)
const CACHE_MASK: usize = CACHE_SLOTS - 1;
const CHUNK_SIZE: usize = 4 * 1024 * 1024; // 4 MiB W^X slabs

struct Slot {
    target: AtomicU64,
    fn_ptr: AtomicPtr<u8>,
}

/// What compiled code calls for a guest function: the stub that finds it, then the function itself.
/// One per called function, packed together, so that calls touch little memory.
#[repr(C)]
pub struct LinkCell {
    pub func: AtomicUsize,
    pub target: AtomicU64,
}

pub struct CodeTable {
    slots: Box<[Slot]>,
    fallback: Mutex<HashMap<u64, usize>>,
    cells: Mutex<Cells>,
}

#[derive(Default)]
struct Cells {
    map: HashMap<u64, &'static LinkCell>,
    free: &'static [LinkCell],
}

impl CodeTable {
    pub fn new() -> Self {
        let mut v = Vec::with_capacity(CACHE_SLOTS);
        for _ in 0..CACHE_SLOTS {
            v.push(Slot {
                target: AtomicU64::new(0),
                fn_ptr: AtomicPtr::new(ptr::null_mut()),
            });
        }
        Self {
            slots: v.into_boxed_slice(),
            fallback: Mutex::new(HashMap::new()),
            cells: Mutex::new(Cells::default()),
        }
    }

    /// Address of the link cell of a guest function. It never moves or goes away.
    pub fn cell(&self, target: u64) -> u64 {
        let mut cs = self.cells.lock().unwrap();
        if let Some(c) = cs.map.get(&target) {
            return *c as *const LinkCell as u64;
        }
        if cs.free.is_empty() {
            const CHUNK: usize = 4096;
            let v: Vec<LinkCell> = (0..CHUNK)
                .map(|_| LinkCell { func: AtomicUsize::new(crate::memory::se_jit_link_stub as *const () as usize), target: AtomicU64::new(0) })
                .collect();
            cs.free = Box::leak(v.into_boxed_slice());
        }
        let (first, rest) = cs.free.split_first().unwrap();
        cs.free = rest;
        first.target.store(target, Ordering::Release);
        if let Some((func, false)) = self.get_tagged(target) {
            first.func.store(func as *const () as usize, Ordering::Release);
        }
        cs.map.insert(target, first);
        first as *const LinkCell as u64
    }

    fn link(&self, target: u64, func: usize) {
        if let Some(c) = self.cells.lock().unwrap().map.get(&target) {
            c.func.store(func, Ordering::Release);
        }
    }

    #[inline(always)]
    fn hash(target: u64) -> usize {
        ((target.wrapping_mul(0x9E37_79B9_7F4A_7C15)) >> 46) as usize & CACHE_MASK
    }

    #[inline(always)]
    fn unpack(raw: usize) -> (SeNtFn64, bool) {
        let has_eh = (raw & 1) != 0;
        let func: SeNtFn64 = unsafe { core::mem::transmute(raw & !1usize) };
        (func, has_eh)
    }

    #[inline(always)]
    pub fn get_tagged(&self, target: u64) -> Option<(SeNtFn64, bool)> {
        let h = Self::hash(target);
        let slot0 = unsafe { self.slots.get_unchecked(h) };
        let k0 = slot0.target.load(Ordering::Relaxed);
        if k0 == target {
            let p = slot0.fn_ptr.load(Ordering::Acquire) as usize;
            if p != 0 {
                return Some(Self::unpack(p));
            }
        } else if k0 == 0 {
            return None;
        }
        self.get_slow_tagged(target, h)
    }

    #[cold]
    #[inline(never)]
    fn get_slow_tagged(&self, target: u64, h: usize) -> Option<(SeNtFn64, bool)> {
        for probe in 1..8 {
            let slot = &self.slots[(h + probe) & CACHE_MASK];
            let k = slot.target.load(Ordering::Relaxed);
            if k == target {
                let p = slot.fn_ptr.load(Ordering::Acquire) as usize;
                if p != 0 {
                    return Some(Self::unpack(p));
                }
            } else if k == 0 {
                return None;
            }
        }
        self.fallback.lock().unwrap().get(&target).copied().map(Self::unpack)
    }

    pub fn insert_tagged(&self, target: u64, func: SeNtFn64, has_eh: bool) {
        self.insert_slot(target, func, has_eh);
        if !has_eh {
            self.link(target, func as *const () as usize);
        }
    }

    fn insert_slot(&self, target: u64, func: SeNtFn64, has_eh: bool) {
        let raw = (func as usize) | (has_eh as usize);
        let ptr_val = raw as *mut u8;
        let h = Self::hash(target);
        for probe in 0..8 {
            let slot = &self.slots[(h + probe) & CACHE_MASK];
            let cur = slot.target.load(Ordering::Relaxed);
            if cur == target {
                slot.fn_ptr.store(ptr_val, Ordering::Release);
                return;
            }
            if cur == 0
                && slot
                    .target
                    .compare_exchange(0, target, Ordering::AcqRel, Ordering::Relaxed)
                    .is_ok()
            {
                slot.fn_ptr.store(ptr_val, Ordering::Release);
                return;
            }
        }
        self.fallback.lock().unwrap().insert(target, raw);
    }

    /// Debugging: the compiled function a host pc belongs to (guest entry, host entry).
    pub fn find_host(&self, pc: usize) -> Option<(u64, usize)> {
        let mut best: Option<(u64, usize)> = None;
        for slot in self.slots.iter() {
            let p = slot.fn_ptr.load(Ordering::Acquire) as usize & !1usize;
            if p != 0 && p <= pc && best.map_or(true, |b| p > b.1) {
                best = Some((slot.target.load(Ordering::Relaxed), p));
            }
        }
        best.filter(|b| pc - b.1 < 0x40_0000)
    }

    pub fn clear(&self) {
        for slot in self.slots.iter() {
            slot.fn_ptr.store(ptr::null_mut(), Ordering::Release);
            slot.target.store(0, Ordering::Release);
        }
        self.fallback.lock().unwrap().clear();
        for c in self.cells.lock().unwrap().map.values() {
            c.func.store(crate::memory::se_jit_link_stub as *const () as usize, Ordering::Release);
        }
    }
}

struct Slab {
    base: *mut u8,
    len: usize,
    used: usize,
}
unsafe impl Send for Slab {}

/// Strict W^X arena: switches current slab RW -> copy -> RX + icache flush.
/// Never maps a page PROT_WRITE|PROT_EXEC simultaneously (Android SELinux safe).
pub struct WxArena {
    slabs: Mutex<Vec<Slab>>,
    page_size: usize,
}

impl WxArena {
    pub fn new() -> Self {
        let ps = unsafe { libc::sysconf(libc::_SC_PAGESIZE) };
        let page_size = if ps > 0 { ps as usize } else { 4096 };
        Self {
            slabs: Mutex::new(Vec::new()),
            page_size,
        }
    }

    fn alloc_slab(&self, min_size: usize) -> Result<Slab, String> {
        let size = (min_size.max(CHUNK_SIZE) + self.page_size - 1) & !(self.page_size - 1);
        let p = unsafe {
            libc::mmap(
                ptr::null_mut(),
                size,
                libc::PROT_READ | libc::PROT_EXEC,
                libc::MAP_PRIVATE | libc::MAP_ANONYMOUS,
                -1,
                0,
            )
        };
        if p == libc::MAP_FAILED {
            return Err(format!("mmap W^X slab failed (size={size})"));
        }
        Ok(Slab {
            base: p as *mut u8,
            len: size,
            used: 0,
        })
    }

    /// Concurrent-safe W^X emit for multi-threaded Unity runtime: always starts on an
    /// unused page so no live thread executing earlier code can ever hit an RW transition.
    pub fn emit_live(&self, code: &[u8]) -> Result<*const u8, String> {
        if code.is_empty() {
            return Err("empty machine code".into());
        }
        let mut slabs = self.slabs.lock().unwrap();
        let need = (code.len() + self.page_size - 1) & !(self.page_size - 1);
        let can_fit = slabs
            .last()
            .map(|s| {
                let aligned = (s.used + self.page_size - 1) & !(self.page_size - 1);
                aligned + need <= s.len
            })
            .unwrap_or(false);
        if !can_fit {
            let slab = self.alloc_slab(need)?;
            slabs.push(slab);
        }
        let slab = slabs.last_mut().unwrap();
        let start_off = (slab.used + self.page_size - 1) & !(self.page_size - 1);
        let dst = unsafe { slab.base.add(start_off) };
        if unsafe { libc::mprotect(dst as *mut _, need, libc::PROT_READ | libc::PROT_WRITE) } != 0 {
            return Err("mprotect RW failed".into());
        }
        unsafe {
            ptr::copy_nonoverlapping(code.as_ptr(), dst, code.len());
            if need > code.len() {
                ptr::write_bytes(dst.add(code.len()), 0, need - code.len());
            }
        }
        if unsafe { libc::mprotect(dst as *mut _, need, libc::PROT_READ | libc::PROT_EXEC) } != 0 {
            return Err("mprotect RX failed".into());
        }
        clear_icache(dst, code.len());
        slab.used = start_off + need;
        Ok(dst)
    }
}

impl WxArena {
    /// Emits several functions next to each other (16-byte aligned), which wastes less memory than a page each.
    pub fn emit_all(&self, codes: &[Vec<u8>]) -> Result<Vec<*const u8>, String> {
        let mut block = Vec::with_capacity(codes.iter().map(|c| c.len() + 15).sum());
        let mut at = Vec::with_capacity(codes.len());
        for c in codes {
            block.resize((block.len() + 15) & !15, 0);
            at.push(block.len());
            block.extend_from_slice(c);
        }
        let p = self.emit_live(&block)?;
        Ok(at.into_iter().map(|o| unsafe { p.add(o) }).collect())
    }
}

#[cfg(target_arch = "aarch64")]
impl WxArena {
    pub fn contains(&self, pc: usize) -> bool {
        self.slabs.lock().unwrap().iter().any(|s| pc.wrapping_sub(s.base as usize) < s.used)
    }

    /// Replace one instruction of code that other threads may be running.
    pub fn patch(&self, at: usize, word: u32) -> bool {
        let _guard = self.slabs.lock().unwrap();
        let page = (at & !(self.page_size - 1)) as *mut libc::c_void;
        let (rx, w) = (libc::PROT_READ | libc::PROT_EXEC, libc::PROT_WRITE);
        unsafe {
            if libc::mprotect(page, self.page_size, rx | w) != 0 {
                return false;
            }
            (*(at as *const std::sync::atomic::AtomicU32)).store(word, Ordering::Release);
            libc::mprotect(page, self.page_size, rx);
        }
        clear_icache(at as *const u8, 4);
        true
    }
}

#[inline]
fn clear_icache(start: *const u8, len: usize) {
    #[cfg(target_arch = "aarch64")]
    unsafe {
        // Explicit ARMv8 D-cache clean to PoU + I-cache invalidate to PoU.
        // Works on all Android ARM64 kernels without needing libgcc __clear_cache.
        let mut ctr: u64;
        core::arch::asm!("mrs {}, ctr_el0", out(reg) ctr, options(nomem, nostack, preserves_flags));
        let dline = 4usize << ((ctr >> 16) & 0xf);
        let iline = 4usize << (ctr & 0xf);
        let s = start as usize;
        let e = s + len;
        let mut p = s & !(dline - 1);
        while p < e {
            core::arch::asm!("dc cvau, {}", in(reg) p, options(nostack, preserves_flags));
            p += dline;
        }
        core::arch::asm!("dsb ish", options(nostack, preserves_flags));
        let mut q = s & !(iline - 1);
        while q < e {
            core::arch::asm!("ic ivau, {}", in(reg) q, options(nostack, preserves_flags));
            q += iline;
        }
        core::arch::asm!("dsb ish; isb", options(nostack, preserves_flags));
    }
    #[cfg(not(target_arch = "aarch64"))]
    {
        let _ = (start, len);
    }
}
