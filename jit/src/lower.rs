#![allow(deprecated)]
//! `iced-x86` -> Cranelift IR compiler for x86-64 guest functions.
//! Compiles to native host machine code (x86-64 on HOST Linux, ARM64 on Android).

use crate::cpu::*;
use crate::decoder::{guest_pc, DecodedFunction, COPY_SHIFT};
use crate::memory::*;
use cranelift_codegen::binemit::Reloc;
use cranelift_codegen::ir::condcodes::{FloatCC, IntCC};
use cranelift_codegen::ir::types;
use cranelift_codegen::ir::{
    AbiParam, AliasRegion, AliasRegionData, AtomicRmwOp, MemFlagsData, Block, ExternalName, GlobalValue, GlobalValueData, InstBuilder, MachMemFlags, MaybeRelSourceLoc,
    Signature, SourceLoc, UserExternalName, UserFuncName, Value,
};
use cranelift_codegen::isa::CallConv;
use cranelift_codegen::settings::{self, Configurable};
use cranelift_codegen::{Context, RelocTarget};
use cranelift_frontend::{FunctionBuilder, FunctionBuilderContext, Variable};
use iced_x86::{
    FlowControl, Formatter, Instruction, InstructionInfoFactory, IntelFormatter, Mnemonic, OpAccess,
    OpKind, Register, RflagsBits,
};
use std::collections::HashMap;
use std::sync::OnceLock;

const ALL_ARITH_FLAGS: u32 =
    RflagsBits::CF | RflagsBits::PF | RflagsBits::AF | RflagsBits::ZF | RflagsBits::SF | RflagsBits::OF;

/// Per-function GPR and flag touch-set so leaf and small functions only load/flush
/// the exact registers they actually touch instead of all 16 GPRs + 7 RFLAGS bits.
#[derive(Copy, Clone, Debug)]
pub(crate) struct FunctionUsage {
    used_gprs: u16,
    written_gprs: u16,
    uses_flags: bool,
    writes_flags: bool,
    writes_df: bool,
}

fn is_live_flag_gated_mnemonic(m: Mnemonic) -> bool {
    matches!(
        m,
        Mnemonic::Add
            | Mnemonic::Sub
            | Mnemonic::Cmp
            | Mnemonic::Test
            | Mnemonic::And
            | Mnemonic::Or
            | Mnemonic::Xor
            | Mnemonic::Inc
            | Mnemonic::Dec
            | Mnemonic::Neg
            | Mnemonic::Shl
            | Mnemonic::Sal
            | Mnemonic::Shr
            | Mnemonic::Sar
            | Mnemonic::Bt
            | Mnemonic::Bts
            | Mnemonic::Btr
            | Mnemonic::Btc
            | Mnemonic::Bsf
            | Mnemonic::Tzcnt
            | Mnemonic::Bsr
            | Mnemonic::Lzcnt
            | Mnemonic::Comiss
            | Mnemonic::Ucomiss
            | Mnemonic::Comisd
            | Mnemonic::Ucomisd
    )
}

/// GPRs an instruction uses and writes (bit n = register n), the implicit ones included.
fn insn_gprs(factory: &mut InstructionInfoFactory, ins: &Instruction) -> (u16, u16) {
    let mut used_gprs = 0u16;
    let mut written_gprs = 0u16;
    let info = factory.info(ins);
    for ur in info.used_registers() {
        if let Some((idx, _, _)) = gpr_info(ur.register()) {
            let bit = 1u16 << idx;
            used_gprs |= bit;
            match ur.access() {
                OpAccess::Write
                | OpAccess::CondWrite
                | OpAccess::ReadWrite
                | OpAccess::ReadCondWrite => {
                    written_gprs |= bit;
                }
                _ => {}
            }
        }
    }
    if let Some((idx, _, _)) = gpr_info(ins.memory_base()) {
        used_gprs |= 1u16 << idx;
    }
    if let Some((idx, _, _)) = gpr_info(ins.memory_index()) {
        used_gprs |= 1u16 << idx;
    }
    for op in 0..ins.op_count() {
        if ins.op_kind(op) == OpKind::Register {
            if let Some((idx, _, _)) = gpr_info(ins.op_register(op)) {
                let bit = 1u16 << idx;
                used_gprs |= bit;
                if op == 0 || matches!(ins.mnemonic(), Mnemonic::Xchg | Mnemonic::Xadd) {
                    written_gprs |= bit;
                }
            }
        }
    }
    let m = ins.mnemonic();
    match m {
        Mnemonic::Push | Mnemonic::Pop | Mnemonic::Pushfq | Mnemonic::Popfq | Mnemonic::Ret => {
            used_gprs |= 1 << 4;
            written_gprs |= 1 << 4;
        }
        Mnemonic::Leave => {
            used_gprs |= (1 << 4) | (1 << 5);
            written_gprs |= (1 << 4) | (1 << 5);
        }
        Mnemonic::Rdtsc | Mnemonic::Rdtscp => {
            used_gprs |= (1 << 0) | (1 << 2);
            written_gprs |= (1 << 0) | (1 << 2);
        }
        Mnemonic::Cbw | Mnemonic::Cwde | Mnemonic::Cdqe | Mnemonic::Lahf => {
            used_gprs |= 1 << 0;
            written_gprs |= 1 << 0;
        }
        Mnemonic::Cdq | Mnemonic::Cqo => {
            used_gprs |= (1 << 0) | (1 << 2);
            written_gprs |= 1 << 2;
        }
        Mnemonic::Xlatb => {
            used_gprs |= (1 << 0) | (1 << 3);
            written_gprs |= 1 << 0;
        }
        Mnemonic::Sahf => {
            used_gprs |= 1 << 0;
        }
        Mnemonic::Jrcxz | Mnemonic::Jecxz => {
            used_gprs |= 1 << 1;
        }
        Mnemonic::Loop | Mnemonic::Loope | Mnemonic::Loopne => {
            used_gprs |= 1 << 1;
            written_gprs |= 1 << 1;
        }
        _ => {}
    }
    (used_gprs, written_gprs)
}

/// GPRs whose value in `SeCpu` may be stale before each instruction. A call stores the stale ones and
/// the callee (or the reload behind it) leaves all of them up to date, so the rest of the function only
/// has to store what it changes: registers that are merely passed through cost nothing.
fn compute_dirty(decoded: &DecodedFunction) -> HashMap<u64, u16> {
    let mut factory = InstructionInfoFactory::new();
    let starts: Vec<u64> = decoded.block_starts.iter().copied()
        .filter(|s| decoded.instructions.contains_key(s))
        .collect();
    struct Blk { insns: Vec<(u64, u16, bool)>, succ: Vec<u64> }
    let mut blks: HashMap<u64, Blk> = HashMap::with_capacity(starts.len());
    for &start in &starts {
        let mut insns = Vec::new();
        let mut succ = Vec::new();
        let mut pc = start;
        while let Some(ins) = decoded.instructions.get(&pc) {
            if pc != start && decoded.block_starts.contains(&pc) {
                succ.push(pc);
                break;
            }
            let copy = decoded.copies.get(&pc);
            let call = copy.is_none() && matches!(ins.flow_control(), FlowControl::Call | FlowControl::IndirectCall);
            insns.push((pc, insn_gprs(&mut factory, ins).1, call));
            if let Some(&c) = copy {
                succ.push(c);
                break;
            }
            match ins.flow_control() {
                FlowControl::UnconditionalBranch => {
                    succ.push(ins.near_branch_target());
                    break;
                }
                FlowControl::ConditionalBranch => {
                    succ.push(ins.near_branch_target());
                    succ.push(ins.next_ip());
                    break;
                }
                FlowControl::IndirectBranch => {
                    if let Some(t) = decoded.tables.get(&pc) {
                        succ.extend_from_slice(t);
                    }
                    break;
                }
                FlowControl::Return => {
                    succ.extend(decoded.copy_rets.get(&pc));
                    break;
                }
                _ => {}
            }
            pc = ins.next_ip();
        }
        blks.insert(start, Blk { insns, succ });
    }
    let mut din: HashMap<u64, u16> = starts.iter().map(|&s| (s, 0u16)).collect();
    let mut work: Vec<u64> = starts.iter().rev().copied().collect();
    while let Some(s) = work.pop() {
        let Some(b) = blks.get(&s) else { continue };
        let mut d = din[&s];
        for &(_, w, call) in &b.insns {
            d = if call { 0 } else { d | w };
        }
        for t in &b.succ {
            if let Some(x) = din.get_mut(t) {
                if *x | d != *x {
                    *x |= d;
                    work.push(*t);
                }
            }
        }
    }
    let mut out = HashMap::with_capacity(decoded.instructions.len());
    for (s, b) in &blks {
        let mut d = din[s];
        for &(pc, w, call) in &b.insns {
            // Two blocks can share an instruction (code reached in the middle of another instruction
            // meets the normal stream again), and it is translated once for each: keep what both need.
            *out.entry(pc).or_insert(0) |= d | w;
            d = if call { 0 } else { d | w };
        }
    }
    out
}

fn compute_function_usage(
    decoded: &DecodedFunction,
    live_flags: &HashMap<u64, u32>,
) -> FunctionUsage {
    let mut factory = InstructionInfoFactory::new();
    let mut used_gprs = 0u16;
    let mut written_gprs = 0u16;
    let mut uses_flags = false;
    let mut writes_flags = false;
    let mut writes_df = false;

    for (&pc, ins) in &decoded.instructions {
        let m = ins.mnemonic();
        let (u, w) = insn_gprs(&mut factory, ins);
        used_gprs |= u;
        written_gprs |= w;

        // Flag usage tracking
        let live = live_flags.get(&pc).copied().unwrap_or(ALL_ARITH_FLAGS);
        if ins.rflags_read() != 0
            || matches!(
                m,
                Mnemonic::Pushfq
                    | Mnemonic::Lahf
                    | Mnemonic::Loope
                    | Mnemonic::Loopne
                    | Mnemonic::Fcmovb
                    | Mnemonic::Fcmovnb
                    | Mnemonic::Fcmove
                    | Mnemonic::Fcmovne
                    | Mnemonic::Fcmovbe
                    | Mnemonic::Fcmovnbe
                    | Mnemonic::Fcmovu
                    | Mnemonic::Fcmovnu
            )
        {
            uses_flags = true;
        }
        if matches!(m, Mnemonic::Popfq | Mnemonic::Cld | Mnemonic::Std) {
            uses_flags = true;
            writes_flags = true;
            writes_df = true;
        }
        let rmod = ins.rflags_written() | ins.rflags_cleared() | ins.rflags_set() | ins.rflags_undefined();
        if (rmod & ALL_ARITH_FLAGS) != 0 {
            if is_live_flag_gated_mnemonic(m) || (m == Mnemonic::Imul && ins.op_count() != 1) {
                if live != 0 {
                    uses_flags = true;
                    writes_flags = true;
                }
            } else {
                uses_flags = true;
                writes_flags = true;
            }
        }
        if ins.has_lock_prefix() || matches!(m, Mnemonic::Cmpxchg | Mnemonic::Xadd | Mnemonic::Cmpxchg16b) {
            // (the flags are also in use when the instruction goes through a helper)
            uses_flags = true;
            writes_flags = true;
        }
    }

    FunctionUsage {
        used_gprs,
        written_gprs,
        uses_flags,
        writes_flags,
        writes_df,
    }
}

/// How compiled code keeps the order in which x86-64 threads see each other's loads and stores. Unity passes
/// work between threads with plain loads and stores and relies on it.
#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Order {
    /// The host keeps it (x86-64), or nobody wants it (`W64_JIT_ORDER=0`, only to measure what it costs).
    Plain,
    /// LDAPUR and STLUR (ARMv8.4). They take any address within 16 aligned bytes; `misaligned` does the rest.
    Rcpc,
    /// LDAR and STLR on aligned addresses, barriers on the others.
    Checked,
}

/// The order of code compiled for this device.
#[cfg(target_arch = "aarch64")]
pub(crate) fn host_order() -> Order {
    static ORDER: OnceLock<Order> = OnceLock::new();
    *ORDER.get_or_init(|| {
        const HWCAP_USCAT: libc::c_ulong = 1 << 25;
        const HWCAP_ILRCPC: libc::c_ulong = 1 << 26;
        let has = unsafe { libc::getauxval(libc::AT_HWCAP) };
        match std::env::var("W64_JIT_ORDER").ok().as_deref() {
            Some("0") => Order::Plain,
            Some("2") => Order::Checked,
            _ if has & HWCAP_USCAT != 0 && has & HWCAP_ILRCPC != 0 => Order::Rcpc,
            _ => Order::Checked,
        }
    })
}

fn order_for(isa: &dyn cranelift_codegen::isa::TargetIsa) -> Order {
    if !matches!(isa.triple().architecture, target_lexicon::Architecture::Aarch64(_)) {
        return Order::Plain;
    }
    #[cfg(target_arch = "aarch64")]
    return host_order();
    #[cfg(not(target_arch = "aarch64"))]
    return Order::Rcpc; // (tests)
}

/// Is RBP only ever set from RSP, or restored from the stack?
fn is_rbp_frame(decoded: &DecodedFunction) -> bool {
    let mut frame = false;
    let mut info = InstructionInfoFactory::new();
    for ins in decoded.instructions.values() {
        let writes = info.info(ins).used_registers().iter().any(|u| {
            u.register().full_register() == Register::RBP
                && !matches!(u.access(), OpAccess::Read | OpAccess::CondRead | OpAccess::None | OpAccess::NoMemAccess)
        });
        if !writes {
            continue;
        }
        match ins.mnemonic() {
            Mnemonic::Pop | Mnemonic::Leave => {}
            Mnemonic::Lea if ins.memory_base() == Register::RSP && ins.memory_index() == Register::None => frame = true,
            Mnemonic::Mov if ins.op1_kind() == OpKind::Register && ins.op1_register() == Register::RSP => frame = true,
            Mnemonic::Mov if ins.op1_kind() == OpKind::Memory && ins.memory_base() == Register::RSP => {}
            // (epilogues that restore through a copy of RSP: mov rbp, [r11+x])
            Mnemonic::Mov if ins.op1_kind() == OpKind::Memory && ins.memory_base() == Register::R11 => {}
            _ => return false,
        }
    }
    frame
}

/// The LDAPUR or STLUR that does the same as a plain scalar load or store (`None`: another instruction, or
/// one on the host stack). Err if the address does not fit.
fn ordered_form(w: u32) -> Option<Result<u32, ()>> {
    if w >> 5 & 31 == 31 {
        return None;
    }
    let (size, registers) = (w & 0xC000_0000, w & 0x3FF);
    if w & 0x3F00_0000 == 0x3900_0000 {
        // [Xn, #scaled]
        let offset = (w >> 10 & 0xFFF) << (w >> 30);
        return Some(if offset < 256 { Ok(size | 0x1900_0000 | w & 0x00C0_0000 | offset << 12 | registers) } else { Err(()) });
    }
    if w & 0x3F20_0C00 == 0x3800_0000 {
        // [Xn, #signed]
        return Some(Ok(size | 0x1900_0000 | w & 0x00DF_F000 | registers));
    }
    // [Xn, Xm]
    (w & 0x3F20_0C00 == 0x3820_0800).then_some(Err(()))
}

/// Cranelift exchanges with a loop (LDAXR, STLXR, CBNZ) even where the processor has SWPAL. The loop is no
/// barrier: the loads that follow can run before its store is seen, and then two threads take the same entry of
/// a work-stealing queue, which loses the next one (a game waits for ever on "Loading"). SWPAL is one, like XCHG.
fn exchange_form(code: [u32; 3]) -> Option<[u32; 3]> {
    const NOP: u32 = 0xD503_201F;
    let [load, store, again] = code;
    let (size, base) = (load & 0xC000_0000, load & 0x3E0);
    let (old, new, status) = (load & 31, store & 31, store >> 16 & 31);
    (load == size | 0x085F_FC00 | base | old
        && store == size | 0x0800_FC00 | status << 16 | base | new
        && again & 0x7FFF_FFFF == 0x35FF_FFC0 | status)
        .then_some([size | 0x38E0_8000 | new << 16 | base | old, NOP, NOP])
}

/// What to do with a LDAPUR or STLUR whose address crosses 16 bytes.
#[cfg(any(target_arch = "aarch64", test))]
pub(crate) struct Misaligned {
    /// The plain instruction that does the same without the order.
    pub plain: u32,
    pub store: bool,
    pub bytes: usize,
    /// Sign-extend to 64 (Some(true)) or 32 bits.
    pub signed: Option<bool>,
    pub offset: i64,
    pub base: usize,
    pub reg: usize,
}

#[cfg(any(target_arch = "aarch64", test))]
pub(crate) fn decode_ordered(w: u32) -> Option<Misaligned> {
    if w & 0x3F20_0C00 != 0x1900_0000 {
        return None;
    }
    let opc = w >> 22 & 3;
    Some(Misaligned {
        plain: w & 0xC0DF_F3FF | 0x3800_0000,
        store: opc == 0,
        bytes: 1 << (w >> 30),
        signed: match opc { 2 => Some(true), 3 => Some(false), _ => None },
        offset: ((w << 11) as i32 >> 23) as i64,
        base: (w >> 5 & 31) as usize,
        reg: (w & 31) as usize,
    })
}

/// The `LOCK` instructions (and CMPXCHG, XADD) that become one atomic host instruction, flags included.
fn is_inline_atomic(m: Mnemonic) -> bool {
    matches!(
        m,
        Mnemonic::Add | Mnemonic::Sub | Mnemonic::And | Mnemonic::Or | Mnemonic::Xor | Mnemonic::Inc | Mnemonic::Dec
            | Mnemonic::Bts | Mnemonic::Btr | Mnemonic::Btc | Mnemonic::Xadd | Mnemonic::Cmpxchg
    )
}

/// Does the host have single-instruction atomics? (always on x86-64; ARMv8.1 LSE on ARM64)
fn has_atomics(isa: &dyn cranelift_codegen::isa::TargetIsa) -> bool {
    match isa.triple().architecture {
        target_lexicon::Architecture::X86_64 => true,
        target_lexicon::Architecture::Aarch64(_) => {
            isa.isa_flags().iter().any(|f| f.name == "has_lse" && f.as_bool() == Some(true))
        }
        _ => false,
    }
}

/// ARMv8.1 atomics (LSE) on this device.
#[cfg(target_arch = "aarch64")]
pub(crate) fn host_has_lse() -> bool {
    const HWCAP_ATOMICS: libc::c_ulong = 1 << 8;
    unsafe { libc::getauxval(libc::AT_HWCAP) & HWCAP_ATOMICS != 0 }
}

/// Exact CFG backwards liveness pass for arithmetic RFLAGS (`CF|PF|AF|ZF|SF|OF`).
/// In cold-prefix verification mode (`identity_mem == false`), every CALL, RET, TAIL,
/// helper-flushing op, indirect jump, and `stop_pc` forces `ALL_ARITH_FLAGS` live so the
/// cold-prefix snapshot remains 100% bit-exact.
/// In NT mode (`identity_mem == true`), Win64 ABI marks arithmetic flags volatile across
/// `CALL` and `RET`, eliminating dead flag computations in function epilogues (`add rsp, N; ret`)
/// and before calls (`sub rsp, N; call`) while keeping `TAIL`/indirect/barriers conservative.
fn compute_live_flags(
    decoded: &DecodedFunction,
    stop_pc: u64,
    identity_mem: bool,
    inline_atomics: bool,
) -> HashMap<u64, u32> {
    let mut starts: Vec<u64> = decoded.block_starts.iter().copied()
        .filter(|s| decoded.instructions.contains_key(s))
        .collect();
    starts.sort_unstable();

    // Arithmetic flags mean nothing to a callee, nor to the target of a jump that leaves the function.
    let is_call = |ins: &Instruction| -> bool {
        match ins.flow_control() {
            FlowControl::Call | FlowControl::IndirectCall | FlowControl::IndirectBranch => true,
            FlowControl::UnconditionalBranch => {
                !decoded.instructions.contains_key(&ins.near_branch_target())
            }
            _ => false,
        }
    };

    let is_barrier = |pc: u64, ins: &Instruction| -> bool {
        if stop_pc != 0 && pc == stop_pc {
            return true;
        }
        if ins.has_lock_prefix() && !(inline_atomics && is_inline_atomic(ins.mnemonic())) {
            return true;
        }
        if ins.has_rep_prefix() || ins.has_repe_prefix() || ins.has_repne_prefix() {
            return true;
        }
        match ins.flow_control() {
            FlowControl::Call | FlowControl::IndirectCall => return !identity_mem,
            FlowControl::Return => return !identity_mem,
            FlowControl::IndirectBranch => return !identity_mem,
            FlowControl::Exception | FlowControl::Interrupt | FlowControl::XbeginXabortXend => return true,
            _ => {}
        }
        matches!(
            ins.mnemonic(),
            Mnemonic::Pushfq | Mnemonic::Pushfd | Mnemonic::Lahf | Mnemonic::Cpuid
            | Mnemonic::Rdtsc | Mnemonic::Rdtscp | Mnemonic::Syscall | Mnemonic::Sysenter
            | Mnemonic::Ud2 | Mnemonic::Int3 | Mnemonic::Int
            | Mnemonic::Fcmovb | Mnemonic::Fcmovnb | Mnemonic::Fcmove | Mnemonic::Fcmovne
            | Mnemonic::Fcmovbe | Mnemonic::Fcmovnbe | Mnemonic::Fcmovu | Mnemonic::Fcmovnu
        )
    };

    // Collect instruction PCs & successors per basic block.
    struct BlkInfo {
        pcs: Vec<u64>,
        succ: [Option<u64>; 2],
        exits_conservatively: bool,
        gen: u32,
        kill: u32,
    }

    let mut blk_map: HashMap<u64, usize> = HashMap::with_capacity(starts.len());
    for (idx, &s) in starts.iter().enumerate() {
        blk_map.insert(s, idx);
    }

    let mut blks: Vec<BlkInfo> = Vec::with_capacity(starts.len());
    for &start in &starts {
        let mut pcs = Vec::new();
        let mut pc = start;
        let mut succ = [None, None];
        let mut exits_conservatively = true;
        while let Some(ins) = decoded.instructions.get(&pc) {
            if pc != start && blk_map.contains_key(&pc) {
                succ[0] = Some(pc);
                exits_conservatively = false;
                break;
            }
            pcs.push(pc);
            match ins.flow_control() {
                FlowControl::UnconditionalBranch => {
                    let t = ins.near_branch_target();
                    if blk_map.contains_key(&t) {
                        succ[0] = Some(t);
                        exits_conservatively = false;
                    }
                    break;
                }
                FlowControl::ConditionalBranch => {
                    let t = ins.near_branch_target();
                    let f = ins.next_ip();
                    if blk_map.contains_key(&t) && blk_map.contains_key(&f) {
                        succ[0] = Some(t);
                        succ[1] = Some(f);
                        exits_conservatively = false;
                    }
                    break;
                }
                FlowControl::Return => {
                    exits_conservatively = !identity_mem;
                    break;
                }
                FlowControl::Interrupt if ins.mnemonic() == Mnemonic::Int3 => {
                    pc = ins.next_ip();
                }
                FlowControl::IndirectBranch | FlowControl::Exception
                | FlowControl::Interrupt | FlowControl::XbeginXabortXend => {
                    exits_conservatively = true;
                    break;
                }
                _ => {
                    pc = ins.next_ip();
                }
            }
        }
        // Compute block-level gen/kill walking backwards.
        let mut gen = 0u32;
        let mut kill = 0u32;
        for &ipc in pcs.iter().rev() {
            let ins = &decoded.instructions[&ipc];
            if is_barrier(ipc, ins) {
                gen = ALL_ARITH_FLAGS;
                kill = 0;
            } else if identity_mem && is_call(ins) {
                // Win64 ABI: arithmetic flags are caller-clobbered across CALL.
                gen = 0;
                kill = ALL_ARITH_FLAGS;
            } else {
                let k = (ins.rflags_written() | ins.rflags_cleared() | ins.rflags_set() | ins.rflags_undefined())
                    & ALL_ARITH_FLAGS;
                let r = ins.rflags_read() & ALL_ARITH_FLAGS;
                gen = (gen & !k) | r;
                kill = (kill | k) & !r;
            }
        }
        blks.push(BlkInfo { pcs, succ, exits_conservatively, gen, kill });
    }

    // Fixpoint dataflow iteration (converges in 2-4 passes for typical functions).
    let mut live_in = vec![0u32; blks.len()];
    let mut live_out = vec![0u32; blks.len()];
    for _ in 0..32 {
        let mut changed = false;
        for i in (0..blks.len()).rev() {
            let mut out = if blks[i].exits_conservatively { ALL_ARITH_FLAGS } else { 0 };
            for s_pc in blks[i].succ.into_iter().flatten() {
                if let Some(&si) = blk_map.get(&s_pc) {
                    out |= live_in[si];
                } else {
                    out = ALL_ARITH_FLAGS;
                }
            }
            let new_in = blks[i].gen | (out & !blks[i].kill);
            if out != live_out[i] || new_in != live_in[i] {
                live_out[i] = out;
                live_in[i] = new_in;
                changed = true;
            }
        }
        if !changed {
            break;
        }
    }

    // Per-instruction live-after mask.
    let mut result = HashMap::with_capacity(decoded.instructions.len());
    for (i, blk) in blks.iter().enumerate() {
        let mut live = live_out[i];
        for &ipc in blk.pcs.iter().rev() {
            let ins = &decoded.instructions[&ipc];
            *result.entry(ipc).or_insert(0) |= live; // (an instruction can be in two blocks, see compute_dirty)
            if is_barrier(ipc, ins) {
                live = ALL_ARITH_FLAGS;
            } else if identity_mem && is_call(ins) {
                live = 0;
            } else {
                let k = (ins.rflags_written() | ins.rflags_cleared() | ins.rflags_set() | ins.rflags_undefined())
                    & ALL_ARITH_FLAGS;
                let r = ins.rflags_read() & ALL_ARITH_FLAGS;
                live = (live & !k) | r;
            }
        }
    }
    result
}

/// Relocatable compiled native machine code for a single guest function.
/// Every external helper call is recorded as an exact 8-byte `Reloc::Abs8` slot
/// so cached bytes on disk can be reloaded across ASLR restarts in O(relocs).
#[derive(Clone, Debug)]
pub struct CompiledCode {
    pub bytes: Vec<u8>,
    /// (offset, what): a helper id, or from `LINK_MIN - LINK_BASE` up the link cell of a guest function.
    pub relocs: Vec<(u32, u32)>,
}

/// Guest functions that are called through a link cell; `address - LINK_BASE` fits in a relocation and
/// cannot be mistaken for a helper id.
pub const LINK_BASE: u64 = 0x1_0000_0000;
pub const LINK_MIN: u64 = 0x1_4000_0000;
pub const LINK_MAX: u64 = 0x2_0000_0000;

/// Patch all 8-byte helper slots in `bytes` with current-process helper addresses.
pub fn patch_relocs(bytes: &mut [u8], relocs: &[(u32, u32)], table: &crate::arena::CodeTable) -> Result<(), String> {
    for &(off, id) in relocs {
        let addr = if id as u64 + LINK_BASE >= LINK_MIN {
            table.cell(id as u64 + LINK_BASE)
        } else {
            helper_address(id as u16).ok_or_else(|| format!("unknown helper id {id}"))?
        };
        let pos = off as usize;
        if pos + 8 > bytes.len() {
            return Err(format!("reloc offset {pos} out of range (len={})", bytes.len()));
        }
        bytes[pos..pos + 8].copy_from_slice(&addr.to_le_bytes());
    }
    Ok(())
}

#[no_mangle]
pub unsafe extern "C" fn se_jit_unsupported(c: *mut SeCpu, pc: u64, mnemonic_id: u32) -> i32 {
    eprintln!(
        "se64_jit_unsupported_stop pc=0x{pc:x} mnemonic_id={mnemonic_id} rsp=0x{:x}",
        (*c).r[4]
    );
    (*c).rip = pc;
    (*c).error = SE_TARGET;
    SE_TARGET
}

#[no_mangle]
pub unsafe extern "C" fn se_jit_idiv(c: *mut SeCpu, divisor: u64, size: u32, signed: u32) -> i32 {
    if divisor == 0 {
        (*c).error = SE_TRAP;
        return SE_TRAP;
    }
    let cpu = &mut *c;
    match (size, signed != 0) {
        (4, false) => {
            let num = ((cpu.r[2] & 0xffff_ffff) << 32) | (cpu.r[0] & 0xffff_ffff);
            let den = divisor & 0xffff_ffff;
            if den == 0 { cpu.error = SE_TRAP; return SE_TRAP; }
            let q = num / den;
            let r = num % den;
            if q > u32::MAX as u64 { cpu.error = SE_TRAP; return SE_TRAP; }
            cpu.r[0] = q;
            cpu.r[2] = r;
        }
        (4, true) => {
            let num = ((((cpu.r[2] & 0xffff_ffff) << 32) | (cpu.r[0] & 0xffff_ffff)) as i64) as i128;
            let den = (divisor as u32 as i32) as i128;
            if den == 0 { cpu.error = SE_TRAP; return SE_TRAP; }
            let q = num / den;
            let r = num % den;
            if q < i32::MIN as i128 || q > i32::MAX as i128 { cpu.error = SE_TRAP; return SE_TRAP; }
            cpu.r[0] = (q as i32 as u32) as u64;
            cpu.r[2] = (r as i32 as u32) as u64;
        }
        (8, false) => {
            let num = ((cpu.r[2] as u128) << 64) | (cpu.r[0] as u128);
            let den = divisor as u128;
            if den == 0 { cpu.error = SE_TRAP; return SE_TRAP; }
            let q = num / den;
            let r = num % den;
            if q > u64::MAX as u128 { cpu.error = SE_TRAP; return SE_TRAP; }
            cpu.r[0] = q as u64;
            cpu.r[2] = r as u64;
        }
        (8, true) => {
            let num = (((cpu.r[2] as u128) << 64) | (cpu.r[0] as u128)) as i128;
            let den = (divisor as i64) as i128;
            if den == 0 { cpu.error = SE_TRAP; return SE_TRAP; }
            let q = num / den;
            let r = num % den;
            if q < i64::MIN as i128 || q > i64::MAX as i128 { cpu.error = SE_TRAP; return SE_TRAP; }
            cpu.r[0] = q as u64;
            cpu.r[2] = r as u64;
        }
        _ => {
            cpu.error = SE_TARGET;
            return SE_TARGET;
        }
    }
    SE_OK
}

#[no_mangle]
pub unsafe extern "C" fn se_jit_mul128(c: *mut SeCpu, rhs: u64, size: u32, signed: u32) -> u32 {
    let cpu = &mut *c;
    match (size, signed != 0) {
        (4, false) => {
            let p = (cpu.r[0] & 0xffff_ffff) * (rhs & 0xffff_ffff);
            cpu.r[0] = p & 0xffff_ffff;
            cpu.r[2] = p >> 32;
            u32::from(cpu.r[2] != 0)
        }
        (4, true) => {
            let p = ((cpu.r[0] as u32 as i32) as i64) * ((rhs as u32 as i32) as i64);
            cpu.r[0] = (p as u32) as u64;
            cpu.r[2] = ((p >> 32) as u32) as u64;
            u32::from(p != (p as i32 as i64))
        }
        (8, false) => {
            let p = (cpu.r[0] as u128) * (rhs as u128);
            cpu.r[0] = p as u64;
            cpu.r[2] = (p >> 64) as u64;
            u32::from(cpu.r[2] != 0)
        }
        (8, true) => {
            let p = ((cpu.r[0] as i64) as i128) * ((rhs as i64) as i128);
            cpu.r[0] = p as u64;
            cpu.r[2] = (p >> 64) as u64;
            u32::from(p != (p as i64 as i128))
        }
        _ => 0,
    }
}

/// Build a Cranelift `TargetIsa` for `aarch64-linux-android` (used for on-host ARM64 cross-verification).
pub fn aarch64_android_isa() -> &'static dyn cranelift_codegen::isa::TargetIsa {
    static ISA: OnceLock<std::sync::Arc<dyn cranelift_codegen::isa::TargetIsa>> = OnceLock::new();
    ISA.get_or_init(|| {
        let mut fb = settings::builder();
        fb.set("opt_level", "speed").unwrap();
        fb.set("is_pic", "false").unwrap();
        let triple: target_lexicon::Triple = "aarch64-linux-android".parse().unwrap();
        let mut isa_builder = cranelift_codegen::isa::lookup(triple).expect("aarch64 isa missing");
        isa_builder.enable("has_lse").unwrap();
        let flags = settings::Flags::new(fb);
        isa_builder.finish(flags).expect("failed to build aarch64 TargetIsa")
    })
    .as_ref()
}

fn host_isa() -> &'static dyn cranelift_codegen::isa::TargetIsa {
    static ISA: OnceLock<std::sync::Arc<dyn cranelift_codegen::isa::TargetIsa>> = OnceLock::new();
    ISA.get_or_init(|| {
        let mut fb = settings::builder();
        fb.set("opt_level", "speed").unwrap();
        // `is_pic = false` keeps internal branches PC-relative while emitting exact
        // `Reloc::Abs8` 8-byte helper slots for colocated=false symbols (ASLR-safe disk cache).
        fb.set("is_pic", "false").unwrap();
        #[allow(unused_mut)]
        let mut isa_builder = cranelift_codegen::isa::lookup(target_lexicon::Triple::host())
            .expect("unsupported host arch");
        #[cfg(target_arch = "x86_64")]
        {
            let _ = isa_builder.enable("has_sse41");
            let _ = isa_builder.enable("has_popcnt");
        }
        #[cfg(target_arch = "aarch64")]
        if host_has_lse() {
            isa_builder.enable("has_lse").unwrap();
        }
        let flags = settings::Flags::new(fb);
        isa_builder
            .finish(flags)
            .expect("failed to build host TargetIsa")
    })
    .as_ref()
}

/// Marks the loads and stores that `ordered_form` changes after the compilation.
fn ordered_mark() -> SourceLoc {
    SourceLoc::new(1)
}

/// Where an XCHG with memory is in the compiled code, for `exchange_form`. Cranelift keeps the distance from
/// the first mark of the function, and -1 means no mark: 2 would erase the 1 of the loads that come after it.
fn exchange_mark() -> SourceLoc {
    SourceLoc::new(3)
}

fn int_type(size: u32) -> types::Type {
    match size {
        1 => types::I8,
        2 => types::I16,
        4 => types::I32,
        8 => types::I64,
        _ => panic!("no integer of {size} bytes"),
    }
}

#[inline]
pub(crate) fn mf_trusted() -> MachMemFlags {
    MachMemFlags::trusted()
}

/// Unaligned non-trapping flags for 128-bit XMM loads/stores in `SeCpu.xmm` (offset 152 is 8-byte aligned).
#[inline]
pub(crate) fn mf_xmm() -> MachMemFlags {
    MachMemFlags::new().with_notrap()
}

/// Map an iced-x86 GPR to `(reg_index 0..16, width_bytes 1|2|4|8, is_high_byte)`.
fn gpr_info(reg: Register) -> Option<(usize, u32, bool)> {
    use Register::*;
    Some(match reg {
        RAX => (0, 8, false), EAX => (0, 4, false), AX => (0, 2, false), AL => (0, 1, false), AH => (0, 1, true),
        RCX => (1, 8, false), ECX => (1, 4, false), CX => (1, 2, false), CL => (1, 1, false), CH => (1, 1, true),
        RDX => (2, 8, false), EDX => (2, 4, false), DX => (2, 2, false), DL => (2, 1, false), DH => (2, 1, true),
        RBX => (3, 8, false), EBX => (3, 4, false), BX => (3, 2, false), BL => (3, 1, false), BH => (3, 1, true),
        RSP => (4, 8, false), ESP => (4, 4, false), SP => (4, 2, false), SPL => (4, 1, false),
        RBP => (5, 8, false), EBP => (5, 4, false), BP => (5, 2, false), BPL => (5, 1, false),
        RSI => (6, 8, false), ESI => (6, 4, false), SI => (6, 2, false), SIL => (6, 1, false),
        RDI => (7, 8, false), EDI => (7, 4, false), DI => (7, 2, false), DIL => (7, 1, false),
        R8 => (8, 8, false), R8D => (8, 4, false), R8W => (8, 2, false), R8L => (8, 1, false),
        R9 => (9, 8, false), R9D => (9, 4, false), R9W => (9, 2, false), R9L => (9, 1, false),
        R10 => (10, 8, false), R10D => (10, 4, false), R10W => (10, 2, false), R10L => (10, 1, false),
        R11 => (11, 8, false), R11D => (11, 4, false), R11W => (11, 2, false), R11L => (11, 1, false),
        R12 => (12, 8, false), R12D => (12, 4, false), R12W => (12, 2, false), R12L => (12, 1, false),
        R13 => (13, 8, false), R13D => (13, 4, false), R13W => (13, 2, false), R13L => (13, 1, false),
        R14 => (14, 8, false), R14D => (14, 4, false), R14W => (14, 2, false), R14L => (14, 1, false),
        R15 => (15, 8, false), R15D => (15, 4, false), R15W => (15, 2, false), R15L => (15, 1, false),
        _ => return Option::None,
    })
}

pub(crate) fn xmm_index(reg: Register) -> Option<usize> {
    use Register::*;
    Some(match reg {
        XMM0 => 0, XMM1 => 1, XMM2 => 2, XMM3 => 3,
        XMM4 => 4, XMM5 => 5, XMM6 => 6, XMM7 => 7,
        XMM8 => 8, XMM9 => 9, XMM10 => 10, XMM11 => 11,
        XMM12 => 12, XMM13 => 13, XMM14 => 14, XMM15 => 15,
        _ => return Option::None,
    })
}

/// Where the arithmetic flags come from, known while the instruction that set them is in the same block:
/// conditions are then one comparison instead of a combination of flags.
#[derive(Copy, Clone)]
enum FlagSource {
    /// `a - b`; `carry`: CF comes from it too.
    Sub { a: Value, b: Value, width: u32, carry: bool },
    /// A result with CF = OF = 0.
    Logic { res: Value, width: u32 },
    /// `ucomiss` and the like.
    Float { a: Value, b: Value },
}

pub(crate) struct Lowerer<'a, 'b> {
    pub(crate) b: &'a mut FunctionBuilder<'b>,
    pub(crate) cpu: Value,
    pub(crate) regs: [Variable; 16],
    pub(crate) cf: Variable,
    pub(crate) zf: Variable,
    pub(crate) sf: Variable,
    pub(crate) of: Variable,
    pub(crate) pf: Variable,
    pub(crate) af: Variable,
    pub(crate) df: Variable,
    pub(crate) blocks: HashMap<u64, Block>,
    pub(crate) identity_mem: bool,
    /// `LOCK` instructions are translated to one host instruction (`has_atomics`).
    inline_atomics: bool,
    order: Order,
    /// Keep each access to shared memory as it is in the x86 code (`Pass::exact`), and how many there are.
    exact: bool,
    marked: u32,
    /// RBP only holds an address of the stack of the function.
    rbp_frame: bool,
    /// The parts of the module that nobody writes.
    read_only: &'a [(u64, u64)],
    pub(crate) cur_live_flags: u32,
    flag_source: Option<FlagSource>,
    /// The lowering of the current instruction set `flag_source`.
    flag_source_set: bool,
    /// Backward jumps taken by this call of the function (`emit_poll_backedge`).
    loops: Option<Variable>,
    pub(crate) usage: FunctionUsage,
    pub(crate) helper_gvs: [Option<GlobalValue>; HELPER_COUNT],
    /// Link cells (`arena::LinkCell`) of the functions this one calls directly.
    pub(crate) cell_gvs: HashMap<u64, GlobalValue>,
    pub(crate) regions: Regions,
    /// GPRs to store at a flush: those that may differ from their copy in `SeCpu` (see `compute_dirty`).
    pub(crate) cur_dirty: u16,
    /// GPRs the lowering of the current instruction wrote, to check `insn_gprs` against.
    pub(crate) seen_writes: u16,
    /// The function runs under an exception frame, which must be gone before a tail call.
    pub(crate) has_eh: bool,
    // Cached Cranelift SigRefs for helper calls
    pub(crate) sig_load_u64: cranelift_codegen::ir::SigRef,
    pub(crate) sig_store_u64: cranelift_codegen::ir::SigRef,
    pub(crate) sig_load_xmm: cranelift_codegen::ir::SigRef,
    pub(crate) sig_store_xmm: cranelift_codegen::ir::SigRef,
    pub(crate) sig_call_guest: cranelift_codegen::ir::SigRef,
    pub(crate) sig_tail_guest: cranelift_codegen::ir::SigRef,
    pub(crate) sig_cpu_i32: cranelift_codegen::ir::SigRef,
    pub(crate) sig_poll: cranelift_codegen::ir::SigRef,
    pub(crate) sig_cmpxchg: cranelift_codegen::ir::SigRef,
    pub(crate) sig_xadd: cranelift_codegen::ir::SigRef,
    pub(crate) sig_idiv: cranelift_codegen::ir::SigRef,
    pub(crate) sig_mul128: cranelift_codegen::ir::SigRef,
    pub(crate) sig_rep: cranelift_codegen::ir::SigRef,
    pub(crate) sig_x87: cranelift_codegen::ir::SigRef,
    pub(crate) sig_x87_4: cranelift_codegen::ir::SigRef,
    pub(crate) sig_unsupported: cranelift_codegen::ir::SigRef,
    pub(crate) sig_resolve: cranelift_codegen::ir::SigRef,
    pub(crate) sig_finish: cranelift_codegen::ir::SigRef,
}

/// Disjoint memory for Cranelift's alias analysis: each register slot of `SeCpu`, and guest memory.
/// With them a value stored to an XMM slot reaches the next instruction without going through memory.
pub(crate) struct Regions {
    gpr: [AliasRegion; 16],
    xmm: [AliasRegion; 16],
    guest: AliasRegion,
}

impl Regions {
    fn new(func: &mut cranelift_codegen::ir::Function) -> Self {
        let mut add = |id: u32, d: &'static str| {
            func.dfg.alias_regions.insert(AliasRegionData { user_id: id, description: d.into() })
        };
        Self {
            gpr: core::array::from_fn(|i| add(1 + i as u32, "gpr")),
            xmm: core::array::from_fn(|i| add(32 + i as u32, "xmm")),
            guest: add(64, "guest memory"),
        }
    }
}

/// Entries and offset of the per-thread cache of indirect call targets (`SeCpu::icache`).
pub(crate) const ICACHE_OFFSET: i32 = 528;
pub(crate) const ICACHE_MASK: i64 = 255;
const CALL_DEPTH_OFFSET: i32 = 456;
/// Direct tail calls nest on the host stack up to this depth; beyond it they return to the caller's loop.
const TAIL_DEPTH_MAX: i64 = 2048;

impl<'a, 'b> Lowerer<'a, 'b> {
    /// Memory flags of a `SeCpu` field by its offset.
    fn mf_cpu(&self, off: i32) -> MemFlagsData {
        let region = match off {
            0..=127 => Some(self.regions.gpr[(off / 8) as usize]),
            152..=407 => Some(self.regions.xmm[((off - 152) / 16) as usize]),
            _ => None,
        };
        let mf = if region.is_some() { mf_xmm() } else { mf_trusted() };
        MemFlagsData::from(mf).with_alias_region(region)
    }

    /// Memory flags of a guest memory access.
    pub(crate) fn mf_guest(&self) -> MemFlagsData {
        MemFlagsData::from(MachMemFlags::new().with_notrap()).with_alias_region(Some(self.regions.guest))
    }

    /// For the memory that other threads may use (see `exact`).
    fn mf_shared(&self) -> MemFlagsData {
        self.mf_guest().with_volatile(self.exact)
    }

    /// Load from / store to the `SeCpu` structure.
    pub(crate) fn cld(&mut self, ty: types::Type, off: i32) -> Value {
        let mf = self.mf_cpu(off);
        self.b.ins().load(ty, mf, self.cpu, off)
    }

    pub(crate) fn cst(&mut self, v: Value, off: i32) {
        let mf = self.mf_cpu(off);
        self.b.ins().store(mf, v, self.cpu, off);
    }

    /// Address of the link cell of a guest function.
    fn cell_ptr(&mut self, target: u64) -> Value {
        let gv = if let Some(&g) = self.cell_gvs.get(&target) {
            g
        } else {
            let uref = self.b.func.declare_imported_user_function(UserExternalName::new(1, (target - LINK_BASE) as u32));
            let g = self.b.func.create_global_value(GlobalValueData::Symbol {
                name: ExternalName::user(uref),
                offset: 0i64.into(),
                colocated: false,
                tls: false,
            });
            self.cell_gvs.insert(target, g);
            g
        };
        self.b.ins().symbol_value(types::I64, gv)
    }

    pub(crate) fn helper_ptr(&mut self, id: HelperId) -> Value {
        let idx = id as usize;
        let gv = if let Some(existing) = self.helper_gvs[idx] {
            existing
        } else {
            let uref = self.b.func.declare_imported_user_function(UserExternalName::new(0, id as u32));
            let gv = self.b.func.create_global_value(GlobalValueData::Symbol {
                name: ExternalName::user(uref),
                offset: 0i64.into(),
                colocated: false,
                tls: false,
            });
            self.helper_gvs[idx] = Some(gv);
            gv
        };
        self.b.ins().symbol_value(types::I64, gv)
    }

    #[inline]
    pub(crate) fn and_imm(&mut self, v: Value, mask: u64) -> Value {
        let m = self.b.ins().iconst(types::I64, mask as i64);
        self.b.ins().band(v, m)
    }

    pub(crate) fn load_state_from_cpu(&mut self) {
        self.load_state_from_cpu_ex(self.usage.uses_flags);
    }

    pub(crate) fn load_state_from_cpu_ex(&mut self, load_flags: bool) {
        let used = self.usage.used_gprs;
        for i in 0..16 {
            if (used & (1u16 << i)) != 0 {
                let v = self.cld(types::I64, (i * 8) as i32);
                self.b.def_var(self.regs[i], v);
            }
        }
        if load_flags && self.usage.uses_flags {
            let fl = self.cld(types::I64, 136);
            let extract = |b: &mut FunctionBuilder, fl: Value, mask: u64| -> Value {
                let masked = b.ins().band_imm(fl, mask as i64);
                b.ins().icmp_imm(IntCC::NotEqual, masked, 0)
            };
            let v_cf = extract(self.b, fl, FLAG_CF);
            let v_zf = extract(self.b, fl, FLAG_ZF);
            let v_sf = extract(self.b, fl, FLAG_SF);
            let v_of = extract(self.b, fl, FLAG_OF);
            let v_pf = extract(self.b, fl, FLAG_PF);
            let v_af = extract(self.b, fl, FLAG_AF);
            let v_df = extract(self.b, fl, FLAG_DF);
            self.b.def_var(self.cf, v_cf);
            self.b.def_var(self.zf, v_zf);
            self.b.def_var(self.sf, v_sf);
            self.b.def_var(self.of, v_of);
            self.b.def_var(self.pf, v_pf);
            self.b.def_var(self.af, v_af);
            self.b.def_var(self.df, v_df);
        }
    }

    pub(crate) fn flush_state_to_cpu(&mut self) {
        self.flush_state_to_cpu_ex(self.usage.writes_flags);
    }

    fn flush_gprs(&mut self, mask: u16) {
        let mask = mask & self.usage.written_gprs;
        for i in 0..16 {
            if (mask & (1u16 << i)) != 0 {
                let v = self.b.use_var(self.regs[i]);
                self.cst(v, (i * 8) as i32);
            }
        }
    }

    pub(crate) fn flush_state_for_call_or_ret(&mut self) {
        let flush_flags = self.usage.writes_flags && (!self.identity_mem || self.usage.writes_df);
        self.flush_state_to_cpu_ex(flush_flags);
    }

    pub(crate) fn flush_state_to_cpu_ex(&mut self, flush_flags: bool) {
        self.flush_gprs(self.cur_dirty);
        if flush_flags {
            self.flush_flags();
        }
    }

    fn flush_flags(&mut self) {
        {
            let mut fl = self.b.ins().iconst(types::I64, 2); // reserved bit 1 always set
            let flags_bits = [
                (self.cf, 0i64),
                (self.pf, 2i64),
                (self.af, 4i64),
                (self.zf, 6i64),
                (self.sf, 7i64),
                (self.df, 10i64),
                (self.of, 11i64),
            ];
            for (var, shift) in flags_bits {
                let bit = self.b.use_var(var);
                let ext = self.b.ins().uextend(types::I64, bit);
                let shifted = if shift == 0 { ext } else { self.b.ins().ishl_imm(ext, shift) };
                fl = self.b.ins().bor(fl, shifted);
            }
            self.cst(fl, 136);
            let def = self.b.ins().iconst(types::I64, FLAG_ARITH as i64);
            self.cst(def, 144);
        }
    }

    pub(crate) fn read_gpr(&mut self, reg: Register) -> Value {
        let Some((idx, width, hi)) = gpr_info(reg) else {
            let seg_val: Option<i64> = match reg {
                Register::CS => Some(0x33),
                Register::DS | Register::ES | Register::SS | Register::GS => Some(0x2B),
                Register::FS => Some(0x53),
                _ => None,
            };
            if let Some(sv) = seg_val {
                return self.b.ins().iconst(types::I64, sv);
            }
            panic!("read_gpr called on non-GPR register {reg:?}");
        };
        assert!(
            (self.usage.used_gprs & (1u16 << idx)) != 0,
            "GPR r{idx} read without being in FunctionUsage.used_gprs"
        );
        let full = self.b.use_var(self.regs[idx]);
        if hi {
            let sh = self.b.ins().ushr_imm(full, 8);
            self.b.ins().band_imm(sh, 0xff)
        } else {
            match width {
                8 => full,
                4 => self.zero_extend32(full),
                2 => self.b.ins().band_imm(full, 0xffff),
                1 => self.b.ins().band_imm(full, 0xff),
                _ => unreachable!(),
            }
        }
    }

    pub(crate) fn write_gpr(&mut self, reg: Register, val: Value) {
        let Some((idx, width, hi)) = gpr_info(reg) else {
            if matches!(reg, Register::CS | Register::DS | Register::ES | Register::FS | Register::GS | Register::SS) {
                return;
            }
            panic!("write_gpr called on non-GPR register {reg:?}");
        };
        assert!(
            (self.usage.used_gprs & (1u16 << idx)) != 0
                && (self.usage.written_gprs & (1u16 << idx)) != 0,
            "GPR r{idx} written without being in FunctionUsage.written_gprs"
        );
        let new_full = if hi {
            let old = self.b.use_var(self.regs[idx]);
            let cleared = self.b.ins().band_imm(old, !0xff00i64);
            let lo8 = self.b.ins().band_imm(val, 0xff);
            let sh = self.b.ins().ishl_imm(lo8, 8);
            self.b.ins().bor(cleared, sh)
        } else {
            match width {
                8 => val,
                // x86-64 rule: 32-bit writes zero-extend to 64 bits!
                4 => self.zero_extend32(val),
                2 => {
                    let old = self.b.use_var(self.regs[idx]);
                    let cleared = self.b.ins().band_imm(old, !0xffffi64);
                    let lo = self.b.ins().band_imm(val, 0xffff);
                    self.b.ins().bor(cleared, lo)
                }
                1 => {
                    let old = self.b.use_var(self.regs[idx]);
                    let cleared = self.b.ins().band_imm(old, !0xffi64);
                    let lo = self.b.ins().band_imm(val, 0xff);
                    self.b.ins().bor(cleared, lo)
                }
                _ => unreachable!(),
            }
        };
        self.seen_writes |= 1 << idx;
        self.b.def_var(self.regs[idx], new_full);
    }

    pub(crate) fn effective_addr(&mut self, ins: &Instruction) -> Value {
        let mut acc: Option<Value> = None;
        let base = ins.memory_base();
        if base == Register::RIP {
            let copy = ins.ip() - guest_pc(ins.ip());
            acc = Some(self.b.ins().iconst(types::I64, (ins.memory_displacement64() - copy) as i64));
        } else if base != Register::None {
            let bv = self.read_gpr(base);
            acc = Some(bv);
            let idx = ins.memory_index();
            if idx != Register::None {
                let mut iv = self.read_gpr(idx);
                let scale = ins.memory_index_scale();
                if scale > 1 {
                    let sh = scale.trailing_zeros() as i64;
                    iv = self.b.ins().ishl_imm(iv, sh);
                }
                acc = Some(self.b.ins().iadd(acc.unwrap(), iv));
            }
            let disp = ins.memory_displacement64() as i64;
            if disp != 0 {
                acc = Some(self.b.ins().iadd_imm(acc.unwrap(), disp));
            }
        } else {
            let idx = ins.memory_index();
            if idx != Register::None {
                let mut iv = self.read_gpr(idx);
                let scale = ins.memory_index_scale();
                if scale > 1 {
                    let sh = scale.trailing_zeros() as i64;
                    iv = self.b.ins().ishl_imm(iv, sh);
                }
                acc = Some(iv);
            }
            let disp = ins.memory_displacement64() as i64;
            acc = Some(match acc {
                Some(v) if disp != 0 => self.b.ins().iadd_imm(v, disp),
                Some(v) => v,
                None => self.b.ins().iconst(types::I64, disp),
            });
        }
        let mut addr = acc.unwrap();
        if ins.segment_prefix() == Register::GS {
            let gs = self.cld(types::I64, 464);
            addr = self.b.ins().iadd(addr, gs);
        }
        addr
    }

    /// Can another thread care about when this access happens? Not on the stack, in the TEB or in constants.
    fn is_shared(&self, ins: &Instruction) -> bool {
        if matches!(ins.segment_prefix(), Register::GS | Register::FS) {
            return false;
        }
        match ins.memory_base() {
            Register::RSP => false,
            Register::RBP => !self.rbp_frame,
            Register::RIP => {
                let va = guest_pc(ins.memory_displacement64());
                !self.read_only.iter().any(|&(lo, hi)| va >= lo && va < hi)
            }
            _ => true,
        }
    }

    /// `v` as a value that is nothing else to Cranelift: it has to be in a register, and two loads from it
    /// are not the same load.
    fn opaque(&mut self, v: Value) -> Value {
        let pair = self.b.ins().iconcat(v, v);
        self.b.ins().isplit(pair).0
    }

    /// The address of a shared access as register + small offset, for `ordered_form`.
    fn shared_addr(&mut self, ins: &Instruction) -> (Value, i32) {
        let disp = ins.memory_displacement64() as i64;
        let base = ins.memory_base();
        if ins.memory_index() == Register::None && (-256..256).contains(&disp) && base.is_gpr64() {
            let v = self.read_gpr(base);
            return (self.opaque(v), disp as i32);
        }
        let v = self.effective_addr(ins);
        (self.opaque(v), 0)
    }

    pub(crate) fn mem_load(&mut self, addr: Value, size: u32) -> Value {
        if self.identity_mem {
            return self.plain_load(addr, 0, size);
        }
        let fn_addr = self.helper_ptr(HelperId::LoadU64);
        let sz = self.b.ins().iconst(types::I32, size as i64);
        let call = self.b.ins().call_indirect(self.sig_load_u64, fn_addr, &[self.cpu, addr, sz]);
        self.b.inst_results(call)[0]
    }

    fn plain_load(&mut self, addr: Value, offset: i32, size: u32) -> Value {
        let mf = self.mf_guest();
        let v = self.b.ins().load(int_type(size), mf, addr, offset);
        if size == 8 { v } else { self.b.ins().uextend(types::I64, v) }
    }

    fn plain_store(&mut self, addr: Value, offset: i32, val: Value, size: u32) {
        let v = if size == 8 { val } else { self.b.ins().ireduce(int_type(size), val) };
        let mf = self.mf_guest();
        self.b.ins().store(mf, v, addr, offset);
    }

    /// The memory operand of an integer instruction.
    pub(crate) fn load_operand(&mut self, ins: &Instruction, size: u32) -> Value {
        if !self.identity_mem || !self.is_shared(ins) {
            let a = self.effective_addr(ins);
            return self.mem_load(a, size);
        }
        let (addr, offset) = self.shared_addr(ins);
        match self.order {
            Order::Plain | Order::Rcpc => {
                // One instruction that extends by itself: a separate extension takes the load into itself and
                // the mark is lost.
                let mf = self.mf_shared();
                self.marked += 1;
                self.b.set_srcloc(ordered_mark());
                let v = match size {
                    1 => self.b.ins().uload8(types::I64, mf, addr, offset),
                    2 => self.b.ins().uload16(types::I64, mf, addr, offset),
                    4 => self.b.ins().uload32(mf, addr, offset),
                    _ => self.b.ins().load(types::I64, mf, addr, offset),
                };
                self.b.set_srcloc(SourceLoc::default());
                v
            }
            Order::Checked => {
                let addr = self.b.ins().iadd_imm(addr, offset as i64);
                let aligned = self.is_aligned(addr, size);
                let (fast, slow, done) = (self.b.create_block(), self.b.create_block(), self.b.create_block());
                self.b.append_block_param(done, int_type(size));
                self.b.ins().brif(aligned, fast, &[], slow, &[]);
                self.b.seal_block(fast);
                self.b.seal_block(slow);
                self.b.switch_to_block(fast);
                let v = self.b.ins().atomic_load(int_type(size), MachMemFlags::new(), addr);
                self.b.ins().jump(done, &[v.into()]);
                self.b.switch_to_block(slow);
                let v = self.b.ins().load(int_type(size), MachMemFlags::new(), addr, 0);
                self.b.ins().fence();
                self.b.ins().jump(done, &[v.into()]);
                self.b.seal_block(done);
                self.b.switch_to_block(done);
                let v = self.b.block_params(done)[0];
                if size == 8 { v } else { self.b.ins().uextend(types::I64, v) }
            }
        }
    }

    fn is_aligned(&mut self, addr: Value, size: u32) -> Value {
        let low = self.and_imm(addr, (size - 1) as u64);
        self.b.ins().icmp_imm(IntCC::Equal, low, 0)
    }

    pub(crate) fn mem_store(&mut self, addr: Value, val: Value, size: u32) {
        if self.identity_mem {
            return self.plain_store(addr, 0, val, size);
        }
        let fn_addr = self.helper_ptr(HelperId::StoreU64);
        let sz = self.b.ins().iconst(types::I32, size as i64);
        self.b.ins().call_indirect(self.sig_store_u64, fn_addr, &[self.cpu, addr, val, sz]);
    }

    pub(crate) fn store_operand(&mut self, ins: &Instruction, val: Value, size: u32) {
        if !self.identity_mem || !self.is_shared(ins) {
            let a = self.effective_addr(ins);
            return self.mem_store(a, val, size);
        }
        let (addr, offset) = self.shared_addr(ins);
        match self.order {
            Order::Plain | Order::Rcpc => {
                let v = if size == 8 { val } else { self.b.ins().ireduce(int_type(size), val) };
                let mf = self.mf_shared();
                self.marked += 1;
                self.b.set_srcloc(ordered_mark());
                self.b.ins().store(mf, v, addr, offset);
                self.b.set_srcloc(SourceLoc::default());
            }
            Order::Checked => {
                let addr = self.b.ins().iadd_imm(addr, offset as i64);
                let v = if size == 8 { val } else { self.b.ins().ireduce(int_type(size), val) };
                let aligned = self.is_aligned(addr, size);
                let (fast, slow, done) = (self.b.create_block(), self.b.create_block(), self.b.create_block());
                self.b.ins().brif(aligned, fast, &[], slow, &[]);
                self.b.seal_block(fast);
                self.b.seal_block(slow);
                self.b.switch_to_block(fast);
                self.b.ins().atomic_store(MachMemFlags::new(), v, addr);
                self.b.ins().jump(done, &[]);
                self.b.switch_to_block(slow);
                self.b.ins().fence();
                self.b.ins().store(MachMemFlags::new(), v, addr, 0);
                self.b.ins().jump(done, &[]);
                self.b.seal_block(done);
                self.b.switch_to_block(done);
            }
        }
    }

    pub(crate) fn op_size(&self, ins: &Instruction, op: u32) -> u32 {
        match ins.op_kind(op) {
            OpKind::Register => {
                let r = ins.op_register(op);
                if let Some((_, w, _)) = gpr_info(r) {
                    w
                } else if matches!(r, Register::CS | Register::DS | Register::ES | Register::FS | Register::GS | Register::SS) {
                    2
                } else if matches!(r, Register::MM0 | Register::MM1 | Register::MM2 | Register::MM3 | Register::MM4 | Register::MM5 | Register::MM6 | Register::MM7) {
                    8
                } else {
                    16
                }
            }
            OpKind::Memory => ins.memory_size().size() as u32,
            OpKind::Immediate8 | OpKind::Immediate8to16 | OpKind::Immediate8to32 | OpKind::Immediate8to64 => 8,
            OpKind::Immediate16 => 2,
            OpKind::Immediate32 | OpKind::Immediate32to64 => 4,
            OpKind::Immediate64 => 8,
            _ => 8,
        }
    }

    pub(crate) fn read_op(&mut self, ins: &Instruction, op: u32, width: u32) -> Value {
        match ins.op_kind(op) {
            OpKind::Register => self.read_gpr(ins.op_register(op)),
            OpKind::Memory => self.load_operand(ins, width),
            OpKind::Immediate8 => self.b.ins().iconst(types::I64, ins.immediate8() as i64),
            OpKind::Immediate16 => self.b.ins().iconst(types::I64, ins.immediate16() as i64),
            OpKind::Immediate32 => self.b.ins().iconst(types::I64, ins.immediate32() as i64),
            OpKind::Immediate64 => self.b.ins().iconst(types::I64, ins.immediate64() as i64),
            OpKind::Immediate8to16 => self.b.ins().iconst(types::I64, (ins.immediate8to16() as u16) as i64),
            OpKind::Immediate8to32 => self.b.ins().iconst(types::I64, (ins.immediate8to32() as u32) as i64),
            OpKind::Immediate8to64 => self.b.ins().iconst(types::I64, ins.immediate8to64()),
            OpKind::Immediate32to64 => self.b.ins().iconst(types::I64, ins.immediate32to64()),
            _ => self.b.ins().iconst(types::I64, 0),
        }
    }

    pub(crate) fn write_op(&mut self, ins: &Instruction, op: u32, val: Value, width: u32) {
        match ins.op_kind(op) {
            OpKind::Register => self.write_gpr(ins.op_register(op), val),
            OpKind::Memory => self.store_operand(ins, val, width),
            _ => {}
        }
    }

    /// A floating point value as a signed integer. NaN and what does not fit give the smallest integer.
    pub(crate) fn float_to_int(&mut self, v: Value, ty: types::Type) -> Value {
        let (limit, min) = if ty == types::I64 {
            (9223372036854775808.0, i64::MIN)
        } else {
            (2147483648.0, i32::MIN as u32 as i64)
        };
        let limit = if self.b.func.dfg.value_type(v) == types::F64 {
            self.b.ins().f64const(limit)
        } else {
            self.b.ins().f32const(limit as f32)
        };
        let i = self.b.ins().fcvt_to_sint_sat(ty, v); // (below the range it is already the smallest)
        let fits = self.b.ins().fcmp(FloatCC::LessThan, v, limit);
        let min = self.b.ins().iconst(ty, min);
        self.b.ins().select(fits, i, min)
    }

    pub(crate) fn mask_width(&mut self, v: Value, width: u32) -> Value {
        match width {
            8 => v,
            4 => self.zero_extend32(v),
            2 => self.b.ins().band_imm(v, 0xffff),
            1 => self.b.ins().band_imm(v, 0xff),
            _ => v,
        }
    }

    /// The low 32 bits of `v`. Written as a 32-bit value extended again: what computes `v`, and what uses
    /// only its low half, then become 32-bit instructions that need no mask.
    fn zero_extend32(&mut self, v: Value) -> Value {
        let w = self.b.ins().ireduce(types::I32, v);
        self.b.ins().uextend(types::I64, w)
    }

    fn sign_extend_from(&mut self, v: Value, from_bytes: u32) -> Value {
        match from_bytes {
            8 => v,
            4 => {
                let r = self.b.ins().ireduce(types::I32, v);
                self.b.ins().sextend(types::I64, r)
            }
            2 => {
                let r = self.b.ins().ireduce(types::I16, v);
                self.b.ins().sextend(types::I64, r)
            }
            1 => {
                let r = self.b.ins().ireduce(types::I8, v);
                self.b.ins().sextend(types::I64, r)
            }
            _ => v,
        }
    }

    fn set_zsp_flags(&mut self, res: Value, width: u32) {
        let live = self.cur_live_flags;
        if (live & (RflagsBits::ZF | RflagsBits::SF | RflagsBits::PF)) == 0 {
            return;
        }
        let m = self.mask_width(res, width);
        if (live & RflagsBits::ZF) != 0 {
            let z8 = self.b.ins().icmp_imm(IntCC::Equal, m, 0);
            self.b.def_var(self.zf, z8);
        }
        if (live & RflagsBits::SF) != 0 {
            let sign_shift = (width * 8 - 1) as i64;
            let s = self.b.ins().ushr_imm(m, sign_shift);
            let s1 = self.b.ins().band_imm(s, 1);
            let s8 = self.b.ins().ireduce(types::I8, s1);
            self.b.def_var(self.sf, s8);
        }
        if (live & RflagsBits::PF) != 0 {
            let even = self.parity(m);
            self.b.def_var(self.pf, even);
        }
    }

    fn set_logic_flags(&mut self, res: Value, width: u32) {
        self.flag_source = Some(FlagSource::Logic { res, width });
        self.flag_source_set = true;
        let live = self.cur_live_flags;
        if live == 0 {
            return;
        }
        self.set_zsp_flags(res, width);
        if (live & (RflagsBits::CF | RflagsBits::OF | RflagsBits::AF)) != 0 {
            let zero = self.b.ins().iconst(types::I8, 0);
            if (live & RflagsBits::CF) != 0 { self.b.def_var(self.cf, zero); }
            if (live & RflagsBits::OF) != 0 { self.b.def_var(self.of, zero); }
            if (live & RflagsBits::AF) != 0 { self.b.def_var(self.af, zero); }
        }
    }

    /// PF of a result: are the bits set in its lowest byte an even number?
    pub(crate) fn parity(&mut self, v: Value) -> Value {
        let low = self.b.ins().ireduce(types::I8, v);
        let count = self.b.ins().popcnt(low);
        let odd = self.b.ins().band_imm(count, 1);
        self.b.ins().bxor_imm(odd, 1)
    }

    /// Bit `n` of `v`, as a flag.
    pub(crate) fn bit(&mut self, v: Value, n: u32) -> Value {
        let t = self.b.ins().ushr_imm(v, n as i64);
        let t = self.b.ins().band_imm(t, 1);
        self.b.ins().ireduce(types::I8, t)
    }

    /// Flags of a shift or rotation of `a` (zero-extended) by `cnt`: none changes if that is 0. OF is the one
    /// of a shift by 1 (it is undefined for the others).
    fn set_shift_flags(&mut self, m: Mnemonic, a: Value, cnt: Value, res: Value, width: u32) {
        let rotation = matches!(m, Mnemonic::Rol | Mnemonic::Ror);
        let written = if rotation { RflagsBits::CF | RflagsBits::OF } else { ALL_ARITH_FLAGS & !RflagsBits::AF };
        let live = self.cur_live_flags & written;
        if live == 0 {
            return;
        }
        let all = [
            (RflagsBits::ZF, self.zf), (RflagsBits::SF, self.sf), (RflagsBits::PF, self.pf),
            (RflagsBits::CF, self.cf), (RflagsBits::OF, self.of),
        ];
        let old = all.map(|(f, var)| if live & f != 0 { Some((var, self.b.use_var(var))) } else { None });
        if !rotation {
            self.set_zsp_flags(res, width);
        }
        let top = width * 8 - 1;
        if live & (RflagsBits::CF | RflagsBits::OF) != 0 {
            let carry = match m {
                Mnemonic::Rol => self.bit(res, 0),
                Mnemonic::Ror => self.bit(res, top),
                Mnemonic::Shl | Mnemonic::Sal => {
                    let bits = self.b.ins().iconst(types::I64, top as i64 + 1);
                    let n = self.b.ins().isub(bits, cnt);
                    let t = self.b.ins().ushr(a, n);
                    self.bit(t, 0)
                }
                _ => {
                    let n = self.b.ins().iadd_imm(cnt, -1);
                    let t = if m == Mnemonic::Sar {
                        let a = self.sign_extend_from(a, width);
                        self.b.ins().sshr(a, n)
                    } else {
                        self.b.ins().ushr(a, n)
                    };
                    self.bit(t, 0)
                }
            };
            self.b.def_var(self.cf, carry);
            if live & RflagsBits::OF != 0 {
                let over = match m {
                    Mnemonic::Sar => self.b.ins().iconst(types::I8, 0),
                    Mnemonic::Shr => self.bit(a, top),
                    Mnemonic::Ror => {
                        let (x, y) = (self.bit(res, top), self.bit(res, top - 1));
                        self.b.ins().bxor(x, y)
                    }
                    _ => {
                        let x = self.bit(res, top);
                        self.b.ins().bxor(x, carry)
                    }
                };
                self.b.def_var(self.of, over);
            }
        }
        let moved = self.b.ins().icmp_imm(IntCC::NotEqual, cnt, 0);
        for (var, old) in old.into_iter().flatten() {
            let new = self.b.use_var(var);
            let v = self.b.ins().select(moved, new, old);
            self.b.def_var(var, v);
        }
    }

    fn set_add_flags(&mut self, lhs: Value, rhs: Value, res: Value, width: u32, set_cf: bool) {
        let live = self.cur_live_flags;
        let need_cf = set_cf && (live & RflagsBits::CF) != 0;
        let need_of = (live & RflagsBits::OF) != 0;
        let need_af = (live & RflagsBits::AF) != 0;
        let need_zsp = (live & (RflagsBits::ZF | RflagsBits::SF | RflagsBits::PF)) != 0;
        if !need_cf && !need_of && !need_af && !need_zsp {
            return;
        }
        let r = self.mask_width(res, width);
        if need_zsp {
            self.set_zsp_flags(r, width);
        }
        if !need_cf && !need_of && !need_af {
            return;
        }
        let a = self.mask_width(lhs, width);
        if need_cf {
            let c8 = self.b.ins().icmp(IntCC::UnsignedLessThan, r, a);
            self.b.def_var(self.cf, c8);
        }
        if need_of || need_af {
            let b = self.mask_width(rhs, width);
            let ab = self.b.ins().bxor(a, b);
            if need_of {
                // OF = ((~(a ^ b)) & (a ^ r)) >> (bits - 1)
                let nab = self.b.ins().bnot(ab);
                let ar = self.b.ins().bxor(a, r);
                let ov = self.b.ins().band(nab, ar);
                let ovs = self.b.ins().ushr_imm(ov, (width * 8 - 1) as i64);
                let ov1 = self.b.ins().band_imm(ovs, 1);
                let ov8 = self.b.ins().ireduce(types::I8, ov1);
                self.b.def_var(self.of, ov8);
            }
            if need_af {
                // AF = ((a ^ b ^ r) >> 4) & 1
                let t = self.b.ins().bxor(ab, r);
                let ts = self.b.ins().ushr_imm(t, 4);
                let t1 = self.b.ins().band_imm(ts, 1);
                let t8 = self.b.ins().ireduce(types::I8, t1);
                self.b.def_var(self.af, t8);
            }
        }
    }

    fn set_sub_flags(&mut self, lhs: Value, rhs: Value, res: Value, width: u32, set_cf: bool) {
        self.flag_source = Some(FlagSource::Sub { a: lhs, b: rhs, width, carry: set_cf });
        self.flag_source_set = true;
        let live = self.cur_live_flags;
        let need_cf = set_cf && (live & RflagsBits::CF) != 0;
        let need_of = (live & RflagsBits::OF) != 0;
        let need_af = (live & RflagsBits::AF) != 0;
        let need_zsp = (live & (RflagsBits::ZF | RflagsBits::SF | RflagsBits::PF)) != 0;
        if !need_cf && !need_of && !need_af && !need_zsp {
            return;
        }
        let r = self.mask_width(res, width);
        if need_zsp {
            self.set_zsp_flags(r, width);
        }
        if !need_cf && !need_of && !need_af {
            return;
        }
        let a = self.mask_width(lhs, width);
        let b = self.mask_width(rhs, width);
        if need_cf {
            let c8 = self.b.ins().icmp(IntCC::UnsignedLessThan, a, b);
            self.b.def_var(self.cf, c8);
        }
        if need_of || need_af {
            let ab = self.b.ins().bxor(a, b);
            if need_of {
                // OF = ((a ^ b) & (a ^ r)) >> (bits - 1)
                let ar = self.b.ins().bxor(a, r);
                let ov = self.b.ins().band(ab, ar);
                let ovs = self.b.ins().ushr_imm(ov, (width * 8 - 1) as i64);
                let ov1 = self.b.ins().band_imm(ovs, 1);
                let ov8 = self.b.ins().ireduce(types::I8, ov1);
                self.b.def_var(self.of, ov8);
            }
            if need_af {
                let t = self.b.ins().bxor(ab, r);
                let ts = self.b.ins().ushr_imm(t, 4);
                let t1 = self.b.ins().band_imm(ts, 1);
                let t8 = self.b.ins().ireduce(types::I8, t1);
                self.b.def_var(self.af, t8);
            }
        }
    }

    /// The condition as one comparison of what set the flags, if that is known.
    fn direct_cc(&mut self, cc: u8) -> Option<Value> {
        use IntCC::*;
        match self.flag_source? {
            FlagSource::Sub { a, b, width, carry } => {
                let int_cc = match cc {
                    2 if carry => UnsignedLessThan,
                    3 if carry => UnsignedGreaterThanOrEqual,
                    4 => Equal,
                    5 => NotEqual,
                    6 if carry => UnsignedLessThanOrEqual,
                    7 if carry => UnsignedGreaterThan,
                    12 => SignedLessThan,
                    13 => SignedGreaterThanOrEqual,
                    14 => SignedLessThanOrEqual,
                    15 => SignedGreaterThan,
                    _ => return None,
                };
                let (a, b) = (self.narrow(a, width), self.narrow(b, width));
                Some(self.b.ins().icmp(int_cc, a, b))
            }
            FlagSource::Logic { res, width } => {
                let int_cc = match cc {
                    0 | 2 => return Some(self.b.ins().iconst(types::I8, 0)),
                    1 | 3 => return Some(self.b.ins().iconst(types::I8, 1)),
                    4 | 6 => Equal,
                    5 | 7 => NotEqual,
                    8 | 12 => SignedLessThan,
                    9 | 13 => SignedGreaterThanOrEqual,
                    14 => SignedLessThanOrEqual,
                    15 => SignedGreaterThan,
                    _ => return None,
                };
                let r = self.narrow(res, width);
                Some(self.b.ins().icmp_imm(int_cc, r, 0))
            }
            FlagSource::Float { a, b } => {
                let float_cc = match cc {
                    0 | 8 | 12 => return Some(self.b.ins().iconst(types::I8, 0)),
                    1 | 9 | 13 => return Some(self.b.ins().iconst(types::I8, 1)),
                    2 => FloatCC::UnorderedOrLessThan,
                    3 => FloatCC::GreaterThanOrEqual,
                    4 | 14 => FloatCC::UnorderedOrEqual,
                    5 | 15 => FloatCC::OrderedNotEqual,
                    6 => FloatCC::UnorderedOrLessThanOrEqual,
                    7 => FloatCC::GreaterThan,
                    10 => FloatCC::Unordered,
                    _ => FloatCC::Ordered,
                };
                Some(self.b.ins().fcmp(float_cc, a, b))
            }
        }
    }

    /// Evaluate an x86 condition code (0..15) returning I8 (0 or 1).
    fn eval_cc(&mut self, cc: u8) -> Value {
        if let Some(v) = self.direct_cc(cc) {
            return v;
        }
        let one = self.b.ins().iconst(types::I8, 1);
        match cc {
            0 => self.b.use_var(self.of),                                            // O
            1 => { let v = self.b.use_var(self.of); self.b.ins().bxor(v, one) }      // NO
            2 => self.b.use_var(self.cf),                                            // B/C/NAE
            3 => { let v = self.b.use_var(self.cf); self.b.ins().bxor(v, one) }      // AE/NB/NC
            4 => self.b.use_var(self.zf),                                            // E/Z
            5 => { let v = self.b.use_var(self.zf); self.b.ins().bxor(v, one) }      // NE/NZ
            6 => { let c = self.b.use_var(self.cf); let z = self.b.use_var(self.zf); self.b.ins().bor(c, z) } // BE/NA
            7 => { let c = self.b.use_var(self.cf); let z = self.b.use_var(self.zf); let o = self.b.ins().bor(c, z); self.b.ins().bxor(o, one) } // A/NBE
            8 => self.b.use_var(self.sf),                                            // S
            9 => { let v = self.b.use_var(self.sf); self.b.ins().bxor(v, one) }      // NS
            10 => self.b.use_var(self.pf),                                           // P/PE
            11 => { let v = self.b.use_var(self.pf); self.b.ins().bxor(v, one) }     // NP/PO
            12 => { let s = self.b.use_var(self.sf); let o = self.b.use_var(self.of); self.b.ins().bxor(s, o) } // L/NGE
            13 => { let s = self.b.use_var(self.sf); let o = self.b.use_var(self.of); let x = self.b.ins().bxor(s, o); self.b.ins().bxor(x, one) } // GE/NL
            14 => { let s = self.b.use_var(self.sf); let o = self.b.use_var(self.of); let x = self.b.ins().bxor(s, o); let z = self.b.use_var(self.zf); self.b.ins().bor(x, z) } // LE/NG
            15 => { let s = self.b.use_var(self.sf); let o = self.b.use_var(self.of); let x = self.b.ins().bxor(s, o); let z = self.b.use_var(self.zf); let oz = self.b.ins().bor(x, z); self.b.ins().bxor(oz, one) } // G/NLE
            _ => unreachable!(),
        }
    }

    fn mnemonic_cc(m: Mnemonic) -> Option<u8> {
        use Mnemonic::*;
        Some(match m {
            Jo | Cmovo | Seto => 0,
            Jno | Cmovno | Setno => 1,
            Jb | Cmovb | Setb => 2,
            Jae | Cmovae | Setae => 3,
            Je | Cmove | Sete => 4,
            Jne | Cmovne | Setne => 5,
            Jbe | Cmovbe | Setbe => 6,
            Ja | Cmova | Seta => 7,
            Js | Cmovs | Sets => 8,
            Jns | Cmovns | Setns => 9,
            Jp | Cmovp | Setp => 10,
            Jnp | Cmovnp | Setnp => 11,
            Jl | Cmovl | Setl => 12,
            Jge | Cmovge | Setge => 13,
            Jle | Cmovle | Setle => 14,
            Jg | Cmovg | Setg => 15,
            _ => return None,
        })
    }

    /// Calls the function at `target` through the per-thread cache of indirect targets.
    fn emit_indirect(&mut self, target: Value) -> Value {
        let a = self.b.ins().ushr_imm(target, 4);
        let b = self.b.ins().ushr_imm(target, 12);
        let h = self.b.ins().bxor(a, b);
        let h = self.b.ins().band_imm(h, ICACHE_MASK);
        let o = self.b.ins().ishl_imm(h, 4);
        let e = self.b.ins().iadd(self.cpu, o);
        let tag = self.b.ins().load(types::I64, mf_trusted(), e, ICACHE_OFFSET);
        let func = self.b.ins().load(types::I64, mf_trusted(), e, ICACHE_OFFSET + 8);
        let hit = self.b.ins().icmp(IntCC::Equal, tag, target);
        let miss_blk = self.b.create_block();
        let call_blk = self.b.create_block();
        self.b.append_block_param(call_blk, types::I64);
        self.b.ins().brif(hit, call_blk, &[func.into()], miss_blk, &[]);
        self.b.switch_to_block(miss_blk);
        self.b.seal_block(miss_blk);
        self.b.set_cold_block(miss_blk);
        let fn_addr = self.helper_ptr(HelperId::Resolve);
        let call = self.b.ins().call_indirect(self.sig_resolve, fn_addr, &[self.cpu, target]);
        let func = self.b.inst_results(call)[0];
        self.b.ins().jump(call_blk, &[func.into()]);
        self.b.switch_to_block(call_blk);
        self.b.seal_block(call_blk);
        let func = self.b.block_params(call_blk)[0];
        let call = self.b.ins().call_indirect(self.sig_tail_guest, func, &[self.cpu, target]);
        self.b.inst_results(call)[0]
    }

    /// Calls a compiled function through its link cell (filled in once the function exists).
    fn emit_direct(&mut self, target: u64) -> Value {
        let cell = self.cell_ptr(target);
        let func = self.b.ins().load(types::I64, mf_trusted(), cell, 0);
        let call = self.b.ins().call_indirect(self.sig_tail_guest, func, &[self.cpu, cell]);
        self.b.inst_results(call)[0]
    }

    /// Jump to another function. `flags`: the target may be a split-off part of this one that reads them.
    pub(crate) fn emit_tail(&mut self, target: Value, direct: Option<u64>, flags: bool) {
        if flags || !self.identity_mem {
            self.flush_state_to_cpu();
        } else {
            self.flush_state_for_call_or_ret();
        }
        if self.identity_mem {
            self.cst(target, 128);
            if !self.has_eh {
                let d = self.cld(types::I32, CALL_DEPTH_OFFSET);
                let deep = self.b.ins().icmp_imm(IntCC::UnsignedGreaterThanOrEqual, d, TAIL_DEPTH_MAX);
                let go_blk = self.b.create_block();
                let ret_blk = self.b.create_block();
                self.b.ins().brif(deep, ret_blk, &[], go_blk, &[]);
                self.b.switch_to_block(go_blk);
                self.b.seal_block(go_blk);
                let d1 = self.b.ins().iadd_imm(d, 1);
                self.cst(d1, CALL_DEPTH_OFFSET);
                let rc = match direct {
                    Some(t) if (LINK_MIN..LINK_MAX).contains(&t) => self.emit_direct(t),
                    _ => self.emit_indirect(target),
                };
                let d = self.cld(types::I32, CALL_DEPTH_OFFSET);
                let d = self.b.ins().iadd_imm(d, -1);
                self.cst(d, CALL_DEPTH_OFFSET);
                self.b.ins().return_(&[rc]);
                self.b.switch_to_block(ret_blk);
                self.b.seal_block(ret_blk);
                self.b.set_cold_block(ret_blk);
            }
            let rc = self.b.ins().iconst(types::I32, SE_TAIL_PENDING as i64);
            self.b.ins().return_(&[rc]);
            return;
        }
        let fn_addr = self.helper_ptr(HelperId::TailGuest);
        let call = self.b.ins().call_indirect(self.sig_tail_guest, fn_addr, &[self.cpu, target]);
        let rc = self.b.inst_results(call)[0];
        self.b.ins().return_(&[rc]);
    }

    pub(crate) fn emit_call_ex(&mut self, target: Value, resume_pc: u64, direct: Option<u64>) {
        let ok_blk = self.b.create_block();
        let err_blk = self.b.create_block();
        if self.identity_mem {
            // Store what changed, push the return address, call. The callee returns SE_OK with rip at the
            // popped return address; anything else (a tail call left pending, an error) takes the slow path.
            self.flush_gprs(self.cur_dirty & !(1 << 4));
            if self.usage.writes_flags && self.usage.writes_df {
                self.flush_flags();
            }
            let rsp = self.b.use_var(self.regs[4]);
            let nrsp = self.b.ins().iadd_imm(rsp, -8);
            let res = self.b.ins().iconst(types::I64, resume_pc as i64);
            let mf = self.mf_guest();
            self.b.ins().store(mf, res, nrsp, 0);
            self.cst(nrsp, 4 * 8);
            let rc = match direct {
                Some(t) => self.emit_direct(t),
                None => self.emit_indirect(target),
            };
            let rip = self.cld(types::I64, 128);
            let other = self.b.ins().bxor(rip, res);
            let rc64 = self.b.ins().uextend(types::I64, rc);
            let bad = self.b.ins().bor(other, rc64);
            let slow_blk = self.b.create_block();
            self.b.ins().brif(bad, slow_blk, &[], ok_blk, &[]);
            self.b.switch_to_block(slow_blk);
            self.b.seal_block(slow_blk);
            self.b.set_cold_block(slow_blk);
            let fn_addr = self.helper_ptr(HelperId::CallFinish);
            let call = self.b.ins().call_indirect(self.sig_finish, fn_addr, &[self.cpu, rc, res]);
            let rc = self.b.inst_results(call)[0];
            self.b.append_block_param(err_blk, types::I32);
            self.b.ins().brif(rc, err_blk, &[rc.into()], ok_blk, &[]);
        } else {
            self.flush_state_for_call_or_ret();
            let fn_addr = self.helper_ptr(HelperId::CallGuest);
            let res = self.b.ins().iconst(types::I64, resume_pc as i64);
            let call = self.b.ins().call_indirect(self.sig_call_guest, fn_addr, &[self.cpu, target, res]);
            let rc = self.b.inst_results(call)[0];
            self.b.append_block_param(err_blk, types::I32);
            self.b.ins().brif(rc, err_blk, &[rc.into()], ok_blk, &[]);
        }
        self.b.switch_to_block(err_blk);
        self.b.set_cold_block(err_blk);
        let rc = self.b.block_params(err_blk)[0];
        self.b.ins().return_(&[rc]);
        self.b.seal_block(err_blk);
        self.b.switch_to_block(ok_blk);
        self.b.seal_block(ok_blk);
        let reload_flags = !self.identity_mem || self.cur_live_flags != 0 || self.usage.writes_df;
        self.load_state_from_cpu_ex(reload_flags);
    }

    pub(crate) fn emit_poll_backedge(&mut self) {
        // The poll helper is only called every 4096 backward jumps, counted in a host register.
        let count = self.loops.expect("loop counter");
        let n = self.b.use_var(count);
        let n = self.b.ins().iadd_imm(n, 1);
        self.b.def_var(count, n);
        let m = self.b.ins().band_imm(n, 4095);
        let need_poll = self.b.ins().icmp_imm(IntCC::Equal, m, 0);
        let poll_blk = self.b.create_block();
        let cont_blk = self.b.create_block();
        self.b.ins().brif(need_poll, poll_blk, &[], cont_blk, &[]);
        self.b.switch_to_block(poll_blk);
        self.b.set_cold_block(poll_blk);
        // The thread may be stopped here: its registers must be in `SeCpu`, the flags need not.
        self.flush_gprs(self.cur_dirty);
        let id = if self.identity_mem { HelperId::PollNt } else { HelperId::Poll };
        let fn_addr = self.helper_ptr(id);
        let steps = self.b.ins().iconst(types::I64, 4096);
        let call = self.b.ins().call_indirect(self.sig_poll, fn_addr, &[self.cpu, steps]);
        let rc = self.b.inst_results(call)[0];
        let ok = self.b.ins().icmp_imm(IntCC::Equal, rc, SE_OK as i64);
        let err_blk = self.b.create_block();
        self.b.ins().brif(ok, cont_blk, &[], err_blk, &[]);
        self.b.seal_block(poll_blk);
        self.b.switch_to_block(err_blk);
        self.b.ins().return_(&[rc]);
        self.b.seal_block(err_blk);
        self.b.switch_to_block(cont_blk);
        self.b.seal_block(cont_blk);
    }

    pub(crate) fn emit_cond_branch(&mut self, taken: Value, target: u64, next_pc: u64, pc: u64) {
        if target <= pc {
            self.emit_poll_backedge();
        }
        let fall_blk = self.blocks.get(&next_pc).copied();
        let tgt_blk = self.blocks.get(&target).copied();
        match (tgt_blk, fall_blk) {
            (Some(tb), Some(fb)) => {
                self.b.ins().brif(taken, tb, &[], fb, &[]);
            }
            (None, Some(fb)) => {
                let tail_blk = self.b.create_block();
                self.b.ins().brif(taken, tail_blk, &[], fb, &[]);
                self.b.switch_to_block(tail_blk);
                self.b.seal_block(tail_blk);
                let tv = self.b.ins().iconst(types::I64, target as i64);
                self.emit_tail(tv, Some(target), true);
            }
            (Some(tb), None) => {
                let tail_blk = self.b.create_block();
                self.b.ins().brif(taken, tb, &[], tail_blk, &[]);
                self.b.switch_to_block(tail_blk);
                self.b.seal_block(tail_blk);
                let fv = self.b.ins().iconst(types::I64, next_pc as i64);
                self.emit_tail(fv, Some(next_pc), true);
            }
            (None, None) => {
                let tv = self.b.ins().iconst(types::I64, target as i64);
                let fv = self.b.ins().iconst(types::I64, next_pc as i64);
                let dest = self.b.ins().select(taken, tv, fv);
                self.emit_tail(dest, None, true);
            }
        }
    }

    /// The low `width` bytes of a register value.
    fn narrow(&mut self, v: Value, width: u32) -> Value {
        match width {
            1 => self.b.ins().ireduce(types::I8, v),
            2 => self.b.ins().ireduce(types::I16, v),
            4 => self.b.ins().ireduce(types::I32, v),
            _ => v,
        }
    }

    fn widen(&mut self, v: Value, width: u32) -> Value {
        if width == 8 { v } else { self.b.ins().uextend(types::I64, v) }
    }

    /// One atomic read-modify-write; returns the previous value, zero-extended.
    fn atomic_rmw(&mut self, op: AtomicRmwOp, addr: Value, rhs: Value, width: u32) -> Value {
        let x = self.narrow(rhs, width);
        let ty = self.b.func.dfg.value_type(x);
        let mf = self.mf_guest();
        if op == AtomicRmwOp::Xchg {
            self.b.set_srcloc(exchange_mark());
        }
        let old = self.b.ins().atomic_rmw(ty, mf, op, addr, x);
        self.b.set_srcloc(SourceLoc::default());
        self.widen(old, width)
    }

    /// `op_code` as in `se_jit_lock_rmw`; sets the flags and returns the previous value.
    fn emit_lock_rmw(&mut self, addr: Value, rhs: Value, width: u32, op_code: u32) -> Value {
        if self.inline_atomics {
            let mut operand = rhs;
            if op_code >= 8 {
                let bit = self.b.ins().band_imm(rhs, (width * 8 - 1) as i64);
                let one = self.b.ins().iconst(types::I64, 1);
                operand = self.b.ins().ishl(one, bit);
            }
            let arg = if op_code == 9 { self.b.ins().bnot(operand) } else { operand };
            let op = match op_code {
                0 | 5 => AtomicRmwOp::Add,
                1 | 6 => AtomicRmwOp::Sub,
                2 | 9 => AtomicRmwOp::And,
                3 | 8 => AtomicRmwOp::Or,
                4 | 10 => AtomicRmwOp::Xor,
                _ => AtomicRmwOp::Xchg,
            };
            let old = self.atomic_rmw(op, addr, arg, width);
            match op_code {
                0 | 5 => {
                    let r = self.b.ins().iadd(old, rhs);
                    self.set_add_flags(old, rhs, r, width, op_code == 0);
                }
                1 | 6 => {
                    let r = self.b.ins().isub(old, rhs);
                    self.set_sub_flags(old, rhs, r, width, op_code == 1);
                }
                2 => {
                    let r = self.b.ins().band(old, rhs);
                    self.set_logic_flags(r, width);
                }
                3 => {
                    let r = self.b.ins().bor(old, rhs);
                    self.set_logic_flags(r, width);
                }
                4 => {
                    let r = self.b.ins().bxor(old, rhs);
                    self.set_logic_flags(r, width);
                }
                8..=10 if (self.cur_live_flags & RflagsBits::CF) != 0 => {
                    let b = self.b.ins().band(old, operand);
                    let cf = self.b.ins().icmp_imm(IntCC::NotEqual, b, 0);
                    self.b.def_var(self.cf, cf);
                }
                _ => {}
            }
            return old;
        }
        self.flush_state_to_cpu();
        let fn_addr = self.helper_ptr(HelperId::LockRmw);
        let packed = (width & 0xff) | if self.identity_mem { 0x100 } else { 0 } | (op_code << 16);
        let p_v = self.b.ins().iconst(types::I32, packed as i64);
        let call = self.b.ins().call_indirect(self.sig_xadd, fn_addr, &[self.cpu, addr, rhs, p_v]);
        let old = self.b.inst_results(call)[0];
        self.load_state_from_cpu();
        old
    }

    pub(crate) fn xmm_offset(idx: usize) -> i32 {
        152 + (idx as i32) * 16
    }

    /// Load a 128-bit XMM register or memory operand directly as a Cranelift SIMD vector (`ty`).
    /// Emits a single ARM64 NEON `LDR Q` / x86-64 `MOVUPS` in identity-memory NT mode.
    pub(crate) fn load_xmm_v128(&mut self, ins: &Instruction, op: u32, ty: types::Type) -> Value {
        if ins.op_kind(op) == OpKind::Register {
            let off = Self::xmm_offset(xmm_index(ins.op_register(op)).unwrap());
            self.cld(ty, off)
        } else {
            let a = self.effective_addr(ins);
            if self.identity_mem {
                let mf = self.mf_guest();
                self.b.ins().load(ty, mf, a, 0)
            } else {
                let a8 = self.b.ins().iadd_imm(a, 8);
                let lo = self.mem_load(a, 8);
                let hi = self.mem_load(a8, 8);
                let v0 = self.b.ins().scalar_to_vector(types::I64X2, lo);
                let v = self.b.ins().insertlane(v0, hi, 1);
                if ty == types::I64X2 {
                    v
                } else {
                    self.b.ins().bitcast(
                        ty,
                        MachMemFlags::new().with_endianness(cranelift_codegen::ir::Endianness::Little),
                        v,
                    )
                }
            }
        }
    }

    /// Lower a single instruction. Returns `true` if this instruction terminated the Cranelift block.
    fn lower_insn(&mut self, ins: &Instruction, stop_pc: u64, decoded: &DecodedFunction) -> Result<bool, String> {
        let pc = ins.ip();
        let next_pc = ins.next_ip();

        // Explicit cold-prefix checkpoint stop.
        if stop_pc != 0 && pc == stop_pc {
            self.flush_state_to_cpu();
            let rip_v = self.b.ins().iconst(types::I64, pc as i64);
            self.cst(rip_v, 128);
            let err_v = self.b.ins().iconst(types::I32, SE_TARGET as i64);
            self.cst(err_v, 440);
            self.b.ins().return_(&[err_v]);
            return Ok(true);
        }

        // MMX registers: no 64-bit Windows compiler emits them. They show up when the decoder runs
        // past a call that never returns into the data behind it (Final Fantasy III: a jump table).
        if (0..ins.op_count()).any(|i| ins.op_kind(i) == OpKind::Register && ins.op_register(i).is_mm()) {
            return self.emit_unsupported(ins);
        }

        let m = ins.mnemonic();
        match m {
            Mnemonic::Nop | Mnemonic::Fnop | Mnemonic::Prefetcht0 | Mnemonic::Prefetcht1
            | Mnemonic::Prefetcht2 | Mnemonic::Prefetchnta | Mnemonic::Prefetch | Mnemonic::Prefetchw | Mnemonic::Prefetchwt1
            | Mnemonic::Pause | Mnemonic::Lfence | Mnemonic::Sfence | Mnemonic::Mfence => {
                if matches!(m, Mnemonic::Mfence | Mnemonic::Sfence | Mnemonic::Lfence) {
                    self.b.ins().fence();
                }
                return Ok(false);
            }

            Mnemonic::Cld => {
                let z = self.b.ins().iconst(types::I8, 0);
                self.b.def_var(self.df, z);
                return Ok(false);
            }
            Mnemonic::Std => {
                let o = self.b.ins().iconst(types::I8, 1);
                self.b.def_var(self.df, o);
                return Ok(false);
            }

            Mnemonic::Mov => {
                let w = self.op_size(ins, 0);
                let v = self.read_op(ins, 1, w);
                self.write_op(ins, 0, v, w);
                return Ok(false);
            }
            Mnemonic::Movzx => {
                let sw = self.op_size(ins, 1);
                let dw = self.op_size(ins, 0);
                let v = self.read_op(ins, 1, sw);
                let m = self.mask_width(v, sw);
                self.write_op(ins, 0, m, dw);
                return Ok(false);
            }
            Mnemonic::Movsx | Mnemonic::Movsxd => {
                let sw = self.op_size(ins, 1);
                let dw = self.op_size(ins, 0);
                let v = self.read_op(ins, 1, sw);
                let s = self.sign_extend_from(v, sw);
                self.write_op(ins, 0, s, dw);
                return Ok(false);
            }
            Mnemonic::Lea => {
                let dw = self.op_size(ins, 0);
                let a = self.effective_addr(ins);
                self.write_op(ins, 0, a, dw);
                return Ok(false);
            }
            Mnemonic::Xchg => {
                let w = self.op_size(ins, 0);
                if ins.op0_kind() == OpKind::Memory {
                    let addr = self.effective_addr(ins);
                    let rhs = self.read_op(ins, 1, w);
                    let old = self.emit_lock_rmw(addr, rhs, w, 7);
                    self.write_op(ins, 1, old, w);
                } else if ins.op1_kind() == OpKind::Memory {
                    let addr = self.effective_addr(ins);
                    let rhs = self.read_op(ins, 0, w);
                    let old = self.emit_lock_rmw(addr, rhs, w, 7);
                    self.write_op(ins, 0, old, w);
                } else {
                    let a = self.read_op(ins, 0, w);
                    let b = self.read_op(ins, 1, w);
                    self.write_op(ins, 0, b, w);
                    self.write_op(ins, 1, a, w);
                }
                return Ok(false);
            }
            Mnemonic::Bswap => {
                let w = self.op_size(ins, 0);
                let v = self.read_op(ins, 0, w);
                let res = if w == 4 {
                    let v32 = self.b.ins().ireduce(types::I32, v);
                    let sw = self.b.ins().bswap(v32);
                    self.b.ins().uextend(types::I64, sw)
                } else {
                    self.b.ins().bswap(v)
                };
                self.write_op(ins, 0, res, w);
                return Ok(false);
            }

            Mnemonic::Cbw => {
                let al = self.read_gpr(Register::AL);
                let s = self.sign_extend_from(al, 1);
                self.write_gpr(Register::AX, s);
                return Ok(false);
            }
            Mnemonic::Cwde => {
                let ax = self.read_gpr(Register::AX);
                let s = self.sign_extend_from(ax, 2);
                self.write_gpr(Register::EAX, s);
                return Ok(false);
            }
            Mnemonic::Cdqe => {
                let eax = self.read_gpr(Register::EAX);
                let s = self.sign_extend_from(eax, 4);
                self.write_gpr(Register::RAX, s);
                return Ok(false);
            }
            Mnemonic::Cdq => {
                let eax = self.read_gpr(Register::EAX);
                let s = self.sign_extend_from(eax, 4);
                let hi = self.b.ins().sshr_imm(s, 32);
                self.write_gpr(Register::EDX, hi);
                return Ok(false);
            }
            Mnemonic::Cqo => {
                let rax = self.read_gpr(Register::RAX);
                let hi = self.b.ins().sshr_imm(rax, 63);
                self.write_gpr(Register::RDX, hi);
                return Ok(false);
            }

            Mnemonic::Push => {
                let w = if self.op_size(ins, 0) == 2 { 2 } else { 8 };
                let val = self.read_op(ins, 0, w);
                let rsp = self.b.use_var(self.regs[4]);
                let nrsp = self.b.ins().iadd_imm(rsp, -(w as i64));
                self.seen_writes |= 1 << 4;
                self.b.def_var(self.regs[4], nrsp);
                self.mem_store(nrsp, val, w);
                return Ok(false);
            }
            Mnemonic::Pop => {
                let w = if self.op_size(ins, 0) == 2 { 2 } else { 8 };
                let rsp = self.b.use_var(self.regs[4]);
                let val = self.mem_load(rsp, w);
                let nrsp = self.b.ins().iadd_imm(rsp, w as i64);
                self.seen_writes |= 1 << 4;
                self.b.def_var(self.regs[4], nrsp);
                self.write_op(ins, 0, val, w);
                return Ok(false);
            }
            Mnemonic::Pushfq => {
                self.flush_state_to_cpu();
                let fl = self.cld(types::I64, 136);
                let rsp = self.b.use_var(self.regs[4]);
                let nrsp = self.b.ins().iadd_imm(rsp, -8);
                self.seen_writes |= 1 << 4;
                self.b.def_var(self.regs[4], nrsp);
                self.mem_store(nrsp, fl, 8);
                return Ok(false);
            }
            Mnemonic::Popfq => {
                let rsp = self.b.use_var(self.regs[4]);
                let fl = self.mem_load(rsp, 8);
                let nrsp = self.b.ins().iadd_imm(rsp, 8);
                self.seen_writes |= 1 << 4;
                self.b.def_var(self.regs[4], nrsp);
                self.cst(fl, 136);
                let extract = |b: &mut FunctionBuilder, fl: Value, mask: u64| -> Value {
                    let m = b.ins().band_imm(fl, mask as i64);
                    b.ins().icmp_imm(IntCC::NotEqual, m, 0)
                };
                let v_cf = extract(self.b, fl, FLAG_CF);
                let v_zf = extract(self.b, fl, FLAG_ZF);
                let v_sf = extract(self.b, fl, FLAG_SF);
                let v_of = extract(self.b, fl, FLAG_OF);
                let v_pf = extract(self.b, fl, FLAG_PF);
                let v_af = extract(self.b, fl, FLAG_AF);
                let v_df = extract(self.b, fl, FLAG_DF);
                self.b.def_var(self.cf, v_cf);
                self.b.def_var(self.zf, v_zf);
                self.b.def_var(self.sf, v_sf);
                self.b.def_var(self.of, v_of);
                self.b.def_var(self.pf, v_pf);
                self.b.def_var(self.af, v_af);
                self.b.def_var(self.df, v_df);
                return Ok(false);
            }

            Mnemonic::Add => {
                let w = self.op_size(ins, 0);
                if ins.has_lock_prefix() && ins.op0_kind() == OpKind::Memory {
                    let addr = self.effective_addr(ins);
                    let b = self.read_op(ins, 1, w);
                    let _ = self.emit_lock_rmw(addr, b, w, 0);
                    return Ok(false);
                }
                let a = self.read_op(ins, 0, w);
                let b = self.read_op(ins, 1, w);
                let r = self.b.ins().iadd(a, b);
                self.write_op(ins, 0, r, w);
                self.set_add_flags(a, b, r, w, true);
                return Ok(false);
            }
            Mnemonic::Adc => {
                let w = self.op_size(ins, 0);
                let a_raw = self.read_op(ins, 0, w);
                let a = self.mask_width(a_raw, w);
                let b_raw = self.read_op(ins, 1, w);
                let b = self.mask_width(b_raw, w);
                let cin8 = self.b.use_var(self.cf);
                let cin = self.b.ins().uextend(types::I64, cin8);
                let ab = self.b.ins().iadd(a, b);
                let r = self.b.ins().iadd(ab, cin);
                self.write_op(ins, 0, r, w);
                self.set_add_flags(a, b, r, w, false);
                let r_m = self.mask_width(r, w);
                let c1 = self.b.ins().icmp(IntCC::UnsignedLessThan, r_m, a);
                let c2 = self.b.ins().icmp(IntCC::Equal, r_m, a);
                let cin_nz = self.b.ins().icmp_imm(IntCC::NotEqual, cin, 0);
                let c2a = self.b.ins().band(c2, cin_nz);
                let cf8 = self.b.ins().bor(c1, c2a);
                self.b.def_var(self.cf, cf8);
                return Ok(false);
            }
            Mnemonic::Sub => {
                let w = self.op_size(ins, 0);
                if ins.has_lock_prefix() && ins.op0_kind() == OpKind::Memory {
                    let addr = self.effective_addr(ins);
                    let b = self.read_op(ins, 1, w);
                    let _ = self.emit_lock_rmw(addr, b, w, 1);
                    return Ok(false);
                }
                let a = self.read_op(ins, 0, w);
                let b = self.read_op(ins, 1, w);
                let r = self.b.ins().isub(a, b);
                self.write_op(ins, 0, r, w);
                self.set_sub_flags(a, b, r, w, true);
                return Ok(false);
            }
            Mnemonic::Sbb => {
                let w = self.op_size(ins, 0);
                let a_raw = self.read_op(ins, 0, w);
                let a = self.mask_width(a_raw, w);
                let b_raw = self.read_op(ins, 1, w);
                let b = self.mask_width(b_raw, w);
                let bin8 = self.b.use_var(self.cf);
                let bin = self.b.ins().uextend(types::I64, bin8);
                let ab = self.b.ins().isub(a, b);
                let r = self.b.ins().isub(ab, bin);
                self.write_op(ins, 0, r, w);
                self.set_sub_flags(a, b, r, w, false);
                self.flag_source = None; // (the borrow takes part)
                let c1 = self.b.ins().icmp(IntCC::UnsignedLessThan, a, b);
                let c2 = self.b.ins().icmp(IntCC::Equal, a, b);
                let bin_nz = self.b.ins().icmp_imm(IntCC::NotEqual, bin, 0);
                let c2a = self.b.ins().band(c2, bin_nz);
                let cf8 = self.b.ins().bor(c1, c2a);
                self.b.def_var(self.cf, cf8);
                return Ok(false);
            }
            Mnemonic::Cmp => {
                let w = self.op_size(ins, 0);
                let a = self.read_op(ins, 0, w);
                let b = self.read_op(ins, 1, w);
                let r = self.b.ins().isub(a, b);
                self.set_sub_flags(a, b, r, w, true);
                return Ok(false);
            }
            Mnemonic::Inc => {
                let w = self.op_size(ins, 0);
                if ins.has_lock_prefix() && ins.op0_kind() == OpKind::Memory {
                    let addr = self.effective_addr(ins);
                    let one = self.b.ins().iconst(types::I64, 1);
                    let _ = self.emit_lock_rmw(addr, one, w, 5);
                    return Ok(false);
                }
                let a = self.read_op(ins, 0, w);
                let one = self.b.ins().iconst(types::I64, 1);
                let r = self.b.ins().iadd(a, one);
                self.write_op(ins, 0, r, w);
                self.set_add_flags(a, one, r, w, false);
                return Ok(false);
            }
            Mnemonic::Dec => {
                let w = self.op_size(ins, 0);
                if ins.has_lock_prefix() && ins.op0_kind() == OpKind::Memory {
                    let addr = self.effective_addr(ins);
                    let one = self.b.ins().iconst(types::I64, 1);
                    let _ = self.emit_lock_rmw(addr, one, w, 6);
                    return Ok(false);
                }
                let a = self.read_op(ins, 0, w);
                let one = self.b.ins().iconst(types::I64, 1);
                let r = self.b.ins().isub(a, one);
                self.write_op(ins, 0, r, w);
                self.set_sub_flags(a, one, r, w, false);
                return Ok(false);
            }
            Mnemonic::Neg => {
                let w = self.op_size(ins, 0);
                let a = self.read_op(ins, 0, w);
                let zero = self.b.ins().iconst(types::I64, 0);
                let r = self.b.ins().isub(zero, a);
                self.write_op(ins, 0, r, w);
                self.set_sub_flags(zero, a, r, w, true);
                return Ok(false);
            }
            Mnemonic::Not => {
                let w = self.op_size(ins, 0);
                let a = self.read_op(ins, 0, w);
                let r = self.b.ins().bnot(a);
                self.write_op(ins, 0, r, w);
                return Ok(false);
            }
            Mnemonic::And => {
                let w = self.op_size(ins, 0);
                if ins.has_lock_prefix() && ins.op0_kind() == OpKind::Memory {
                    let addr = self.effective_addr(ins);
                    let b = self.read_op(ins, 1, w);
                    let _ = self.emit_lock_rmw(addr, b, w, 2);
                    return Ok(false);
                }
                let a = self.read_op(ins, 0, w);
                let b = self.read_op(ins, 1, w);
                let r = self.b.ins().band(a, b);
                self.write_op(ins, 0, r, w);
                self.set_logic_flags(r, w);
                return Ok(false);
            }
            Mnemonic::Or => {
                let w = self.op_size(ins, 0);
                if ins.has_lock_prefix() && ins.op0_kind() == OpKind::Memory {
                    let addr = self.effective_addr(ins);
                    let b = self.read_op(ins, 1, w);
                    let _ = self.emit_lock_rmw(addr, b, w, 3);
                    return Ok(false);
                }
                let a = self.read_op(ins, 0, w);
                let b = self.read_op(ins, 1, w);
                let r = self.b.ins().bor(a, b);
                self.write_op(ins, 0, r, w);
                self.set_logic_flags(r, w);
                return Ok(false);
            }
            Mnemonic::Xor => {
                let w = self.op_size(ins, 0);
                if ins.has_lock_prefix() && ins.op0_kind() == OpKind::Memory {
                    let addr = self.effective_addr(ins);
                    let b = self.read_op(ins, 1, w);
                    let _ = self.emit_lock_rmw(addr, b, w, 4);
                    return Ok(false);
                }
                let a = self.read_op(ins, 0, w);
                let b = self.read_op(ins, 1, w);
                let r = self.b.ins().bxor(a, b);
                self.write_op(ins, 0, r, w);
                self.set_logic_flags(r, w);
                return Ok(false);
            }
            Mnemonic::Test => {
                let w = self.op_size(ins, 0);
                let a = self.read_op(ins, 0, w);
                let b = self.read_op(ins, 1, w);
                let r = self.b.ins().band(a, b);
                self.set_logic_flags(r, w);
                return Ok(false);
            }

            Mnemonic::Imul => {
                let nops = ins.op_count();
                if nops == 1 {
                    let w = self.op_size(ins, 0);
                    let rhs = self.read_op(ins, 0, w);
                    self.flush_state_to_cpu();
                    let fn_addr = self.helper_ptr(HelperId::Mul128);
                    let sz = self.b.ins().iconst(types::I32, w as i64);
                    let sgn = self.b.ins().iconst(types::I32, 1);
                    let call = self.b.ins().call_indirect(self.sig_mul128, fn_addr, &[self.cpu, rhs, sz, sgn]);
                    let ov = self.b.inst_results(call)[0];
                    self.load_state_from_cpu();
                    let ov8 = self.b.ins().ireduce(types::I8, ov);
                    self.b.def_var(self.cf, ov8);
                    self.b.def_var(self.of, ov8);
                } else {
                    let w = self.op_size(ins, 0);
                    let (a, b) = if nops == 2 {
                        (self.read_op(ins, 0, w), self.read_op(ins, 1, w))
                    } else {
                        (self.read_op(ins, 1, w), self.read_op(ins, 2, w))
                    };
                    let sa = self.sign_extend_from(a, w);
                    let sb = self.sign_extend_from(b, w);
                    let r = self.b.ins().imul(sa, sb);
                    if self.cur_live_flags & (RflagsBits::CF | RflagsBits::OF) != 0 {
                        let over = if w == 8 {
                            let high = self.b.ins().smulhi(sa, sb);
                            let sign = self.b.ins().sshr_imm(r, 63);
                            self.b.ins().icmp(IntCC::NotEqual, high, sign)
                        } else {
                            let low = self.sign_extend_from(r, w);
                            self.b.ins().icmp(IntCC::NotEqual, low, r)
                        };
                        self.b.def_var(self.cf, over);
                        self.b.def_var(self.of, over);
                    }
                    self.write_op(ins, 0, r, w);
                }
                return Ok(false);
            }
            Mnemonic::Mul => {
                let w = self.op_size(ins, 0);
                let rhs = self.read_op(ins, 0, w);
                self.flush_state_to_cpu();
                let fn_addr = self.helper_ptr(HelperId::Mul128);
                let sz = self.b.ins().iconst(types::I32, w as i64);
                let sgn = self.b.ins().iconst(types::I32, 0);
                let call = self.b.ins().call_indirect(self.sig_mul128, fn_addr, &[self.cpu, rhs, sz, sgn]);
                let ov = self.b.inst_results(call)[0];
                self.load_state_from_cpu();
                let ov8 = self.b.ins().ireduce(types::I8, ov);
                self.b.def_var(self.cf, ov8);
                self.b.def_var(self.of, ov8);
                return Ok(false);
            }
            Mnemonic::Div | Mnemonic::Idiv => {
                let w = self.op_size(ins, 0);
                let den = self.read_op(ins, 0, w);
                self.flush_state_to_cpu();
                let fn_addr = self.helper_ptr(HelperId::Idiv);
                let sz = self.b.ins().iconst(types::I32, w as i64);
                let sgn = self.b.ins().iconst(types::I32, if m == Mnemonic::Idiv { 1 } else { 0 });
                let call = self.b.ins().call_indirect(self.sig_idiv, fn_addr, &[self.cpu, den, sz, sgn]);
                let rc = self.b.inst_results(call)[0];
                let ok_blk = self.b.create_block();
                let err_blk = self.b.create_block();
                let is_ok = self.b.ins().icmp_imm(IntCC::Equal, rc, SE_OK as i64);
                self.b.ins().brif(is_ok, ok_blk, &[], err_blk, &[]);
                self.b.switch_to_block(err_blk);
                self.b.ins().return_(&[rc]);
                self.b.seal_block(err_blk);
                self.b.switch_to_block(ok_blk);
                self.b.seal_block(ok_blk);
                self.load_state_from_cpu();
                return Ok(false);
            }

            Mnemonic::Shl | Mnemonic::Sal | Mnemonic::Shr | Mnemonic::Sar | Mnemonic::Rol | Mnemonic::Ror => {
                let w = self.op_size(ins, 0);
                let a_raw = self.read_op(ins, 0, w);
                let a = self.mask_width(a_raw, w);
                let cnt_raw = self.read_op(ins, 1, 1);
                let mask = if w == 8 { 63i64 } else { 31i64 };
                let cnt = self.b.ins().band_imm(cnt_raw, mask);
                let res = match m {
                    Mnemonic::Shl | Mnemonic::Sal => self.b.ins().ishl(a, cnt),
                    Mnemonic::Shr => self.b.ins().ushr(a, cnt),
                    Mnemonic::Sar => {
                        let sa = self.sign_extend_from(a, w);
                        self.b.ins().sshr(sa, cnt)
                    }
                    Mnemonic::Rol => match w {
                        8 => self.b.ins().rotl(a, cnt),
                        4 => {
                            let a32 = self.b.ins().ireduce(types::I32, a);
                            let c32 = self.b.ins().ireduce(types::I32, cnt);
                            let r = self.b.ins().rotl(a32, c32);
                            self.b.ins().uextend(types::I64, r)
                        }
                        2 => {
                            let a16 = self.b.ins().ireduce(types::I16, a);
                            let c16 = self.b.ins().ireduce(types::I16, cnt);
                            let r = self.b.ins().rotl(a16, c16);
                            self.b.ins().uextend(types::I64, r)
                        }
                        _ => {
                            let a8 = self.b.ins().ireduce(types::I8, a);
                            let c8 = self.b.ins().ireduce(types::I8, cnt);
                            let r = self.b.ins().rotl(a8, c8);
                            self.b.ins().uextend(types::I64, r)
                        }
                    },
                    Mnemonic::Ror => match w {
                        8 => self.b.ins().rotr(a, cnt),
                        4 => {
                            let a32 = self.b.ins().ireduce(types::I32, a);
                            let c32 = self.b.ins().ireduce(types::I32, cnt);
                            let r = self.b.ins().rotr(a32, c32);
                            self.b.ins().uextend(types::I64, r)
                        }
                        2 => {
                            let a16 = self.b.ins().ireduce(types::I16, a);
                            let c16 = self.b.ins().ireduce(types::I16, cnt);
                            let r = self.b.ins().rotr(a16, c16);
                            self.b.ins().uextend(types::I64, r)
                        }
                        _ => {
                            let a8 = self.b.ins().ireduce(types::I8, a);
                            let c8 = self.b.ins().ireduce(types::I8, cnt);
                            let r = self.b.ins().rotr(a8, c8);
                            self.b.ins().uextend(types::I64, r)
                        }
                    },
                    _ => unreachable!(),
                };
                self.write_op(ins, 0, res, w);
                self.set_shift_flags(m, a, cnt, res, w);
                return Ok(false);
            }

            Mnemonic::Bt | Mnemonic::Bts | Mnemonic::Btr | Mnemonic::Btc => {
                let w = self.op_size(ins, 0);
                if ins.has_lock_prefix() && ins.op0_kind() == OpKind::Memory && m != Mnemonic::Bt {
                    let addr = self.effective_addr(ins);
                    let bit_raw = self.read_op(ins, 1, w);
                    let op_code = match m {
                        Mnemonic::Bts => 8u32,
                        Mnemonic::Btr => 9u32,
                        _ => 10u32,
                    };
                    let _ = self.emit_lock_rmw(addr, bit_raw, w, op_code);
                    return Ok(false);
                }
                let a = self.read_op(ins, 0, w);
                let bit_raw = self.read_op(ins, 1, w);
                let bit = self.b.ins().band_imm(bit_raw, (w * 8 - 1) as i64);
                if (self.cur_live_flags & RflagsBits::CF) != 0 {
                    let sh = self.b.ins().ushr(a, bit);
                    let cf1 = self.b.ins().band_imm(sh, 1);
                    let cf8 = self.b.ins().ireduce(types::I8, cf1);
                    self.b.def_var(self.cf, cf8);
                }
                if m != Mnemonic::Bt {
                    let one = self.b.ins().iconst(types::I64, 1);
                    let mask = self.b.ins().ishl(one, bit);
                    let res = match m {
                        Mnemonic::Bts => self.b.ins().bor(a, mask),
                        Mnemonic::Btr => { let nm = self.b.ins().bnot(mask); self.b.ins().band(a, nm) }
                        Mnemonic::Btc => self.b.ins().bxor(a, mask),
                        _ => unreachable!(),
                    };
                    self.write_op(ins, 0, res, w);
                }
                return Ok(false);
            }

            Mnemonic::Bsf | Mnemonic::Tzcnt | Mnemonic::Bsr | Mnemonic::Lzcnt => {
                let w = self.op_size(ins, 0);
                let v_raw = self.read_op(ins, 1, w);
                let v = self.mask_width(v_raw, w);
                let is_z = self.b.ins().icmp_imm(IntCC::Equal, v, 0);
                if (self.cur_live_flags & RflagsBits::ZF) != 0 {
                    self.b.def_var(self.zf, is_z);
                }
                let res = match m {
                    Mnemonic::Bsf | Mnemonic::Tzcnt => {
                        if w == 4 {
                            let v32 = self.b.ins().ireduce(types::I32, v);
                            let c = self.b.ins().ctz(v32);
                            self.b.ins().uextend(types::I64, c)
                        } else {
                            self.b.ins().ctz(v)
                        }
                    }
                    Mnemonic::Lzcnt => {
                        if w == 4 {
                            let v32 = self.b.ins().ireduce(types::I32, v);
                            let c = self.b.ins().clz(v32);
                            self.b.ins().uextend(types::I64, c)
                        } else {
                            self.b.ins().clz(v)
                        }
                    }
                    Mnemonic::Bsr => {
                        if w == 4 {
                            let v32 = self.b.ins().ireduce(types::I32, v);
                            let c = self.b.ins().clz(v32);
                            let c64 = self.b.ins().uextend(types::I64, c);
                            let k = self.b.ins().iconst(types::I64, 31);
                            self.b.ins().isub(k, c64)
                        } else {
                            let c = self.b.ins().clz(v);
                            let k = self.b.ins().iconst(types::I64, 63);
                            self.b.ins().isub(k, c)
                        }
                    }
                    _ => unreachable!(),
                };
                if matches!(m, Mnemonic::Bsf | Mnemonic::Bsr) && w >= 4 {
                    // (nothing is written without a bit, not even the high half)
                    let full = ins.op0_register().full_register();
                    let old = self.read_gpr(full);
                    let sel = self.b.ins().select(is_z, old, res);
                    self.write_gpr(full, sel);
                } else if matches!(m, Mnemonic::Bsf | Mnemonic::Bsr) {
                    let old = self.read_op(ins, 0, w);
                    let sel = self.b.ins().select(is_z, old, res);
                    self.write_op(ins, 0, sel, w);
                } else {
                    self.write_op(ins, 0, res, w);
                }
                return Ok(false);
            }

            Mnemonic::Popcnt => {
                let w = self.op_size(ins, 0);
                let v_raw = self.read_op(ins, 1, w);
                let v = self.mask_width(v_raw, w);
                let res = self.b.ins().popcnt(v);
                self.write_op(ins, 0, res, w);
                self.set_logic_flags(v, w);
                self.flag_source = None; // (only ZF comes from the operand)
                let zero = self.b.ins().iconst(types::I8, 0);
                self.b.def_var(self.sf, zero);
                self.b.def_var(self.pf, zero);
                return Ok(false);
            }

            // Conditional moves
            Mnemonic::Cmovo | Mnemonic::Cmovno | Mnemonic::Cmovb | Mnemonic::Cmovae
            | Mnemonic::Cmove | Mnemonic::Cmovne | Mnemonic::Cmovbe | Mnemonic::Cmova
            | Mnemonic::Cmovs | Mnemonic::Cmovns | Mnemonic::Cmovp | Mnemonic::Cmovnp
            | Mnemonic::Cmovl | Mnemonic::Cmovge | Mnemonic::Cmovle | Mnemonic::Cmovg => {
                let cc = Self::mnemonic_cc(m).unwrap();
                let cond = self.eval_cc(cc);
                let w = self.op_size(ins, 0);
                let old = self.read_op(ins, 0, w);
                let src = self.read_op(ins, 1, w);
                let nz = self.b.ins().icmp_imm(IntCC::NotEqual, cond, 0);
                let sel = self.b.ins().select(nz, src, old);
                self.write_op(ins, 0, sel, w);
                return Ok(false);
            }

            // Conditional sets
            Mnemonic::Seto | Mnemonic::Setno | Mnemonic::Setb | Mnemonic::Setae
            | Mnemonic::Sete | Mnemonic::Setne | Mnemonic::Setbe | Mnemonic::Seta
            | Mnemonic::Sets | Mnemonic::Setns | Mnemonic::Setp | Mnemonic::Setnp
            | Mnemonic::Setl | Mnemonic::Setge | Mnemonic::Setle | Mnemonic::Setg => {
                let cc = Self::mnemonic_cc(m).unwrap();
                let cond = self.eval_cc(cc);
                let c64 = self.b.ins().uextend(types::I64, cond);
                self.write_op(ins, 0, c64, 1);
                return Ok(false);
            }

            // Conditional jumps
            Mnemonic::Jo | Mnemonic::Jno | Mnemonic::Jb | Mnemonic::Jae
            | Mnemonic::Je | Mnemonic::Jne | Mnemonic::Jbe | Mnemonic::Ja
            | Mnemonic::Js | Mnemonic::Jns | Mnemonic::Jp | Mnemonic::Jnp
            | Mnemonic::Jl | Mnemonic::Jge | Mnemonic::Jle | Mnemonic::Jg => {
                let cc = Self::mnemonic_cc(m).unwrap();
                let cond = self.eval_cc(cc);
                let taken = self.b.ins().icmp_imm(IntCC::NotEqual, cond, 0);
                let target = ins.near_branch_target();
                self.emit_cond_branch(taken, target, next_pc, pc);
                return Ok(true);
            }

            Mnemonic::Jmp => {
                if matches!(ins.op0_kind(), OpKind::NearBranch64 | OpKind::NearBranch32 | OpKind::NearBranch16) {
                    let target = ins.near_branch_target();
                    if target <= pc {
                        self.emit_poll_backedge();
                    }
                    if let Some(&tb) = self.blocks.get(&target) {
                        self.b.ins().jump(tb, &[]);
                    } else {
                        let tv = self.b.ins().iconst(types::I64, target as i64);
                        self.emit_tail(tv, Some(target), false);
                    }
                } else {
                    let tv = self.read_op(ins, 0, 8);
                    let table = if self.identity_mem { decoded.tables.get(&pc) } else { None };
                    if let Some(t) = table {
                        if t.iter().any(|&x| x <= pc) {
                            self.emit_poll_backedge();
                        }
                        let mut sw = cranelift_frontend::Switch::new();
                        for &x in t {
                            if let Some(&blk) = self.blocks.get(&x) {
                                sw.set_entry(x as u128, blk);
                            }
                        }
                        let other = self.b.create_block();
                        sw.emit(self.b, tv, other);
                        self.b.switch_to_block(other);
                        self.b.seal_block(other);
                        self.b.set_cold_block(other);
                    }
                    self.emit_tail(tv, None, false);
                }
                return Ok(true);
            }

            Mnemonic::Call => {
                if let Some(copy) = decoded.copies.get(&pc) {
                    // The callee is copied here: only its return address is left of the call.
                    let rsp = self.b.use_var(self.regs[4]);
                    let nrsp = self.b.ins().iadd_imm(rsp, -8);
                    let res = self.b.ins().iconst(types::I64, next_pc as i64);
                    self.mem_store(nrsp, res, 8);
                    self.seen_writes |= 1 << 4;
                    self.b.def_var(self.regs[4], nrsp);
                    let blk = self.blocks[copy];
                    self.b.ins().jump(blk, &[]);
                    return Ok(true);
                }
                if matches!(ins.op0_kind(), OpKind::NearBranch64 | OpKind::NearBranch32 | OpKind::NearBranch16) {
                    let t = ins.near_branch_target();
                    let tv = self.b.ins().iconst(types::I64, t as i64);
                    self.emit_call_ex(tv, next_pc, Some(t).filter(|t| (LINK_MIN..LINK_MAX).contains(t)));
                } else {
                    let tv = self.read_op(ins, 0, 8);
                    self.emit_call_ex(tv, next_pc, None);
                }
                return Ok(false);
            }

            Mnemonic::Ret => {
                let rsp = self.b.use_var(self.regs[4]);
                if let Some(back) = decoded.copy_rets.get(&pc) {
                    let nrsp = self.b.ins().iadd_imm(rsp, 8);
                    self.seen_writes |= 1 << 4;
                    self.b.def_var(self.regs[4], nrsp);
                    let blk = self.blocks[back];
                    self.b.ins().jump(blk, &[]);
                    return Ok(true);
                }
                let ra = self.mem_load(rsp, 8);
                let pop_extra = if ins.op_count() == 1 { ins.immediate16() as i64 } else { 0 };
                let nrsp = self.b.ins().iadd_imm(rsp, 8 + pop_extra);
                self.seen_writes |= 1 << 4;
                self.b.def_var(self.regs[4], nrsp);
                self.flush_state_for_call_or_ret();
                self.cst(ra, 128);
                let ok = self.b.ins().iconst(types::I32, SE_OK as i64);
                self.b.ins().return_(&[ok]);
                return Ok(true);
            }

            Mnemonic::Cmpxchg => {
                let w = self.op_size(ins, 0);
                let addr = self.effective_addr(ins);
                let desired = self.read_op(ins, 1, w);
                if self.inline_atomics {
                    let rax = self.b.use_var(self.regs[0]);
                    let expected = self.narrow(rax, w);
                    let new = self.narrow(desired, w);
                    let mf = self.mf_guest();
                    let found = self.b.ins().atomic_cas(mf, addr, expected, new);
                    let old = self.widen(found, w);
                    // The accumulator takes the value found, unless it was the expected one.
                    let next = match w {
                        8 => old,
                        4 => {
                            let same = self.b.ins().icmp(IntCC::Equal, found, expected);
                            self.b.ins().select(same, rax, old)
                        }
                        _ => {
                            let keep = self.b.ins().band_imm(rax, if w == 1 { !0xff } else { !0xffff });
                            self.b.ins().bor(keep, old)
                        }
                    };
                    self.seen_writes |= 1 << 0;
                    self.b.def_var(self.regs[0], next);
                    let acc = self.mask_width(rax, w);
                    let r = self.b.ins().isub(acc, old);
                    self.set_sub_flags(acc, old, r, w, true);
                    return Ok(false);
                }
                self.flush_state_to_cpu();
                let fn_addr = self.helper_ptr(HelperId::LockCmpxchg);
                let sz = self.b.ins().iconst(types::I32, (w | if self.identity_mem { 0x100 } else { 0 }) as i64);
                let call = self.b.ins().call_indirect(self.sig_cmpxchg, fn_addr, &[self.cpu, addr, desired, sz]);
                let ok = self.b.inst_results(call)[0];
                self.load_state_from_cpu();
                let zf8 = self.b.ins().ireduce(types::I8, ok);
                self.b.def_var(self.zf, zf8);
                return Ok(false);
            }
            Mnemonic::Xadd => {
                let w = self.op_size(ins, 0);
                let addr = self.effective_addr(ins);
                let addend = self.read_op(ins, 1, w);
                if self.inline_atomics {
                    let old = self.atomic_rmw(AtomicRmwOp::Add, addr, addend, w);
                    self.write_op(ins, 1, old, w);
                    let sum = self.b.ins().iadd(old, addend);
                    self.set_add_flags(old, addend, sum, w, true);
                    return Ok(false);
                }
                self.flush_state_to_cpu();
                let fn_addr = self.helper_ptr(HelperId::LockXadd);
                let sz = self.b.ins().iconst(types::I32, (w | if self.identity_mem { 0x100 } else { 0 }) as i64);
                let call = self.b.ins().call_indirect(self.sig_xadd, fn_addr, &[self.cpu, addr, addend, sz]);
                let old = self.b.inst_results(call)[0];
                self.load_state_from_cpu();
                self.write_op(ins, 1, old, w);
                let sum = self.b.ins().iadd(old, addend);
                self.set_add_flags(old, addend, sum, w, true);
                return Ok(false);
            }

            Mnemonic::Movsb | Mnemonic::Movsw | Mnemonic::Movsd | Mnemonic::Movsq
            | Mnemonic::Stosb | Mnemonic::Stosw | Mnemonic::Stosd | Mnemonic::Stosq
                if m != Mnemonic::Movsd
                    || (ins.op0_kind() != OpKind::Register && ins.op1_kind() != OpKind::Register) =>
            {
                let (op_id, esz) = match m {
                    Mnemonic::Movsb => (0u32, 1u32),
                    Mnemonic::Movsw => (0, 2),
                    Mnemonic::Movsd => (0, 4),
                    Mnemonic::Movsq => (0, 8),
                    Mnemonic::Stosb => (1, 1),
                    Mnemonic::Stosw => (1, 2),
                    Mnemonic::Stosd => (1, 4),
                    Mnemonic::Stosq => (1, 8),
                    _ => unreachable!(),
                };
                let rep_mode = if ins.has_rep_prefix() || ins.has_repe_prefix() { 1u32 } else { 0u32 };
                let flags = op_id | (rep_mode << 4) | if self.identity_mem { 0x100 } else { 0 };
                self.flush_state_to_cpu();
                let fn_addr = self.helper_ptr(HelperId::RepString);
                let o = self.b.ins().iconst(types::I32, flags as i64);
                let s = self.b.ins().iconst(types::I32, esz as i64);
                self.b.ins().call_indirect(self.sig_rep, fn_addr, &[self.cpu, o, s]);
                self.load_state_from_cpu();
                return Ok(false);
            }

            Mnemonic::Cpuid => {
                self.flush_state_to_cpu();
                let fn_addr = self.helper_ptr(HelperId::Cpuid);
                self.b.ins().call_indirect(self.sig_cpu_i32, fn_addr, &[self.cpu]);
                self.load_state_from_cpu();
                return Ok(false);
            }
            Mnemonic::Xgetbv => {
                self.flush_state_to_cpu();
                let fn_addr = self.helper_ptr(HelperId::Xgetbv);
                self.b.ins().call_indirect(self.sig_cpu_i32, fn_addr, &[self.cpu]);
                self.load_state_from_cpu();
                return Ok(false);
            }

            // Core SSE/SSE2 moves & logic (native 128-bit SIMD / ARM64 NEON Q-register ops)
            Mnemonic::Movaps | Mnemonic::Movups | Mnemonic::Movdqa | Mnemonic::Movdqu
            | Mnemonic::Movapd | Mnemonic::Movupd => {
                match (ins.op0_kind(), ins.op1_kind()) {
                    (OpKind::Register, OpKind::Register) => {
                        let d = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                        let s = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                        let v = self.cld(types::I64X2, s);
                        self.cst(v, d);
                    }
                    (OpKind::Register, OpKind::Memory) => {
                        let d_idx = xmm_index(ins.op0_register()).unwrap();
                        let a = self.effective_addr(ins);
                        if self.identity_mem {
                            let mf = self.mf_guest();
                            let v = self.b.ins().load(types::I64X2, mf, a, 0);
                            let d = Self::xmm_offset(d_idx);
                            self.cst(v, d);
                        } else {
                            let fn_addr = self.helper_ptr(HelperId::LoadXmm);
                            let idx = self.b.ins().iconst(types::I32, d_idx as i64);
                            let sz = self.b.ins().iconst(types::I32, 16);
                            self.b.ins().call_indirect(self.sig_load_xmm, fn_addr, &[self.cpu, a, idx, sz]);
                        }
                    }
                    (OpKind::Memory, OpKind::Register) => {
                        let s_idx = xmm_index(ins.op1_register()).unwrap();
                        let a = self.effective_addr(ins);
                        if self.identity_mem {
                            let s = Self::xmm_offset(s_idx);
                            let v = self.cld(types::I64X2, s);
                            let mf = self.mf_guest();
                            self.b.ins().store(mf, v, a, 0);
                        } else {
                            let fn_addr = self.helper_ptr(HelperId::StoreXmm);
                            let idx = self.b.ins().iconst(types::I32, s_idx as i64);
                            let sz = self.b.ins().iconst(types::I32, 16);
                            self.b.ins().call_indirect(self.sig_store_xmm, fn_addr, &[self.cpu, a, idx, sz]);
                        }
                    }
                    _ => {}
                }
                return Ok(false);
            }

            Mnemonic::Xorps | Mnemonic::Xorpd | Mnemonic::Pxor
            | Mnemonic::Orps | Mnemonic::Orpd | Mnemonic::Por
            | Mnemonic::Andps | Mnemonic::Andpd | Mnemonic::Pand => {
                let d_idx = xmm_index(ins.op0_register()).unwrap();
                let d_off = Self::xmm_offset(d_idx);
                // Zero-load fast path for `xorps xmmN, xmmN` / `pxor xmmN, xmmN` idiom.
                if matches!(m, Mnemonic::Xorps | Mnemonic::Xorpd | Mnemonic::Pxor)
                    && ins.op1_kind() == OpKind::Register
                    && xmm_index(ins.op1_register()) == Some(d_idx)
                {
                    let z64 = self.b.ins().iconst(types::I64, 0);
                    let zv = self.b.ins().splat(types::I64X2, z64);
                    self.cst(zv, d_off);
                    return Ok(false);
                }
                let dv = self.cld(types::I64X2, d_off);
                let sv = self.load_xmm_v128(ins, 1, types::I64X2);
                let rv = match m {
                    Mnemonic::Xorps | Mnemonic::Xorpd | Mnemonic::Pxor => self.b.ins().bxor(dv, sv),
                    Mnemonic::Orps | Mnemonic::Orpd | Mnemonic::Por => self.b.ins().bor(dv, sv),
                    _ => self.b.ins().band(dv, sv),
                };
                self.cst(rv, d_off);
                return Ok(false);
            }

            Mnemonic::Movss | Mnemonic::Movsd | Mnemonic::Movq | Mnemonic::Movd => {
                let is_64 = matches!(m, Mnemonic::Movsd | Mnemonic::Movq);
                let sz = if is_64 { 8 } else { 4 };
                match (ins.op0_kind(), ins.op1_kind()) {
                    (OpKind::Register, OpKind::Register) => {
                        let r0 = ins.op0_register();
                        let r1 = ins.op1_register();
                        match (xmm_index(r0), xmm_index(r1)) {
                            (Some(d), Some(s)) => {
                                let d_off = Self::xmm_offset(d);
                                let s_off = Self::xmm_offset(s);
                                if is_64 {
                                    let v = self.cld(types::I64, s_off);
                                    self.cst(v, d_off);
                                    if m == Mnemonic::Movq {
                                        let z = self.b.ins().iconst(types::I64, 0);
                                        self.cst(z, d_off + 8);
                                    }
                                } else {
                                    let v = self.cld(types::I32, s_off);
                                    self.cst(v, d_off);
                                }
                            }
                            (Some(d), None) => {
                                // movd/movq xmm, gpr
                                let v = self.read_gpr(r1);
                                let d_off = Self::xmm_offset(d);
                                let z = self.b.ins().iconst(types::I64, 0);
                                let lo = if is_64 { v } else { self.b.ins().band_imm(v, 0xffff_ffff) };
                                self.cst(z, d_off + 8);
                                self.cst(lo, d_off);
                            }
                            (None, Some(s)) => {
                                // movd/movq gpr, xmm
                                let s_off = Self::xmm_offset(s);
                                let v = if is_64 {
                                    self.cld(types::I64, s_off)
                                } else {
                                    let v32 = self.cld(types::I32, s_off);
                                    self.b.ins().uextend(types::I64, v32)
                                };
                                self.write_gpr(r0, v);
                            }
                            _ => {}
                        }
                    }
                    (OpKind::Register, OpKind::Memory) => {
                        let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                        let a = self.effective_addr(ins);
                        let v = self.mem_load(a, sz);
                        let z = self.b.ins().iconst(types::I64, 0);
                        self.cst(z, d_off + 8);
                        self.cst(v, d_off);
                    }
                    (OpKind::Memory, OpKind::Register) => {
                        let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                        let a = self.effective_addr(ins);
                        let v = if is_64 {
                            self.cld(types::I64, s_off)
                        } else {
                            let v32 = self.cld(types::I32, s_off);
                            self.b.ins().uextend(types::I64, v32)
                        };
                        self.mem_store(a, v, sz);
                    }
                    _ => {}
                }
                return Ok(false);
            }

            Mnemonic::Addss | Mnemonic::Subss | Mnemonic::Mulss | Mnemonic::Divss | Mnemonic::Sqrtss
            | Mnemonic::Addsd | Mnemonic::Subsd | Mnemonic::Mulsd | Mnemonic::Divsd | Mnemonic::Sqrtsd => {
                let is_f64 = matches!(
                    m,
                    Mnemonic::Addsd | Mnemonic::Subsd | Mnemonic::Mulsd | Mnemonic::Divsd | Mnemonic::Sqrtsd
                );
                let fty = if is_f64 { types::F64 } else { types::F32 };
                let sz = if is_f64 { 8 } else { 4 };
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let a = self.cld(fty, d_off);
                let b_val = if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    self.cld(fty, s_off)
                } else {
                    let addr = self.effective_addr(ins);
                    let raw = self.mem_load(addr, sz);
                    if is_f64 {
                        self.b.ins().bitcast(types::F64, MachMemFlags::new(), raw)
                    } else {
                        let r32 = self.b.ins().ireduce(types::I32, raw);
                        self.b.ins().bitcast(types::F32, MachMemFlags::new(), r32)
                    }
                };
                let res = match m {
                    Mnemonic::Addss | Mnemonic::Addsd => self.b.ins().fadd(a, b_val),
                    Mnemonic::Subss | Mnemonic::Subsd => self.b.ins().fsub(a, b_val),
                    Mnemonic::Mulss | Mnemonic::Mulsd => self.b.ins().fmul(a, b_val),
                    Mnemonic::Divss | Mnemonic::Divsd => self.b.ins().fdiv(a, b_val),
                    Mnemonic::Sqrtss | Mnemonic::Sqrtsd => self.b.ins().sqrt(b_val),
                    _ => unreachable!(),
                };
                self.cst(res, d_off);
                return Ok(false);
            }

            Mnemonic::Ucomiss | Mnemonic::Comiss | Mnemonic::Ucomisd | Mnemonic::Comisd => {
                let is_f64 = matches!(m, Mnemonic::Ucomisd | Mnemonic::Comisd);
                let fty = if is_f64 { types::F64 } else { types::F32 };
                let sz = if is_f64 { 8 } else { 4 };
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let a = self.cld(fty, d_off);
                let b_val = if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    self.cld(fty, s_off)
                } else {
                    let addr = self.effective_addr(ins);
                    let raw = self.mem_load(addr, sz);
                    if is_f64 {
                        self.b.ins().bitcast(types::F64, MachMemFlags::new(), raw)
                    } else {
                        let r32 = self.b.ins().ireduce(types::I32, raw);
                        self.b.ins().bitcast(types::F32, MachMemFlags::new(), r32)
                    }
                };
                self.flag_source = Some(FlagSource::Float { a, b: b_val });
                self.flag_source_set = true;
                let live = self.cur_live_flags;
                if live != 0 {
                    let unord = self.b.ins().fcmp(FloatCC::Unordered, a, b_val);
                    if (live & RflagsBits::ZF) != 0 {
                        let eq = self.b.ins().fcmp(FloatCC::Equal, a, b_val);
                        let zf8 = self.b.ins().bor(eq, unord);
                        self.b.def_var(self.zf, zf8);
                    }
                    if (live & RflagsBits::CF) != 0 {
                        let lt = self.b.ins().fcmp(FloatCC::LessThan, a, b_val);
                        let cf8 = self.b.ins().bor(lt, unord);
                        self.b.def_var(self.cf, cf8);
                    }
                    if (live & RflagsBits::PF) != 0 {
                        self.b.def_var(self.pf, unord);
                    }
                    if (live & (RflagsBits::SF | RflagsBits::OF | RflagsBits::AF)) != 0 {
                        let zero = self.b.ins().iconst(types::I8, 0);
                        if (live & RflagsBits::SF) != 0 { self.b.def_var(self.sf, zero); }
                        if (live & RflagsBits::OF) != 0 { self.b.def_var(self.of, zero); }
                        if (live & RflagsBits::AF) != 0 { self.b.def_var(self.af, zero); }
                    }
                }
                return Ok(false);
            }

            Mnemonic::Cvtsi2ss | Mnemonic::Cvtsi2sd => {
                let is_f64 = m == Mnemonic::Cvtsi2sd;
                let sw = self.op_size(ins, 1);
                let v = self.read_op(ins, 1, sw);
                let sv = self.sign_extend_from(v, sw);
                let f = self.b.ins().fcvt_from_sint(if is_f64 { types::F64 } else { types::F32 }, sv);
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                self.cst(f, d_off);
                return Ok(false);
            }
            Mnemonic::Cvttss2si | Mnemonic::Cvttsd2si | Mnemonic::Cvtss2si | Mnemonic::Cvtsd2si => {
                let is_f64 = matches!(m, Mnemonic::Cvttsd2si | Mnemonic::Cvtsd2si);
                let is_round = matches!(m, Mnemonic::Cvtss2si | Mnemonic::Cvtsd2si);
                let fty = if is_f64 { types::F64 } else { types::F32 };
                let sz = if is_f64 { 8 } else { 4 };
                let fv = if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    self.cld(fty, s_off)
                } else {
                    let addr = self.effective_addr(ins);
                    let raw = self.mem_load(addr, sz);
                    if is_f64 {
                        self.b.ins().bitcast(types::F64, MachMemFlags::new(), raw)
                    } else {
                        let r32 = self.b.ins().ireduce(types::I32, raw);
                        self.b.ins().bitcast(types::F32, MachMemFlags::new(), r32)
                    }
                };
                let fv = if is_round { self.b.ins().nearest(fv) } else { fv };
                let dw = self.op_size(ins, 0);
                let iv = if dw == 8 {
                    self.float_to_int(fv, types::I64)
                } else {
                    let i32v = self.float_to_int(fv, types::I32);
                    self.b.ins().uextend(types::I64, i32v)
                };
                self.write_op(ins, 0, iv, dw);
                return Ok(false);
            }
            Mnemonic::Cvtss2sd | Mnemonic::Cvtsd2ss => {
                let to_f64 = m == Mnemonic::Cvtss2sd;
                let src_ty = if to_f64 { types::F32 } else { types::F64 };
                let src_sz = if to_f64 { 4 } else { 8 };
                let fv = if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    self.cld(src_ty, s_off)
                } else {
                    let addr = self.effective_addr(ins);
                    let raw = self.mem_load(addr, src_sz);
                    if to_f64 {
                        let r32 = self.b.ins().ireduce(types::I32, raw);
                        self.b.ins().bitcast(types::F32, MachMemFlags::new(), r32)
                    } else {
                        self.b.ins().bitcast(types::F64, MachMemFlags::new(), raw)
                    }
                };
                let out = if to_f64 {
                    self.b.ins().fpromote(types::F64, fv)
                } else {
                    self.b.ins().fdemote(types::F32, fv)
                };
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                self.cst(out, d_off);
                return Ok(false);
            }

            Mnemonic::Int3 => {
                return Ok(false);
            }
            Mnemonic::Ud2 => {
                self.flush_state_to_cpu();
                let rip_v = self.b.ins().iconst(types::I64, pc as i64);
                self.cst(rip_v, 128);
                let err_v = self.b.ins().iconst(types::I32, SE_TRAP as i64);
                self.cst(err_v, 440);
                self.b.ins().return_(&[err_v]);
                return Ok(true);
            }

            Mnemonic::Cvtps2pd => {
                let (f0, f1) = if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    (
                        self.cld(types::F32, s_off),
                        self.cld(types::F32, s_off + 4),
                    )
                } else {
                    let a = self.effective_addr(ins);
                    let raw = self.mem_load(a, 8);
                    let lo32 = self.b.ins().ireduce(types::I32, raw);
                    let hi_sh = self.b.ins().ushr_imm(raw, 32);
                    let hi32 = self.b.ins().ireduce(types::I32, hi_sh);
                    (
                        self.b.ins().bitcast(types::F32, MachMemFlags::new(), lo32),
                        self.b.ins().bitcast(types::F32, MachMemFlags::new(), hi32),
                    )
                };
                let d0 = self.b.ins().fpromote(types::F64, f0);
                let d1 = self.b.ins().fpromote(types::F64, f1);
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                self.cst(d1, d_off + 8);
                self.cst(d0, d_off);
                return Ok(false);
            }

            Mnemonic::Cvtpd2ps => {
                let (d0, d1) = if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    (
                        self.cld(types::F64, s_off),
                        self.cld(types::F64, s_off + 8),
                    )
                } else {
                    let a = self.effective_addr(ins);
                    let a8 = self.b.ins().iadd_imm(a, 8);
                    let r0 = self.mem_load(a, 8);
                    let r1 = self.mem_load(a8, 8);
                    (
                        self.b.ins().bitcast(types::F64, MachMemFlags::new(), r0),
                        self.b.ins().bitcast(types::F64, MachMemFlags::new(), r1),
                    )
                };
                let f0 = self.b.ins().fdemote(types::F32, d0);
                let f1 = self.b.ins().fdemote(types::F32, d1);
                let z = self.b.ins().iconst(types::I64, 0);
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                self.cst(f0, d_off);
                self.cst(f1, d_off + 4);
                self.cst(z, d_off + 8);
                return Ok(false);
            }

            Mnemonic::Minss | Mnemonic::Maxss | Mnemonic::Minsd | Mnemonic::Maxsd => {
                let is_f64 = matches!(m, Mnemonic::Minsd | Mnemonic::Maxsd);
                let fty = if is_f64 { types::F64 } else { types::F32 };
                let sz = if is_f64 { 8 } else { 4 };
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let a = self.cld(fty, d_off);
                let b_val = if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    self.cld(fty, s_off)
                } else {
                    let addr = self.effective_addr(ins);
                    let raw = self.mem_load(addr, sz);
                    if is_f64 {
                        self.b.ins().bitcast(types::F64, MachMemFlags::new(), raw)
                    } else {
                        let r32 = self.b.ins().ireduce(types::I32, raw);
                        self.b.ins().bitcast(types::F32, MachMemFlags::new(), r32)
                    }
                };
                // x86 MINSS/MAXSS semantics: if either is NaN or equal, return rhs (b_val).
                let cond = if matches!(m, Mnemonic::Minss | Mnemonic::Minsd) {
                    self.b.ins().fcmp(FloatCC::LessThan, a, b_val)
                } else {
                    self.b.ins().fcmp(FloatCC::GreaterThan, a, b_val)
                };
                let res = self.b.ins().select(cond, a, b_val);
                self.cst(res, d_off);
                return Ok(false);
            }

            Mnemonic::Andnps | Mnemonic::Andnpd | Mnemonic::Pandn => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let dv = self.cld(types::I64X2, d_off);
                let sv = self.load_xmm_v128(ins, 1, types::I64X2);
                let rv = self.b.ins().band_not(sv, dv);
                self.cst(rv, d_off);
                return Ok(false);
            }

            Mnemonic::Addps | Mnemonic::Subps | Mnemonic::Mulps | Mnemonic::Divps | Mnemonic::Sqrtps => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let bv = self.load_xmm_v128(ins, 1, types::F32X4);
                let rv = if m == Mnemonic::Sqrtps {
                    self.b.ins().sqrt(bv)
                } else {
                    let av = self.cld(types::F32X4, d_off);
                    match m {
                        Mnemonic::Addps => self.b.ins().fadd(av, bv),
                        Mnemonic::Subps => self.b.ins().fsub(av, bv),
                        Mnemonic::Mulps => self.b.ins().fmul(av, bv),
                        Mnemonic::Divps => self.b.ins().fdiv(av, bv),
                        _ => unreachable!(),
                    }
                };
                self.cst(rv, d_off);
                return Ok(false);
            }

            Mnemonic::Shufps => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let imm = ins.immediate8();
                let mut a_lanes = [self.b.ins().iconst(types::I32, 0); 4];
                let mut b_lanes = [self.b.ins().iconst(types::I32, 0); 4];
                for lane in 0..4 {
                    a_lanes[lane] = self.cld(types::I32, d_off + (lane as i32) * 4);
                }
                if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    for lane in 0..4 {
                        b_lanes[lane] = self.cld(types::I32, s_off + (lane as i32) * 4);
                    }
                } else {
                    let addr = self.effective_addr(ins);
                    for lane in 0..4 {
                        let la = if lane == 0 { addr } else { self.b.ins().iadd_imm(addr, (lane * 4) as i64) };
                        let raw = self.mem_load(la, 4);
                        b_lanes[lane] = self.b.ins().ireduce(types::I32, raw);
                    }
                }
                let r0 = a_lanes[(imm & 3) as usize];
                let r1 = a_lanes[((imm >> 2) & 3) as usize];
                let r2 = b_lanes[((imm >> 4) & 3) as usize];
                let r3 = b_lanes[((imm >> 6) & 3) as usize];
                self.cst(r0, d_off);
                self.cst(r1, d_off + 4);
                self.cst(r2, d_off + 8);
                self.cst(r3, d_off + 12);
                return Ok(false);
            }

            Mnemonic::Pshufd => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let imm = ins.immediate8();
                let mut s_lanes = [self.b.ins().iconst(types::I32, 0); 4];
                if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    for lane in 0..4 {
                        s_lanes[lane] = self.cld(types::I32, s_off + (lane as i32) * 4);
                    }
                } else {
                    let addr = self.effective_addr(ins);
                    for lane in 0..4 {
                        let la = if lane == 0 { addr } else { self.b.ins().iadd_imm(addr, (lane * 4) as i64) };
                        let raw = self.mem_load(la, 4);
                        s_lanes[lane] = self.b.ins().ireduce(types::I32, raw);
                    }
                }
                for lane in 0..4 {
                    let sel = ((imm >> (lane * 2)) & 3) as usize;
                    self.cst(s_lanes[sel], d_off + (lane as i32) * 4);
                }
                return Ok(false);
            }

            Mnemonic::Cvtdq2ps | Mnemonic::Cvttps2dq | Mnemonic::Cvtps2dq => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let src_base = if ins.op1_kind() == OpKind::Memory {
                    Some(self.effective_addr(ins))
                } else {
                    Option::None
                };
                let s_off = if ins.op1_kind() == OpKind::Register {
                    Self::xmm_offset(xmm_index(ins.op1_register()).unwrap())
                } else {
                    0
                };
                for lane in 0..4 {
                    let loff = lane * 4;
                    if m == Mnemonic::Cvtdq2ps {
                        let iv = if let Some(addr) = src_base {
                            let la = if loff == 0 { addr } else { self.b.ins().iadd_imm(addr, loff as i64) };
                            let raw = self.mem_load(la, 4);
                            self.b.ins().ireduce(types::I32, raw)
                        } else {
                            self.cld(types::I32, s_off + loff)
                        };
                        let fv = self.b.ins().fcvt_from_sint(types::F32, iv);
                        self.cst(fv, d_off + loff);
                    } else {
                        let fv = if let Some(addr) = src_base {
                            let la = if loff == 0 { addr } else { self.b.ins().iadd_imm(addr, loff as i64) };
                            let raw = self.mem_load(la, 4);
                            let r32 = self.b.ins().ireduce(types::I32, raw);
                            self.b.ins().bitcast(types::F32, MachMemFlags::new(), r32)
                        } else {
                            self.cld(types::F32, s_off + loff)
                        };
                        let fv2 = if m == Mnemonic::Cvtps2dq { self.b.ins().nearest(fv) } else { fv };
                        let iv = self.float_to_int(fv2, types::I32);
                        self.cst(iv, d_off + loff);
                    }
                }
                return Ok(false);
            }

            Mnemonic::Cvtdq2pd => {
                let (i0, i1) = if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    (
                        self.cld(types::I32, s_off),
                        self.cld(types::I32, s_off + 4),
                    )
                } else {
                    let a = self.effective_addr(ins);
                    let raw = self.mem_load(a, 8);
                    let lo32 = self.b.ins().ireduce(types::I32, raw);
                    let hi_sh = self.b.ins().ushr_imm(raw, 32);
                    let hi32 = self.b.ins().ireduce(types::I32, hi_sh);
                    (lo32, hi32)
                };
                let d0 = self.b.ins().fcvt_from_sint(types::F64, i0);
                let d1 = self.b.ins().fcvt_from_sint(types::F64, i1);
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                self.cst(d1, d_off + 8);
                self.cst(d0, d_off);
                return Ok(false);
            }

            Mnemonic::Unpcklps | Mnemonic::Punpckldq | Mnemonic::Unpckhps | Mnemonic::Punpckhdq => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let hi = matches!(m, Mnemonic::Unpckhps | Mnemonic::Punpckhdq);
                let base_lane = if hi { 2i32 } else { 0i32 };
                let a0 = self.cld(types::I32, d_off + base_lane * 4);
                let a1 = self.cld(types::I32, d_off + (base_lane + 1) * 4);
                let (b0, b1) = if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    (
                        self.cld(types::I32, s_off + base_lane * 4),
                        self.cld(types::I32, s_off + (base_lane + 1) * 4),
                    )
                } else {
                    let addr = self.effective_addr(ins);
                    let a_off = if hi { self.b.ins().iadd_imm(addr, 8) } else { addr };
                    let raw = self.mem_load(a_off, 8);
                    let lo32 = self.b.ins().ireduce(types::I32, raw);
                    let hi_sh = self.b.ins().ushr_imm(raw, 32);
                    let hi32 = self.b.ins().ireduce(types::I32, hi_sh);
                    (lo32, hi32)
                };
                self.cst(a0, d_off);
                self.cst(b0, d_off + 4);
                self.cst(a1, d_off + 8);
                self.cst(b1, d_off + 12);
                return Ok(false);
            }

            Mnemonic::Movlhps | Mnemonic::Movhlps | Mnemonic::Punpcklqdq | Mnemonic::Punpckhqdq
            | Mnemonic::Unpcklpd | Mnemonic::Unpckhpd => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let (s_lo, s_hi) = if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    (
                        self.cld(types::I64, s_off),
                        self.cld(types::I64, s_off + 8),
                    )
                } else {
                    let addr = self.effective_addr(ins);
                    let a8 = self.b.ins().iadd_imm(addr, 8);
                    (self.mem_load(addr, 8), self.mem_load(a8, 8))
                };
                match m {
                    Mnemonic::Movlhps | Mnemonic::Punpcklqdq | Mnemonic::Unpcklpd => {
                        self.cst(s_lo, d_off + 8);
                    }
                    Mnemonic::Movhlps => {
                        self.cst(s_hi, d_off);
                    }
                    Mnemonic::Punpckhqdq | Mnemonic::Unpckhpd => {
                        let d_hi = self.cld(types::I64, d_off + 8);
                        self.cst(s_hi, d_off + 8);
                        self.cst(d_hi, d_off);
                    }
                    _ => unreachable!(),
                }
                return Ok(false);
            }

            Mnemonic::Movmskps | Mnemonic::Movmskpd => {
                let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                let mut mask = self.b.ins().iconst(types::I64, 0);
                if m == Mnemonic::Movmskps {
                    for lane in 0..4 {
                        let w = self.cld(types::I32, s_off + lane * 4);
                        let w64 = self.b.ins().uextend(types::I64, w);
                        let sign = self.b.ins().ushr_imm(w64, 31);
                        let bit = if lane == 0 { sign } else { self.b.ins().ishl_imm(sign, lane as i64) };
                        mask = self.b.ins().bor(mask, bit);
                    }
                } else {
                    for lane in 0..2 {
                        let q = self.cld(types::I64, s_off + lane * 8);
                        let sign = self.b.ins().ushr_imm(q, 63);
                        let bit = if lane == 0 { sign } else { self.b.ins().ishl_imm(sign, lane as i64) };
                        mask = self.b.ins().bor(mask, bit);
                    }
                }
                self.write_op(ins, 0, mask, self.op_size(ins, 0));
                return Ok(false);
            }

            Mnemonic::Pmovmskb => {
                let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                let mut mask = self.b.ins().iconst(types::I64, 0);
                for lane in 0..16 {
                    let b = self.cld(types::I8, s_off + lane);
                    let b64 = self.b.ins().uextend(types::I64, b);
                    let sign = self.b.ins().ushr_imm(b64, 7);
                    let bit = if lane == 0 { sign } else { self.b.ins().ishl_imm(sign, lane as i64) };
                    mask = self.b.ins().bor(mask, bit);
                }
                self.write_op(ins, 0, mask, self.op_size(ins, 0));
                return Ok(false);
            }

            Mnemonic::Movhps | Mnemonic::Movlps | Mnemonic::Movhpd | Mnemonic::Movlpd => {
                let hi = matches!(m, Mnemonic::Movhps | Mnemonic::Movhpd);
                let lane_off = if hi { 8 } else { 0 };
                match (ins.op0_kind(), ins.op1_kind()) {
                    (OpKind::Register, OpKind::Memory) => {
                        let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                        let a = self.effective_addr(ins);
                        let v = self.mem_load(a, 8);
                        self.cst(v, d_off + lane_off);
                    }
                    (OpKind::Memory, OpKind::Register) => {
                        let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                        let a = self.effective_addr(ins);
                        let v = self.cld(types::I64, s_off + lane_off);
                        self.mem_store(a, v, 8);
                    }
                    _ => {}
                }
                return Ok(false);
            }

            Mnemonic::Pcmpeqb | Mnemonic::Pcmpeqw | Mnemonic::Pcmpeqd
            | Mnemonic::Paddb | Mnemonic::Paddw | Mnemonic::Paddd | Mnemonic::Paddq
            | Mnemonic::Psubb | Mnemonic::Psubw | Mnemonic::Psubd | Mnemonic::Psubq => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let vty = match m {
                    Mnemonic::Pcmpeqb | Mnemonic::Paddb | Mnemonic::Psubb => types::I8X16,
                    Mnemonic::Pcmpeqw | Mnemonic::Paddw | Mnemonic::Psubw => types::I16X8,
                    Mnemonic::Pcmpeqd | Mnemonic::Paddd | Mnemonic::Psubd => types::I32X4,
                    _ => types::I64X2,
                };
                let av = self.cld(vty, d_off);
                let bv = self.load_xmm_v128(ins, 1, vty);
                let rv = match m {
                    Mnemonic::Pcmpeqb | Mnemonic::Pcmpeqw | Mnemonic::Pcmpeqd => {
                        self.b.ins().icmp(IntCC::Equal, av, bv)
                    }
                    Mnemonic::Paddb | Mnemonic::Paddw | Mnemonic::Paddd | Mnemonic::Paddq => {
                        self.b.ins().iadd(av, bv)
                    }
                    _ => self.b.ins().isub(av, bv),
                };
                self.cst(rv, d_off);
                return Ok(false);
            }

            Mnemonic::Rdtsc => {
                let s = self.cld(types::I64, 424);
                let s = if self.identity_mem {
                    let ns = self.b.ins().iadd_imm(s, 1);
                    self.cst(ns, 424);
                    ns
                } else {
                    s
                };
                let lo = self.b.ins().band_imm(s, 0xffff_ffff);
                let hi = self.b.ins().ushr_imm(s, 32);
                self.seen_writes |= 1 << 0;
                self.b.def_var(self.regs[0], lo);
                self.seen_writes |= 1 << 2;
                self.b.def_var(self.regs[2], hi);
                return Ok(false);
            }

            Mnemonic::Pcmpgtb | Mnemonic::Pcmpgtw | Mnemonic::Pcmpgtd => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let vty = match m {
                    Mnemonic::Pcmpgtb => types::I8X16,
                    Mnemonic::Pcmpgtw => types::I16X8,
                    _ => types::I32X4,
                };
                let av = self.cld(vty, d_off);
                let bv = self.load_xmm_v128(ins, 1, vty);
                let rv = self.b.ins().icmp(IntCC::SignedGreaterThan, av, bv);
                self.cst(rv, d_off);
                return Ok(false);
            }

            Mnemonic::Psllw | Mnemonic::Pslld | Mnemonic::Psllq
            | Mnemonic::Psrlw | Mnemonic::Psrld | Mnemonic::Psrlq
            | Mnemonic::Psraw | Mnemonic::Psrad => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let (lane_ty, lane_sz, lanes, bits) = match m {
                    Mnemonic::Psllw | Mnemonic::Psrlw | Mnemonic::Psraw => (types::I16, 2i32, 8i32, 16u64),
                    Mnemonic::Pslld | Mnemonic::Psrld | Mnemonic::Psrad => (types::I32, 4, 4, 32),
                    _ => (types::I64, 8, 2, 64),
                };
                let cnt = if ins.op1_kind() == OpKind::Immediate8 {
                    self.b.ins().iconst(types::I64, ins.immediate8() as i64)
                } else if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    self.cld(types::I64, s_off)
                } else {
                    let a = self.effective_addr(ins);
                    self.mem_load(a, 8)
                };
                let is_arith = matches!(m, Mnemonic::Psraw | Mnemonic::Psrad);
                let ge_bits = self.b.ins().icmp_imm(IntCC::UnsignedGreaterThanOrEqual, cnt, bits as i64);
                let max_amt = self.b.ins().iconst(types::I64, (bits - 1) as i64);
                let safe_cnt = self.b.ins().select(ge_bits, max_amt, cnt);
                let zero = self.b.ins().iconst(lane_ty, 0);
                for lane in 0..lanes {
                    let loff = lane * lane_sz;
                    let a = self.cld(lane_ty, d_off + loff);
                    let shifted = match m {
                        Mnemonic::Psllw | Mnemonic::Pslld | Mnemonic::Psllq => self.b.ins().ishl(a, safe_cnt),
                        Mnemonic::Psrlw | Mnemonic::Psrld | Mnemonic::Psrlq => self.b.ins().ushr(a, safe_cnt),
                        _ => self.b.ins().sshr(a, safe_cnt),
                    };
                    let res = if is_arith { shifted } else { self.b.ins().select(ge_bits, zero, shifted) };
                    self.cst(res, d_off + loff);
                }
                return Ok(false);
            }

            Mnemonic::Addpd | Mnemonic::Subpd | Mnemonic::Mulpd | Mnemonic::Divpd | Mnemonic::Sqrtpd => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let bv = self.load_xmm_v128(ins, 1, types::F64X2);
                let rv = if m == Mnemonic::Sqrtpd {
                    self.b.ins().sqrt(bv)
                } else {
                    let av = self.cld(types::F64X2, d_off);
                    match m {
                        Mnemonic::Addpd => self.b.ins().fadd(av, bv),
                        Mnemonic::Subpd => self.b.ins().fsub(av, bv),
                        Mnemonic::Mulpd => self.b.ins().fmul(av, bv),
                        Mnemonic::Divpd => self.b.ins().fdiv(av, bv),
                        _ => unreachable!(),
                    }
                };
                self.cst(rv, d_off);
                return Ok(false);
            }

            Mnemonic::Pinsrw | Mnemonic::Pinsrd => {
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                let is_d = m == Mnemonic::Pinsrd;
                let imm = (ins.immediate8() & if is_d { 3 } else { 7 }) as i32;
                let w = if is_d { 4 } else { 2 };
                let val = self.read_op(ins, 1, w);
                if is_d {
                    let v32 = self.b.ins().ireduce(types::I32, val);
                    self.cst(v32, d_off + imm * 4);
                } else {
                    let v16 = self.b.ins().ireduce(types::I16, val);
                    self.cst(v16, d_off + imm * 2);
                }
                return Ok(false);
            }

            Mnemonic::Pextrw | Mnemonic::Pextrd => {
                let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                let is_d = m == Mnemonic::Pextrd;
                let imm = (ins.immediate8() & if is_d { 3 } else { 7 }) as i32;
                let val = if is_d {
                    let v32 = self.cld(types::I32, s_off + imm * 4);
                    self.b.ins().uextend(types::I64, v32)
                } else {
                    let v16 = self.cld(types::I16, s_off + imm * 2);
                    self.b.ins().uextend(types::I64, v16)
                };
                self.write_op(ins, 0, val, self.op_size(ins, 0));
                return Ok(false);
            }

            Mnemonic::Cvttpd2dq | Mnemonic::Cvtpd2dq => {
                let (d0, d1) = if ins.op1_kind() == OpKind::Register {
                    let s_off = Self::xmm_offset(xmm_index(ins.op1_register()).unwrap());
                    (
                        self.cld(types::F64, s_off),
                        self.cld(types::F64, s_off + 8),
                    )
                } else {
                    let a = self.effective_addr(ins);
                    let a8 = self.b.ins().iadd_imm(a, 8);
                    let r0 = self.mem_load(a, 8);
                    let r1 = self.mem_load(a8, 8);
                    (
                        self.b.ins().bitcast(types::F64, MachMemFlags::new(), r0),
                        self.b.ins().bitcast(types::F64, MachMemFlags::new(), r1),
                    )
                };
                let (d0, d1) = if m == Mnemonic::Cvtpd2dq {
                    (self.b.ins().nearest(d0), self.b.ins().nearest(d1))
                } else {
                    (d0, d1)
                };
                let i0 = self.float_to_int(d0, types::I32);
                let i1 = self.float_to_int(d1, types::I32);
                let z = self.b.ins().iconst(types::I64, 0);
                let d_off = Self::xmm_offset(xmm_index(ins.op0_register()).unwrap());
                self.cst(i0, d_off);
                self.cst(i1, d_off + 4);
                self.cst(z, d_off + 8);
                return Ok(false);
            }

            Mnemonic::Stmxcsr => {
                let mx = self.cld(types::I32, 500);
                let mx64 = self.b.ins().uextend(types::I64, mx);
                self.write_op(ins, 0, mx64, 4);
                return Ok(false);
            }
            Mnemonic::Ldmxcsr => {
                let mx64 = self.read_op(ins, 0, 4);
                let mx32 = self.b.ins().ireduce(types::I32, mx64);
                self.cst(mx32, 500);
                return Ok(false);
            }
            Mnemonic::Fnstcw | Mnemonic::Fstcw => {
                let cw = self.b.ins().iconst(types::I64, 0x027F);
                self.write_op(ins, 0, cw, 2);
                return Ok(false);
            }
            Mnemonic::Fnstsw | Mnemonic::Fstsw => {
                let sw = self.b.ins().iconst(types::I64, 0);
                self.write_op(ins, 0, sw, 2);
                return Ok(false);
            }
            Mnemonic::Fldcw | Mnemonic::Fnclex | Mnemonic::Fclex | Mnemonic::Wait | Mnemonic::Fninit | Mnemonic::Finit | Mnemonic::Emms => {
                return Ok(false);
            }

            _ => {
                if let Some(ended) = self.lower_ext_insn(ins)? {
                    return Ok(ended);
                }
                self.emit_unsupported(ins)
            }
        }
    }

    /// Fail-closed runtime stop with exact PC & mnemonic ID (no silent miscompilation).
    fn emit_unsupported(&mut self, ins: &Instruction) -> Result<bool, String> {
        let pc = ins.ip();
        let m = ins.mnemonic();
        if std::env::var_os("NINAH_JIT_VERBOSE").is_some() {
            let mut fmt = IntelFormatter::new();
            let mut text = String::new();
            fmt.format(ins, &mut text);
            eprintln!("se64_jit_unlowered pc=0x{pc:x} ins=\"{text}\"");
        }
        self.flush_state_to_cpu();
        let fn_addr = self.helper_ptr(HelperId::Unsupported);
        let pc_v = self.b.ins().iconst(types::I64, guest_pc(pc) as i64);
        let mid = self.b.ins().iconst(types::I32, m as u32 as i64);
        let call = self.b.ins().call_indirect(self.sig_unsupported, fn_addr, &[self.cpu, pc_v, mid]);
        let rc = self.b.inst_results(call)[0];
        self.b.ins().return_(&[rc]);
        return Ok(true);
    }
}

/// Compile a decoded x86-64 function to relocatable native host machine code via Cranelift.
pub fn compile_function(
    decoded: &DecodedFunction,
    stop_pc: u64,
    identity_mem: bool,
    has_eh: bool,
) -> Result<CompiledCode, String> {
    compile_function_for_isa(decoded, stop_pc, identity_mem, has_eh, host_isa())
}

/// Compile a decoded x86-64 function for an explicit Cranelift `TargetIsa` (e.g. `aarch64-linux-android`).
pub fn compile_function_for_isa(
    decoded: &DecodedFunction,
    stop_pc: u64,
    identity_mem: bool,
    has_eh: bool,
    isa: &dyn cranelift_codegen::isa::TargetIsa,
) -> Result<CompiledCode, String> {
    let mut pass = Pass { track: identity_mem, exact: order_for(isa) == Order::Plain };
    loop {
        match compile_pass(decoded, stop_pc, identity_mem, has_eh, isa, pass)? {
            Outcome::Code(c) => return Ok(c),
            Outcome::Untracked => {
                eprintln!("[jit] 0x{:x}: register tracking off", decoded.entry);
                pass.track = false;
            }
            Outcome::Merged => {
                pass.exact = true;
                #[cfg(test)]
                EXACT.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
            }
        }
    }
}

/// Functions that needed `Pass::exact`.
#[cfg(test)]
pub(crate) static EXACT: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);

#[derive(Clone, Copy)]
struct Pass {
    /// Store only the registers that changed (`compute_dirty`).
    track: bool,
    /// Every load and store of shared memory stays. Cranelift makes one of two equal loads if it sees no store
    /// between them, and removes a store that a later one overwrites; but a program that loads twice what another
    /// thread writes needs both values (a version read before and after the data, for instance). Slower where
    /// the code also uses XMM registers, so only for the functions that lose some access without it.
    exact: bool,
}

enum Outcome {
    Code(CompiledCode),
    /// The information of `Pass::track` is wrong.
    Untracked,
    /// Accesses to shared memory are missing: `Pass::exact` is necessary.
    Merged,
}

fn compile_pass(
    decoded: &DecodedFunction,
    stop_pc: u64,
    identity_mem: bool,
    has_eh: bool,
    isa: &dyn cranelift_codegen::isa::TargetIsa,
    pass: Pass,
) -> Result<Outcome, String> {
    let track = pass.track;
    let dirty = if track { compute_dirty(decoded) } else { HashMap::new() };
    let mut untracked = false;
    let (marked, mut ordered);
    let order = order_for(isa);
    let inline_atomics = identity_mem && has_atomics(isa);
    let live_flags = compute_live_flags(decoded, stop_pc, identity_mem, inline_atomics);
    let usage = compute_function_usage(decoded, &live_flags);
    let cc = CallConv::triple_default(isa.triple());

    let mut sig = Signature::new(cc);
    sig.params.push(AbiParam::new(types::I64)); // SeCpu *
    sig.returns.push(AbiParam::new(types::I32)); // int rc

    let mut ctx = Context::new();
    ctx.func.name = UserFuncName::user(0, decoded.entry as u32);
    ctx.func.signature = sig;

    let mut fb_ctx = FunctionBuilderContext::new();
    {
        let mut b = FunctionBuilder::new(&mut ctx.func, &mut fb_ctx);

        let entry_blk = b.create_block();
        b.append_block_params_for_function_params(entry_blk);
        b.switch_to_block(entry_blk);
        let cpu = b.block_params(entry_blk)[0];

        let regs: [Variable; 16] = core::array::from_fn(|_| b.declare_var(types::I64));
        let cf = b.declare_var(types::I8);
        let zf = b.declare_var(types::I8);
        let sf = b.declare_var(types::I8);
        let of = b.declare_var(types::I8);
        let pf = b.declare_var(types::I8);
        let af = b.declare_var(types::I8);
        let df = b.declare_var(types::I8);

        let mk_sig = |b: &mut FunctionBuilder, params: &[types::Type], ret: Option<types::Type>| {
            let mut s = Signature::new(cc);
            for &t in params {
                s.params.push(AbiParam::new(t));
            }
            if let Some(r) = ret {
                s.returns.push(AbiParam::new(r));
            }
            b.import_signature(s)
        };

        let sig_load_u64 = mk_sig(&mut b, &[types::I64, types::I64, types::I32], Some(types::I64));
        let sig_store_u64 = mk_sig(&mut b, &[types::I64, types::I64, types::I64, types::I32], None);
        let sig_load_xmm = mk_sig(&mut b, &[types::I64, types::I64, types::I32, types::I32], None);
        let sig_store_xmm = mk_sig(&mut b, &[types::I64, types::I64, types::I32, types::I32], None);
        let sig_call_guest = mk_sig(&mut b, &[types::I64, types::I64, types::I64], Some(types::I32));
        let sig_tail_guest = mk_sig(&mut b, &[types::I64, types::I64], Some(types::I32));
        let sig_cpu_i32 = mk_sig(&mut b, &[types::I64], Some(types::I32));
        let sig_poll = mk_sig(&mut b, &[types::I64, types::I64], Some(types::I32));
        let sig_cmpxchg = mk_sig(&mut b, &[types::I64, types::I64, types::I64, types::I32], Some(types::I32));
        let sig_xadd = mk_sig(&mut b, &[types::I64, types::I64, types::I64, types::I32], Some(types::I64));
        let sig_idiv = mk_sig(&mut b, &[types::I64, types::I64, types::I32, types::I32], Some(types::I32));
        let sig_mul128 = mk_sig(&mut b, &[types::I64, types::I64, types::I32, types::I32], Some(types::I32));
        let sig_rep = mk_sig(&mut b, &[types::I64, types::I32, types::I32], Some(types::I32));
        let sig_x87 = mk_sig(&mut b, &[types::I64, types::I64, types::I32], Some(types::I32));
        let sig_x87_4 = mk_sig(&mut b, &[types::I64, types::I32, types::I64, types::I32], Some(types::I32));
        let sig_resolve = mk_sig(&mut b, &[types::I64, types::I64], Some(types::I64));
        let sig_finish = mk_sig(&mut b, &[types::I64, types::I32, types::I64], Some(types::I32));
        let sig_unsupported = mk_sig(&mut b, &[types::I64, types::I64, types::I32], Some(types::I32));

        let mut blocks = HashMap::with_capacity(decoded.block_starts.len());
        for &start in &decoded.block_starts {
            if decoded.instructions.contains_key(&start) {
                blocks.insert(start, b.create_block());
            }
        }

        let regions = Regions::new(b.func);
        let mut lower = Lowerer {
            b: &mut b,
            cpu,
            regs,
            cf,
            zf,
            sf,
            of,
            pf,
            af,
            df,
            blocks,
            identity_mem,
            inline_atomics,
            order,
            exact: pass.exact,
            marked: 0,
            rbp_frame: is_rbp_frame(decoded),
            read_only: &decoded.read_only,
            cur_live_flags: ALL_ARITH_FLAGS,
            flag_source: None,
            flag_source_set: false,
            loops: None,
            usage,
            helper_gvs: [None; HELPER_COUNT],
            cell_gvs: HashMap::new(),
            regions,
            cur_dirty: u16::MAX,
            seen_writes: 0,
            has_eh,
            sig_load_u64,
            sig_store_u64,
            sig_load_xmm,
            sig_store_xmm,
            sig_call_guest,
            sig_tail_guest,
            sig_cpu_i32,
            sig_poll,
            sig_cmpxchg,
            sig_xadd,
            sig_idiv,
            sig_mul128,
            sig_rep,
            sig_x87,
            sig_x87_4,
            sig_unsupported,
            sig_resolve,
            sig_finish,
        };

        lower.load_state_from_cpu();
        let loops = lower.b.declare_var(types::I32);
        let zero = lower.b.ins().iconst(types::I32, 0);
        lower.b.def_var(loops, zero);
        lower.loops = Some(loops);
        let first_blk = *lower.blocks.get(&decoded.entry).unwrap();
        lower.b.ins().jump(first_blk, &[]);
        lower.b.seal_block(entry_blk);

        // Emit every decoded basic block in deterministic address order, each copy right after its call.
        let mut sorted_starts: Vec<u64> = lower.blocks.keys().copied().collect();
        sorted_starts.sort_unstable_by_key(|&pc| match (pc >> COPY_SHIFT) as usize {
            0 => (pc, 0),
            n => (decoded.copy_calls[n - 1], pc),
        });

        for &start_pc in &sorted_starts {
            let blk = lower.blocks[&start_pc];
            lower.b.switch_to_block(blk);

            let mut pc = start_pc;
            let mut terminated = false;
            let mut steps_in_blk = 0u64;
            let mut written = 0u16; // registers written so far in this block, since the last call
            lower.flag_source = None;

            while let Some(ins) = decoded.instructions.get(&pc) {
                if pc != start_pc && lower.blocks.contains_key(&pc) {
                    // Fallthrough into next basic block
                    let next_blk = lower.blocks[&pc];
                    if !identity_mem && steps_in_blk > 0 {
                        let s = lower.cld(types::I64, 424);
                        let ns = lower.b.ins().iadd_imm(s, steps_in_blk as i64);
                        lower.cst(ns, 424);
                    }
                    lower.b.ins().jump(next_blk, &[]);
                    terminated = true;
                    break;
                }
                steps_in_blk += 1;
                lower.cur_live_flags = live_flags.get(&pc).copied().unwrap_or(ALL_ARITH_FLAGS);
                lower.cur_dirty = if track { dirty.get(&pc).copied().unwrap_or(u16::MAX) } else { u16::MAX };
                lower.seen_writes = 0;
                lower.flag_source_set = false;
                let ended = lower.lower_insn(ins, stop_pc, decoded)?;
                if !lower.flag_source_set && ins.rflags_modified() != RflagsBits::NONE {
                    lower.flag_source = None;
                }
                written |= lower.seen_writes;
                if track && written & !lower.cur_dirty != 0 {
                    untracked = true; // the mask misses a register: compile without the tracking
                }
                if matches!(ins.flow_control(), FlowControl::Call | FlowControl::IndirectCall) {
                    written = 0;
                    lower.flag_source = None;
                }
                if ended {
                    terminated = true;
                    break;
                }
                pc = ins.next_ip();
            }

            if !terminated {
                // Reached end of decoded span without explicit branch/ret: tail dispatch to pc.
                let pc = guest_pc(pc);
                let tv = lower.b.ins().iconst(types::I64, pc as i64);
                lower.emit_tail(tv, Some(pc), true);
            }
        }

        lower.b.seal_all_blocks();
        marked = lower.marked;
        drop(lower);
        b.finalize(isa.frontend_config());
    }

    if untracked {
        return Ok(Outcome::Untracked);
    }

    #[cfg(test)]
    let show = std::env::var_os("NINAH_JIT_CLIF").is_some();
    #[cfg(test)]
    if show {
        println!("; before\n{}", ctx.func.display());
        let mut c2 = Context::for_function(ctx.func.clone());
        c2.optimize(isa, &mut Default::default()).unwrap();
        println!("; after\n{}", c2.func.display());
    }
    let (bytes, raw_relocs) = {
        let compiled = ctx
            .compile(isa, &mut Default::default())
            .map_err(|e| format!("cranelift compile error: {e:?}"))?;

        let mut raw_relocs = Vec::with_capacity(compiled.buffer.relocs().len());
        for r in compiled.buffer.relocs() {
            if r.kind != Reloc::Abs8 || r.addend != 0 {
                return Err(format!(
                    "unsupported reloc kind {:?} addend={} in 0x{:x}",
                    r.kind, r.addend, decoded.entry
                ));
            }
            match &r.target {
                RelocTarget::ExternalName(ExternalName::User(uref)) => {
                    raw_relocs.push((r.offset, *uref));
                }
                other => {
                    return Err(format!(
                        "unexpected non-user reloc target {other:?} in 0x{:x}",
                        decoded.entry
                    ));
                }
            }
        }
        let mut bytes = compiled.code_buffer().to_vec();
        ordered = 0;
        let arm = matches!(isa.triple().architecture, target_lexicon::Architecture::Aarch64(_));
        for r in compiled.buffer.get_srclocs_sorted().iter().filter(|_| arm) {
            let (start, end) = (r.start as usize, r.end as usize);
            if r.loc == MaybeRelSourceLoc::abs(exchange_mark()) && has_atomics(isa) {
                let (mut at, mut found) = (start, false);
                while at + 12 <= end {
                    let word = |k: usize| u32::from_le_bytes(bytes[at + 4 * k..at + 4 * k + 4].try_into().unwrap());
                    let Some(n) = exchange_form([word(0), word(1), word(2)]) else {
                        at += 4;
                        continue;
                    };
                    for (k, w) in n.into_iter().enumerate() {
                        bytes[at + 4 * k..at + 4 * k + 4].copy_from_slice(&w.to_le_bytes());
                    }
                    (at, found) = (at + 12, true);
                }
                if !found {
                    return Err(format!("exchange without its loop in 0x{:x}", decoded.entry));
                }
            }
            if order == Order::Rcpc && r.loc == MaybeRelSourceLoc::abs(ordered_mark()) {
                for at in (start..end).step_by(4) {
                    let w = u32::from_le_bytes(bytes[at..at + 4].try_into().unwrap());
                    match ordered_form(w) {
                        Some(Ok(n)) => {
                            ordered += 1;
                            bytes[at..at + 4].copy_from_slice(&n.to_le_bytes())
                        }
                        Some(Err(())) => return Err(format!("{w:08x} has no ordered form in 0x{:x}", decoded.entry)),
                        None => {}
                    }
                }
            }
        }
        if ordered != marked && !pass.exact {
            return Ok(Outcome::Merged);
        }
        #[cfg(test)]
        if ordered != marked && order == Order::Rcpc {
            println!("0x{:x}: {marked} shared accesses, {ordered} in the code", decoded.entry);
        }
        (bytes, raw_relocs)
    };

    let relocs: Vec<(u32, u32)> = raw_relocs
        .into_iter()
        .map(|(off, uref)| (off, ctx.func.params.user_named_funcs()[uref].index))
        .collect();

    Ok(Outcome::Code(CompiledCode { bytes, relocs }))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ordered_forms() {
        // ldr x3, [x5, #0x50] -> ldapur x3, [x5, #0x50]
        assert_eq!(ordered_form(0xf94028a3), Some(Ok(0xd94500a3)));
        // ldrb w0, [x1] -> ldapurb w0, [x1]
        assert_eq!(ordered_form(0x39400020), Some(Ok(0x19400020)));
        // ldur w7, [x9, #-12] -> ldapur w7, [x9, #-12]
        assert_eq!(ordered_form(0xb85f4127), Some(Ok(0x995f4127)));
        // str wzr, [x2, #0x7c] -> stlur wzr, [x2, #0x7c]
        assert_eq!(ordered_form(0xb9007c5f), Some(Ok(0x9907c05f)));
        // strh w1, [x2, #2] -> stlurh w1, [x2, #2]
        assert_eq!(ordered_form(0x79000441), Some(Ok(0x59002041)));
        // ldr x3, [x5, #0x100]; ldr x0, [x1, x2, lsl #3]: no such form
        assert_eq!(ordered_form(0xf94080a3), Some(Err(())));
        assert_eq!(ordered_form(0xf8627820), Some(Err(())));
        // ldr x3, [sp, #8]; add x0, x1, x2; ldapur x3, [x5, #0x50]: nothing to do
        assert_eq!(ordered_form(0xf94007e3), None);
        assert_eq!(ordered_form(0x8b020020), None);
        assert_eq!(ordered_form(0xd94500a3), None);

        // ldaxr w27, [x25]; stlxr w24, w26, [x25]; cbnz x24, -8 -> swpal w26, w27, [x25]; nop; nop
        let nop = 0xd503201f;
        assert_eq!(exchange_form([0x885fff3b, 0x8818ff3a, 0xb5ffffd8]), Some([0xb8fa833b, nop, nop]));
        assert_eq!(exchange_form([0xc85fff3b, 0xc818ff3a, 0x35ffffd8]), Some([0xf8fa833b, nop, nop]));
        assert_eq!(exchange_form([0x085fff3b, 0x0818ff3a, 0xb5ffffd8]), Some([0x38fa833b, nop, nop]));
        assert_eq!(exchange_form([0x885fff3b, 0x8818ff3a, 0xb5ffffb8]), None); // (a longer loop)

        let m = decode_ordered(0x995f4127).unwrap(); // ldapur w7, [x9, #-12]
        assert_eq!((m.plain, m.store, m.bytes, m.signed, m.offset, m.base, m.reg), (0xb85f4127, false, 4, None, -12, 9, 7));
        let m = decode_ordered(0x59002041).unwrap(); // stlurh w1, [x2, #2]
        assert_eq!((m.plain, m.store, m.bytes, m.signed, m.offset, m.base, m.reg), (0x78002041, true, 2, None, 2, 2, 1));
        assert!(decode_ordered(0xf85f4127).is_none());
    }
}
