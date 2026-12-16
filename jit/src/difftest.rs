//! Compares translated instructions with a real x86-64 processor.
//!
//! On x86-64, `record` takes every form of instruction used by the given PE files, runs it natively and
//! translated from the same random states, and reports the differences; what both agree on can be written to
//! a file. `replay` runs that file through the translator on any processor (an ARM64 device).
//!
//!   DIFF_PE=<file>@<base hex>[,...] [DIFF_OUT=<file>] [DIFF_STATES=n] cargo test --release record -- --nocapture
//!   DIFF_IN=<file> cargo test --release replay -- --nocapture
//!
//! `x87` does the same with short sequences of the old floating point instructions, which need each other.

use crate::arena::{CodeTable, WxArena};
use crate::cpu::*;
use crate::decoder::{self, MappedPe};
use crate::{lower, offline};
use iced_x86::{Code, CpuidFeature, Decoder, DecoderOptions, EncodingKind, FlowControl, Instruction, Mnemonic, OpKind, Register, RflagsBits};
use std::collections::{BTreeMap, HashMap, HashSet};

/// The test code, its data and the guest stack, at the same address everywhere.
const CODE: u64 = 0x1_6000_0000;
const DATA: u64 = 0x1_6001_0000;
const DATA_SIZE: usize = 0x1_0000;
const STACK: u64 = DATA + 0xC000;
/// Where the 16 conditions are stored after the instruction.
const CONDS: u64 = DATA + 0xFF00;

fn var(n: &str) -> Option<String> {
    std::env::var(n).ok().filter(|v| !v.is_empty())
}

struct Rng(u64);
impl Rng {
    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }
    fn below(&mut self, n: u64) -> u64 {
        self.next() % n
    }
    /// An integer of the kind programs use, or one at the edges of a size.
    fn int(&mut self) -> u64 {
        const EDGES: [u64; 16] = [
            0, 1, 2, u64::MAX, 0x7f, 0x80, 0xff, 0x7fff, 0x8000, 0xffff, 0x7fff_ffff, 0x8000_0000, 0xffff_ffff,
            0x7fff_ffff_ffff_ffff, 0x8000_0000_0000_0000, 0x1_0000_0000,
        ];
        match self.below(6) {
            0 | 1 => self.next(),
            2 => self.below(40),
            3 => (self.below(40) as i64).wrapping_neg() as u64,
            4 => self.next() as u32 as u64,
            _ => EDGES[self.below(16) as usize],
        }
    }
    fn f32(&mut self) -> f32 {
        const SPECIAL: [f32; 12] = [
            0.0, -0.0, 1.0, -1.0, 0.5, 1.5, 2.5, f32::INFINITY, f32::NEG_INFINITY, f32::NAN, 2147483648.0, -2147483648.0,
        ];
        match self.below(5) {
            0 => SPECIAL[self.below(12) as usize],
            1 => f32::from_bits(self.next() as u32),
            2 => (self.below(2000) as f32 - 1000.0) / 8.0,
            _ => (self.next() as i32) as f32 / 65536.0,
        }
    }
    fn f64(&mut self) -> f64 {
        const SPECIAL: [f64; 12] = [
            0.0, -0.0, 1.0, -1.0, 0.5, 1.5, 2.5, f64::INFINITY, f64::NEG_INFINITY, f64::NAN, 9223372036854775808.0, -2147483649.0,
        ];
        match self.below(5) {
            0 => SPECIAL[self.below(12) as usize],
            1 => f64::from_bits(self.next()),
            2 => (self.below(2000) as f64 - 1000.0) / 8.0,
            _ => (self.next() as i64) as f64 / 4294967296.0,
        }
    }
    fn vec(&mut self) -> [u8; 16] {
        let mut v = [0u8; 16];
        match self.below(4) {
            0 => (0..4).for_each(|i| v[i * 4..i * 4 + 4].copy_from_slice(&self.f32().to_le_bytes())),
            1 => (0..2).for_each(|i| v[i * 8..i * 8 + 8].copy_from_slice(&self.f64().to_le_bytes())),
            2 => (0..2).for_each(|i| v[i * 8..i * 8 + 8].copy_from_slice(&self.int().to_le_bytes())),
            _ => (0..2).for_each(|i| v[i * 8..i * 8 + 8].copy_from_slice(&self.next().to_le_bytes())),
        }
        v
    }
}

#[repr(C, align(16))]
#[derive(Clone)]
struct State {
    r: [u64; 16],
    xmm: [[u8; 16]; 16],
    flags: u64,
}

/// One instruction (with its example bytes) to run.
#[derive(Clone)]
struct Case {
    text: String,
    bytes: Vec<u8>,
}

fn gpr(r: Register) -> Option<usize> {
    if r.is_gpr() { Some(r.full_register() as usize - Register::RAX as usize) } else { None }
}

fn decode(bytes: &[u8], ip: u64) -> Instruction {
    Decoder::with_ip(64, bytes, ip, DecoderOptions::NONE).decode()
}

/// Can it run alone, with addresses chosen by the test?
fn testable(i: &Instruction) -> bool {
    // (AVX code is never reached: CPUID says that there is none)
    if i.is_invalid() || i.encoding() != EncodingKind::Legacy || i.flow_control() != FlowControl::Next || i.is_privileged() || i.is_stack_instruction() {
        return false;
    }
    if matches!(i.segment_prefix(), Register::GS | Register::FS) {
        return false;
    }
    // (an x87 instruction depends on those before it)
    if i.code().cpuid_features().iter().any(|f| matches!(f, CpuidFeature::FPU | CpuidFeature::FPU287 | CpuidFeature::FPU387)) {
        return false;
    }
    // (the runtime announces nothing after SSE2)
    if i.code().cpuid_features().iter().any(|f| !matches!(f,
        CpuidFeature::INTEL8086 | CpuidFeature::INTEL186 | CpuidFeature::INTEL286 | CpuidFeature::INTEL386 | CpuidFeature::INTEL486
        | CpuidFeature::X64 | CpuidFeature::CMOV | CpuidFeature::CX8 | CpuidFeature::CMPXCHG16B | CpuidFeature::SSE | CpuidFeature::SSE2
        | CpuidFeature::MULTIBYTENOP | CpuidFeature::POPCNT | CpuidFeature::SSSE3 | CpuidFeature::SSE3 | CpuidFeature::SSE4_1))
    {
        return false;
    }
    use Mnemonic::*;
    // (approximations, different in every processor)
    if matches!(i.mnemonic(), Rcpps | Rcpss | Rsqrtps | Rsqrtss) {
        return false;
    }
    if matches!(i.mnemonic(), Cpuid | Xgetbv | Rdtsc | Rdtscp | Pause | Nop | Ldmxcsr | Stmxcsr | Fxsave | Fxrstor | Std | Cld
        | Rdrand | Rdseed | Int3 | Ud2 | Hlt | Emms | Pushfq | Popfq)
    {
        return false;
    }
    let mut f = iced_x86::InstructionInfoFactory::new();
    let writes_rsp = f.info(i).used_registers().iter().any(|u| {
        u.register().full_register() == Register::RSP
            && !matches!(u.access(), iced_x86::OpAccess::Read | iced_x86::OpAccess::CondRead)
    });
    !writes_rsp && !(0..i.op_count()).any(|k| i.op_kind(k) == OpKind::Register && i.op_register(k).is_segment_register())
}

/// Instructions that the translator treats alike share a key.
fn key(i: &Instruction) -> (Code, Vec<u8>) {
    let mut k = vec![i.has_lock_prefix() as u8 | (i.has_rep_prefix() as u8) << 1 | (i.has_repne_prefix() as u8) << 2];
    let regs: Vec<Register> = (0..i.op_count()).filter(|&o| i.op_kind(o) == OpKind::Register).map(|o| i.op_register(o)).collect();
    for (n, r) in regs.iter().enumerate() {
        let high = matches!(r, Register::AH | Register::BH | Register::CH | Register::DH);
        let same = regs[..n].iter().position(|p| p.full_register() == r.full_register()).map_or(9, |p| p as u8);
        k.push(high as u8 | same << 1);
    }
    for o in 0..i.op_count() {
        k.push(i.op_kind(o) as u8);
        if i.op_kind(o) == OpKind::Memory {
            let b = i.memory_base();
            k.push((b == Register::None) as u8 | (b == Register::RIP) as u8 * 2 | (b == Register::RSP) as u8 * 4);
            k.push(if i.memory_index() == Register::None { 0 } else { i.memory_index_scale() as u8 });
            let mem_reg = regs.iter().any(|r| r.full_register() == b.full_register() || r.full_register() == i.memory_index().full_register());
            k.push(mem_reg as u8);
        }
    }
    if i.op_count() > 0 && matches!(i.op_kind(i.op_count() - 1), OpKind::Immediate8 | OpKind::Immediate8_2nd) {
        k.push(i.immediate8()); // (a shift count or a shuffle)
    }
    (i.code(), k)
}

/// The bytes of `i` moved to `ip`; a RIP-relative operand then points to `target`.
fn relocate(bytes: &[u8], ip: u64, target: u64) -> Option<Vec<u8>> {
    let mut v = bytes.to_vec();
    let mut d = Decoder::with_ip(64, bytes, ip, DecoderOptions::NONE);
    let i = d.decode();
    if i.is_ip_rel_memory_operand() {
        let c = d.get_constant_offsets(&i);
        if c.displacement_size() != 4 {
            return None;
        }
        let rel = target.wrapping_sub(i.next_ip()) as i64 as i32;
        v[c.displacement_offset()..c.displacement_offset() + 4].copy_from_slice(&rel.to_le_bytes());
    }
    Some(v)
}

/// The whole test function: the instruction, the 16 conditions and `ret`. `split`: the conditions are in
/// another block, where the translator no longer knows what set the flags.
fn program(bytes: &[u8], target: u64, split: bool) -> Option<Vec<u8>> {
    let mut v = relocate(bytes, CODE, target)?;
    if split {
        v.extend([0xEB, 0x00]);
    }
    for cc in 0..16u64 {
        let next = CODE + v.len() as u64 + 7;
        v.extend([0x0F, 0x90 + cc as u8, 0x05]);
        v.extend(((CONDS + cc).wrapping_sub(next) as i64 as i32).to_le_bytes());
    }
    v.push(0xC3);
    Some(v)
}

/// A random state in which the instruction reads and writes only the data area.
fn state(i: &Instruction, rng: &mut Rng, target: u64) -> Option<State> {
    let mut s = State { r: [0; 16], xmm: [[0; 16]; 16], flags: 0 };
    s.r.iter_mut().for_each(|r| *r = rng.int());
    s.xmm.iter_mut().for_each(|x| *x = rng.vec());
    s.flags = 2 | rng.next() & FLAG_ARITH;
    s.r[4] = STACK;
    if matches!(i.mnemonic(), Mnemonic::Div | Mnemonic::Idiv) {
        // No overflow: a small dividend and a divisor that is not zero.
        s.r[0] = rng.below(0x7f);
        s.r[2] = 0;
    }
    let string = i.is_string_instruction();
    if string {
        s.r[6] = DATA + 0x1000 + rng.below(64);
        s.r[7] = DATA + 0x1000 + rng.below(128);
        s.r[1] = rng.below(40);
        return Some(s);
    }
    let Some(op) = (0..i.op_count()).find(|&o| i.op_kind(o) == OpKind::Memory) else { return Some(s) };
    let bit_test = matches!(i.mnemonic(), Mnemonic::Bt | Mnemonic::Bts | Mnemonic::Btr | Mnemonic::Btc);
    if bit_test && op == 0 && i.op1_kind() == OpKind::Register {
        s.r[gpr(i.op1_register())?] = rng.below(512);
    }
    let disp = i.memory_displacement64();
    let (b, x) = (i.memory_base(), i.memory_index());
    if b == Register::RIP {
        return Some(s);
    }
    let scale = i.memory_index_scale() as u64;
    match (gpr(b), gpr(x)) {
        (Some(4), xi) => {
            if let Some(xi) = xi {
                s.r[xi] = rng.below(16);
            }
            let ea = STACK.wrapping_add(disp).wrapping_add(xi.map_or(0, |xi| s.r[xi] * scale));
            if ea < DATA + 64 || ea > CONDS - 64 || (ea..ea + 64).contains(&STACK) || (STACK..STACK + 8).contains(&ea) {
                return None;
            }
        }
        (Some(bi), Some(xi)) if bi == xi => s.r[bi] = target.wrapping_sub(disp) / (1 + scale),
        (Some(bi), Some(xi)) => {
            if !(bit_test && gpr(i.op1_register()) == Some(xi)) {
                s.r[xi] = rng.below(64);
            }
            s.r[bi] = target.wrapping_sub(disp).wrapping_sub(s.r[xi].wrapping_mul(scale));
        }
        (Some(bi), None) => s.r[bi] = target.wrapping_sub(disp),
        (None, Some(xi)) => s.r[xi] = target.wrapping_sub(disp) / scale,
        (None, None) => return None,
    }
    let at = gpr(b).map_or(0, |r| s.r[r]).wrapping_add(gpr(x).map_or(0, |r| s.r[r].wrapping_mul(scale))).wrapping_add(disp);
    if i.memory_size().size() >= 16 && at & 15 != 0 {
        return None; // (MOVAPS and the like)
    }
    if matches!(i.mnemonic(), Mnemonic::Div | Mnemonic::Idiv) && (gpr(b) == Some(0) || gpr(b) == Some(2) || gpr(x) == Some(0) || gpr(x) == Some(2)) {
        return None;
    }
    Some(s)
}

/// Fill the data area from a seed (a divisor there must not be zero).
fn fill(seed: u64, divide: bool) {
    let mut rng = Rng(seed ^ 0x5555);
    let data = unsafe { std::slice::from_raw_parts_mut(DATA as *mut u8, DATA_SIZE) };
    for c in data[0x0F00..0x1400].chunks_exact_mut(16) {
        c.copy_from_slice(&rng.vec());
    }
    for c in data[0xB000..0xD000].chunks_exact_mut(16) {
        c.copy_from_slice(&rng.vec());
    }
    if divide {
        data[0x0F00..0x1400].iter_mut().for_each(|b| *b |= 1);
        data[0xB000..0xD000].iter_mut().for_each(|b| *b |= 1);
    }
    data[0xFF00..0xFF10].fill(0);
}

fn snapshot() -> Vec<u8> {
    let d = unsafe { std::slice::from_raw_parts(DATA as *const u8, DATA_SIZE) };
    [&d[0x0F00..0x1400], &d[0xB000..0xD000], &d[0xFF00..0xFF10]].concat()
}

/// The size of the floating point numbers that an instruction makes (0: none).
fn float_size(i: &Instruction) -> usize {
    let m = format!("{:?}", i.mnemonic()).to_lowercase();
    if matches!(i.mnemonic(), Mnemonic::Movsd | Mnemonic::Movss) || m.starts_with("mov") || m.starts_with('p') {
        0
    } else if m.ends_with("ps") || m.ends_with("ss") {
        4
    } else if m.ends_with("pd") || m.ends_with("sd") {
        8
    } else {
        0
    }
}

/// Every NaN counts as the same one: which NaN an operation returns depends on the processor.
fn plain(v: &mut [u8], size: usize) {
    if size == 8 {
        for c in v.chunks_exact_mut(8) {
            if f64::from_le_bytes(c[..8].try_into().unwrap()).is_nan() {
                c.copy_from_slice(&f64::NAN.to_le_bytes());
            }
        }
    } else if size == 4 {
        for c in v.chunks_exact_mut(4) {
            if f32::from_le_bytes(c[..4].try_into().unwrap()).is_nan() {
                c.copy_from_slice(&f32::NAN.to_le_bytes());
            }
        }
    }
}

struct Outcome {
    s: State,
    mem: Vec<u8>,
}
impl Outcome {
    /// What can be compared: conditions that depend on undefined flags are left out.
    fn clean(mut self, i: &Instruction) -> Outcome {
        let size = float_size(i);
        self.s.xmm.iter_mut().for_each(|x| plain(x, size));
        let undefined = i.rflags_undefined();
        let conds = self.mem.len() - 16;
        use RflagsBits as F;
        const READS: [u32; 8] = [F::OF, F::CF, F::ZF, F::CF | F::ZF, F::SF, F::PF, F::SF | F::OF, F::SF | F::OF | F::ZF];
        for cc in 0..16 {
            if READS[cc / 2] & undefined != 0 {
                self.mem[conds + cc] = 0;
            }
        }
        self
    }
    fn hash(&self) -> u64 {
        let mut h = 0xcbf2_9ce4_8422_2325u64;
        let mut add = |b: u8| h = (h ^ b as u64).wrapping_mul(0x100_0000_01b3);
        self.s.r.iter().for_each(|r| r.to_le_bytes().iter().for_each(|&b| add(b)));
        self.s.xmm.iter().for_each(|x| x.iter().for_each(|&b| add(b)));
        self.mem.iter().for_each(|&b| add(b));
        h
    }
}

/// The translator, with its own small arena for each test.
struct Translated {
    table: CodeTable,
    arena: WxArena,
    cpu: Box<SeCpu>,
}
impl Translated {
    fn new() -> Self {
        let mut cpu: Box<SeCpu> = unsafe { Box::new(std::mem::zeroed()) };
        cpu.step_limit = u64::MAX;
        cpu.mxcsr = 0x1F80;
        cpu.call_limit = 1000;
        Self { table: CodeTable::new(), arena: WxArena::new(), cpu }
    }
    fn compile(&self, code: &[u8]) -> Result<SeNtFn64, String> {
        let pe = MappedPe {
            base: CODE, bytes: code.as_ptr(), size: code.len(), pdata: vec![(CODE, CODE + code.len() as u64)],
            eh_funcs: HashSet::new(), code_lo: CODE, code_hi: CODE + code.len() as u64, read_only: Vec::new(),
        };
        let d = decoder::decode_function(&pe, CODE, 0)?;
        let c = lower::compile_function(&d, 0, true, false)?;
        let mut bytes = c.bytes;
        lower::patch_relocs(&mut bytes, &c.relocs, &self.table)?;
        let p = self.arena.emit_live(&bytes)?;
        Ok(unsafe { std::mem::transmute::<*const u8, SeNtFn64>(p) })
    }
    fn run(&mut self, f: SeNtFn64, s: &State) -> Result<Outcome, i32> {
        let c = &mut *self.cpu;
        c.r = s.r;
        c.xmm = s.xmm;
        c.flags = s.flags;
        c.error = SE_OK;
        c.call_depth = 0;
        unsafe { (STACK as *mut u64).write(0x1234_5678) };
        let rc = f(c);
        if rc != SE_OK || c.rip != 0x1234_5678 {
            return Err(rc);
        }
        unsafe { (STACK as *mut u64).write(0) };
        Ok(Outcome { s: State { r: c.r, xmm: c.xmm, flags: 0 }, mem: snapshot() })
    }
}

fn map_test_area() {
    const MAP_FIXED_NOREPLACE: i32 = 0x10_0000; // (missing from libc for Android)
    let flags = libc::MAP_PRIVATE | libc::MAP_ANONYMOUS | MAP_FIXED_NOREPLACE;
    // The code is only run from here on x86-64.
    let prot = libc::PROT_READ | libc::PROT_WRITE | if cfg!(target_arch = "x86_64") { libc::PROT_EXEC } else { 0 };
    for (at, size, prot) in [(CODE, 0x1_0000, prot), (DATA, DATA_SIZE, libc::PROT_READ | libc::PROT_WRITE)] {
        let p = unsafe { libc::mmap(at as *mut _, size, prot, flags, -1, 0) };
        assert_eq!(p as u64, at, "the test area is not free");
    }
}

/// The runtime's SIGBUS handler, for the arena of the tests.
#[cfg(target_arch = "aarch64")]
mod misaligned {
    use super::*;
    use std::sync::atomic::{AtomicPtr, AtomicUsize, Ordering};

    static ARENA: AtomicPtr<WxArena> = AtomicPtr::new(std::ptr::null_mut());
    pub static COUNT: AtomicUsize = AtomicUsize::new(0);

    unsafe extern "C" fn on_sigbus(sig: i32, _: *mut libc::siginfo_t, uc: *mut libc::c_void) {
        let m = &mut (*(uc as *mut libc::ucontext_t)).uc_mcontext;
        match crate::misaligned(&*ARENA.load(Ordering::Relaxed), m.pc as usize, m.regs.as_mut_ptr() as *mut u64) {
            0 => { libc::signal(sig, libc::SIG_DFL); }
            1 => { m.pc += 4; COUNT.fetch_add(1, Ordering::Relaxed); }
            _ => {}
        }
    }

    pub fn handle(arena: &WxArena) {
        ARENA.store(arena as *const _ as *mut _, Ordering::Relaxed);
        unsafe {
            let mut sa: libc::sigaction = std::mem::zeroed();
            sa.sa_sigaction = on_sigbus as *const () as usize;
            sa.sa_flags = libc::SA_SIGINFO | libc::SA_RESTART;
            libc::sigaction(libc::SIGBUS, &sa, std::ptr::null_mut());
        }
    }
}

#[cfg(target_arch = "x86_64")]
mod native {
    use super::*;

    std::arch::global_asm!(
        ".globl difftest_run",
        "difftest_run:", // (rdi = State, rsi = code)
        "push rbx", "push rbp", "push r12", "push r13", "push r14", "push r15",
        "mov [rip + {state}], rdi", "mov [rip + {code}], rsi", "mov [rip + {host}], rsp",
        "movups xmm0, [rdi+128]", "movups xmm1, [rdi+144]", "movups xmm2, [rdi+160]", "movups xmm3, [rdi+176]",
        "movups xmm4, [rdi+192]", "movups xmm5, [rdi+208]", "movups xmm6, [rdi+224]", "movups xmm7, [rdi+240]",
        "movups xmm8, [rdi+256]", "movups xmm9, [rdi+272]", "movups xmm10, [rdi+288]", "movups xmm11, [rdi+304]",
        "movups xmm12, [rdi+320]", "movups xmm13, [rdi+336]", "movups xmm14, [rdi+352]", "movups xmm15, [rdi+368]",
        "lea rax, [rip + 2f]", "mov rcx, [rdi+32]", "mov [rcx], rax", // the return address, on the guest stack
        "push qword ptr [rdi+384]", "popfq",
        "mov rax, [rdi]", "mov rcx, [rdi+8]", "mov rdx, [rdi+16]", "mov rbx, [rdi+24]", "mov rbp, [rdi+40]",
        "mov rsi, [rdi+48]", "mov r8, [rdi+64]", "mov r9, [rdi+72]", "mov r10, [rdi+80]", "mov r11, [rdi+88]",
        "mov r12, [rdi+96]", "mov r13, [rdi+104]", "mov r14, [rdi+112]", "mov r15, [rdi+120]",
        "mov rsp, [rdi+32]", "mov rdi, [rdi+56]",
        "jmp [rip + {code}]",
        "2:",
        "mov [rip + {rsp}], rsp", "mov rsp, [rip + {host}]", "push rdi", "mov rdi, [rip + {state}]",
        "mov [rdi], rax", "mov [rdi+8], rcx", "mov [rdi+16], rdx", "mov [rdi+24], rbx", "mov [rdi+40], rbp",
        "mov [rdi+48], rsi", "mov [rdi+64], r8", "mov [rdi+72], r9", "mov [rdi+80], r10", "mov [rdi+88], r11",
        "mov [rdi+96], r12", "mov [rdi+104], r13", "mov [rdi+112], r14", "mov [rdi+120], r15",
        "pop rax", "mov [rdi+56], rax", "mov rax, [rip + {rsp}]", "mov [rdi+32], rax",
        "movups [rdi+128], xmm0", "movups [rdi+144], xmm1", "movups [rdi+160], xmm2", "movups [rdi+176], xmm3",
        "movups [rdi+192], xmm4", "movups [rdi+208], xmm5", "movups [rdi+224], xmm6", "movups [rdi+240], xmm7",
        "movups [rdi+256], xmm8", "movups [rdi+272], xmm9", "movups [rdi+288], xmm10", "movups [rdi+304], xmm11",
        "movups [rdi+320], xmm12", "movups [rdi+336], xmm13", "movups [rdi+352], xmm14", "movups [rdi+368], xmm15",
        "cld",
        "pop r15", "pop r14", "pop r13", "pop r12", "pop rbp", "pop rbx", "ret",
        state = sym STATE_PTR, code = sym CODE_PTR, host = sym HOST_RSP, rsp = sym GUEST_RSP,
    );
    static mut STATE_PTR: u64 = 0;
    static mut CODE_PTR: u64 = 0;
    static mut HOST_RSP: u64 = 0;
    static mut GUEST_RSP: u64 = 0;
    extern "C" {
        fn difftest_run(s: *mut State, code: u64);
    }

    pub fn run(s: &State) -> Outcome {
        let mut s = s.clone();
        unsafe {
            difftest_run(&mut s, CODE);
            (STACK as *mut u64).write(0);
        }
        s.flags = 0;
        Outcome { s, mem: snapshot() }
    }
}

/// Every distinct instruction form of the modules, with up to `examples` examples.
fn collect(examples: usize) -> BTreeMap<String, Vec<Case>> {
    let mut forms: HashMap<(Code, Vec<u8>), Vec<(Vec<u8>, String)>> = HashMap::new();
    for m in var("DIFF_PE").expect("DIFF_PE").split(',') {
        let (path, base) = m.rsplit_once('@').expect("file@base");
        let img = offline::load(path);
        let pe = unsafe { MappedPe::from_memory(offline::hex(base), img.as_ptr(), img.len()) };
        for &(lo, _) in &pe.pdata {
            let Ok(d) = decoder::decode_function(&pe, lo, 0) else { continue };
            for (&pc, i) in &d.instructions {
                if pc >> decoder::COPY_SHIFT != 0 || !testable(i) {
                    continue;
                }
                let e = forms.entry(key(i)).or_default();
                let bytes = pe.slice_from(pc, i.len()).unwrap().to_vec();
                if e.len() < examples && !e.iter().any(|(b, _)| *b == bytes) {
                    e.push((bytes, format!("{i}")));
                }
            }
        }
        println!("{path}: {} forms so far", forms.len());
    }
    let mut out: BTreeMap<String, Vec<Case>> = BTreeMap::new();
    for ((code, _), v) in forms {
        out.entry(format!("{code:?}")).or_default().extend(v.into_iter().map(|(bytes, text)| Case { text, bytes }));
    }
    out.values_mut().for_each(|v| v.sort_by(|a, b| a.bytes.cmp(&b.bytes)));
    out
}

fn target_for(i: &Instruction, rng: &mut Rng) -> u64 {
    let size = i.memory_size().size() as u64;
    let t = DATA + 0x1000 + rng.below(0x200);
    if size >= 16 || rng.below(2) == 0 { t & !15 } else if i.has_lock_prefix() || i.mnemonic() == Mnemonic::Xchg { t & !7 } else { t }
}

#[cfg(target_arch = "x86_64")]
#[test]
fn record() {
    if var("DIFF_PE").is_none() {
        return;
    }
    let num = |n: &str, d: usize| var(n).and_then(|v| v.parse().ok()).unwrap_or(d);
    let (states, examples, shown) = (num("DIFF_STATES", 24), num("DIFF_EXAMPLES", 3), num("DIFF_SHOW", 1));
    let only = var("DIFF_ONLY");
    let forms = collect(examples);
    map_test_area();
    let mut t = Translated::new();
    let mut out: Vec<u8> = Vec::new();
    let (mut cases, mut runs, mut bad_forms, mut not_translated, mut failed) = (0, 0, 0, BTreeMap::new(), 0);
    for (code, list) in &forms {
        if only.as_ref().is_some_and(|o| !code.contains(o.as_str())) {
            continue;
        }
        let (mut bad, mut printed) = (0, 0);
        for c in list {
            for split in [false, true] {
                cases += 1;
                let mut rng = Rng(c.bytes.iter().fold(split as u64, |a, &b| a.wrapping_mul(257).wrapping_add(b as u64)));
                let i0 = decode(&c.bytes, CODE);
                let target = target_for(&i0, &mut rng);
                let Some(prog) = program(&c.bytes, target, split) else { continue };
                let f = match t.compile(&prog) {
                    Ok(f) => f,
                    Err(e) => { *not_translated.entry(format!("{code}: {e}")).or_insert(0) += 1; continue }
                };
                unsafe { std::ptr::copy_nonoverlapping(prog.as_ptr(), CODE as *mut u8, prog.len()) };
                let i = decode(&prog, CODE);
                let divide = matches!(i.mnemonic(), Mnemonic::Div | Mnemonic::Idiv);
                for _ in 0..states {
                    let seed = rng.next();
                    let mut sr = Rng(seed);
                    let Some(mut s) = state(&i, &mut sr, target) else { continue };
                    if divide {
                        // (the divisor register, if it is one)
                        if let Some(d) = gpr(i.op0_register()).filter(|_| i.op0_kind() == OpKind::Register) {
                            if d == 0 || d == 2 { continue }
                            s.r[d] |= 0x0101_0101_0101_0101;
                        }
                    }
                    fill(seed, divide);
                    if var("DIFF_VERBOSE").is_some() {
                        println!("{code} {} split={split} {:x?}", c.text, s.r);
                    }
                    let want = native::run(&s).clean(&i);
                    fill(seed, divide);
                    runs += 1;
                    let got = match t.run(f, &s) {
                        Ok(o) => o.clean(&i),
                        Err(rc) => {
                            *not_translated.entry(format!("{code}: run error {rc}: {}", c.text)).or_insert(0) += 1;
                            break;
                        }
                    };
                    if want.hash() == got.hash() {
                        out.push(split as u8);
                        out.push(c.bytes.len() as u8);
                        out.extend(&c.bytes);
                        out.extend(target.to_le_bytes());
                        out.extend(seed.to_le_bytes());
                        out.extend(want.hash().to_le_bytes());
                        continue;
                    }
                    bad += 1;
                    failed += 1;
                    if printed < shown {
                        printed += 1;
                        report(&c.text, split, &s, &want, &got);
                    }
                }
            }
        }
        if bad > 0 {
            bad_forms += 1;
            println!("== {code}: {bad} states differ");
        }
    }
    println!("{} opcodes, {cases} programs, {runs} states: {bad_forms} opcodes with differences ({failed} states)", forms.len());
    for (k, n) in &not_translated {
        println!("not translated: {k} ({n})");
    }
    if let Some(p) = var("DIFF_OUT") {
        std::fs::write(&p, &out).unwrap();
        println!("{p}: {} bytes", out.len());
    }
}

fn report(text: &str, split: bool, s: &State, want: &Outcome, got: &Outcome) {
    const N: [&str; 16] = ["rax", "rcx", "rdx", "rbx", "rsp", "rbp", "rsi", "rdi", "r8", "r9", "r10", "r11", "r12", "r13", "r14", "r15"];
    const CC: [&str; 16] = ["o", "no", "b", "ae", "e", "ne", "be", "a", "s", "ns", "p", "np", "l", "ge", "le", "g"];
    println!("-- {text}{}", if split { "   (conditions in another block)" } else { "" });
    let i = text.to_lowercase();
    for k in 0..16 {
        if want.s.r[k] != got.s.r[k] {
            println!("   {}: real {:#x}, translated {:#x} (was {:#x})", N[k], want.s.r[k], got.s.r[k], s.r[k]);
        } else if i.contains(N[k]) || i.contains(&N[k][1..]) {
            println!("   {} was {:#x}", N[k], s.r[k]);
        }
        if want.s.xmm[k] != got.s.xmm[k] {
            println!("   xmm{k}: real {:02x?}\n         got {:02x?}\n         was {:02x?}", want.s.xmm[k], got.s.xmm[k], s.xmm[k]);
        } else if i.contains(&format!("xmm{k}")) {
            println!("   xmm{k} was {:02x?}", s.xmm[k]);
        }
    }
    let n = want.mem.len() - 16;
    for cc in 0..16 {
        if want.mem[n + cc] != got.mem[n + cc] {
            println!("   condition {}: real {}, translated {}", CC[cc], want.mem[n + cc], got.mem[n + cc]);
        }
    }
    let first = (0..n).filter(|&k| want.mem[k] != got.mem[k]).take(16).collect::<Vec<_>>();
    if !first.is_empty() {
        println!("   memory differs at {:?}", first);
    }
    println!("   flags were {:#x}", s.flags);
}

/// The old floating point instructions: two numbers are loaded, something is done and both are stored. Windows
/// programs run with a precision of 53 bits, so the results are those of ordinary doubles.
#[cfg(target_arch = "x86_64")]
#[test]
fn x87() {
    const AT: u64 = DATA + 0x1000;
    // FLDCW [rsi+32], FLD qword [rsi], FLD qword [rsi+8] / FSTP qword [rsi+16], FSTP qword [rsi+24], XOR eax,eax, RET
    const BEFORE: &[u8] = &[0xD9, 0x6E, 0x20, 0xDD, 0x06, 0xDD, 0x46, 0x08];
    const AFTER: &[u8] = &[0xDD, 0x5E, 0x10, 0xDD, 0x5E, 0x18, 0x31, 0xC0, 0xC3];
    let tests: &[(&str, &[u8])] = &[
        ("nothing", &[]),
        ("fprem until C2 is 0", &[0xD9, 0xF8, 0xDF, 0xE0, 0xF6, 0xC4, 0x04, 0x75, 0xF7]),
        ("fchs", &[0xD9, 0xE0]),
        ("fabs", &[0xD9, 0xE1]),
        ("fsqrt", &[0xD9, 0xFA]),
        ("frndint", &[0xD9, 0xFC]),
        ("fxch", &[0xD9, 0xC9]),
        ("fld st(1), fstp st(0)", &[0xD9, 0xC1, 0xDD, 0xD8]),
        ("fld st(1), fstp st(1)", &[0xD9, 0xC1, 0xDD, 0xD9]),
        ("fldz, fstp st(2)", &[0xD9, 0xEE, 0xDD, 0xDA]),
        ("fld1, faddp st(1)", &[0xD9, 0xE8, 0xDE, 0xC1]),
        ("fld1, fmulp st(2)", &[0xD9, 0xE8, 0xDE, 0xCA]),
        ("fadd st, st(1)", &[0xD8, 0xC1]),
        ("fmul st, st(1)", &[0xD8, 0xC9]),
        ("fadd qword", &[0xDC, 0x06]),
        ("fsub qword", &[0xDC, 0x26]),
        ("fmul qword", &[0xDC, 0x0E]),
        ("fdiv qword", &[0xDC, 0x36]),
        ("fild qword, fstp st(2)", &[0xDF, 0x2E, 0xDD, 0xDA]),
    ];
    map_test_area();
    let code = unsafe { std::slice::from_raw_parts_mut(CODE as *mut u8, 0x100) };
    let mut rng = Rng(0x0087_0087_0087);
    let mut failed = 0;
    for (name, middle) in tests {
        let bytes = [BEFORE, middle, AFTER].concat();
        code[..bytes.len()].copy_from_slice(&bytes);
        let mut t = Translated::new();
        let f = t.compile(&bytes).unwrap();
        let mut bad = 0;
        for k in 0..20_000 {
            let mut s: State = unsafe { std::mem::zeroed() };
            (s.r[4], s.r[6], s.flags) = (STACK, AT, 0x202);
            let (a, b) = if k % 4 == 0 { (rng.f64(), rng.f64()) } else {
                // (numbers like those of a program: a huge quotient or a small one)
                (rng.int() as i64 as f64 / 64.0, (rng.below(1 << 20) as f64 - 5e5) / 256.0)
            };
            let set = || unsafe { (AT as *mut [u64; 5]).write([b.to_bits(), a.to_bits(), 0, 0, 0x027F]) };
            let get = || unsafe { (AT as *const [f64; 4]).read() };
            set();
            native::run(&s);
            let want = get();
            set();
            t.run(f, &s).unwrap_or_else(|rc| panic!("{name}: stopped with {rc}"));
            let got = get();
            // (a tiny result is rounded once in a register of 80 bits and again in memory)
            let same = |x: f64, y: f64| x.to_bits() == y.to_bits() || x.is_nan() && y.is_nan() || x.abs() < 1e-300 && (x - y).abs() < 1e-320;
            if !(same(want[2], got[2]) && same(want[3], got[3])) {
                if bad < 3 { println!("{name}: {a:e} {b:e}: {:e} {:e}, translated {:e} {:e}", want[2], want[3], got[2], got[3]); }
                bad += 1;
            }
        }
        println!("{name}: {bad} differences");
        failed += bad;
    }
    assert_eq!(failed, 0);
}

/// Runs a file made by `record` through the translator of this processor.
#[test]
fn replay() {
    let Some(p) = var("DIFF_IN") else { return };
    let d = std::fs::read(p).expect("DIFF_IN");
    map_test_area();
    let mut t = Translated::new();
    #[cfg(target_arch = "aarch64")]
    misaligned::handle(&t.arena);
    let mut k = 0;
    let (mut runs, mut bad): (usize, BTreeMap<String, (usize, String)>) = (0, BTreeMap::new());
    let mut last: Option<(Vec<u8>, SeNtFn64, Instruction)> = None;
    while k < d.len() {
        let (split, n) = (d[k] != 0, d[k + 1] as usize);
        let bytes = &d[k + 2..k + 2 + n];
        let q = k + 2 + n;
        let u = |o: usize| u64::from_le_bytes(d[o..o + 8].try_into().unwrap());
        let (target, seed, hash) = (u(q), u(q + 8), u(q + 16));
        k = q + 24;
        let prog = program(bytes, target, split).unwrap();
        if last.as_ref().map_or(true, |l| l.0 != prog) {
            let f = t.compile(&prog).expect("translation");
            let i = decode(&prog, CODE);
            last = Some((prog, f, i));
        }
        let (_, f, i) = last.as_ref().unwrap();
        let mut s = state(i, &mut Rng(seed), target).unwrap();
        let divide = matches!(i.mnemonic(), Mnemonic::Div | Mnemonic::Idiv);
        if divide && i.op0_kind() == OpKind::Register {
            s.r[gpr(i.op0_register()).unwrap()] |= 0x0101_0101_0101_0101;
        }
        fill(seed, divide);
        runs += 1;
        let r = t.run(*f, &s);
        let ok = matches!(&r, Ok(_)) && r.map(|o| o.clean(i).hash()).unwrap_or(0) == hash;
        if !ok {
            let e = bad.entry(format!("{:?}", i.code())).or_insert((0, format!("{i} split={split} seed={seed:#x}")));
            e.0 += 1;
        }
    }
    println!("{runs} states, {} opcodes with differences", bad.len());
    #[cfg(target_arch = "aarch64")]
    println!("order {:?}, {} misaligned accesses", lower::host_order(), misaligned::COUNT.load(std::sync::atomic::Ordering::Relaxed));
    for (c, (n, text)) in &bad {
        println!("{c}: {n} states, e.g. {text}");
    }
    assert!(bad.is_empty());
}
