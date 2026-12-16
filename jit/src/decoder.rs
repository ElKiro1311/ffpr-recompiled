//! PE64 `.pdata` unwind-range parser & `iced-x86` CFG function decoder.
//! Operates directly on the user's mapped PE image in RAM (zero game bytes in repo).

use iced_x86::{Decoder, DecoderOptions, FlowControl, Instruction, Mnemonic, OpKind, Register};
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet, VecDeque};

#[derive(Clone, Debug)]
pub struct MappedPe {
    pub base: u64,
    pub bytes: *const u8,
    pub size: usize,
    /// Sorted non-overlapping `(lo, hi)` `.pdata` RUNTIME_FUNCTION ranges (absolute VAs).
    pub pdata: Vec<(u64, u64)>,
    /// Function start VAs whose `.pdata` unwind info carries UNW_FLAG_EHANDLER or UNW_FLAG_UHANDLER.
    pub eh_funcs: HashSet<u64>,
    pub code_lo: u64,
    pub code_hi: u64,
    /// Sections that are neither writable nor code.
    pub read_only: Vec<(u64, u64)>,
}
unsafe impl Send for MappedPe {}
unsafe impl Sync for MappedPe {}

impl MappedPe {
    /// Parse PE64 headers directly from the mapped image in memory.
    pub unsafe fn from_memory(base: u64, bytes: *const u8, size: usize) -> Self {
        let mut pdata = Vec::new();
        let mut eh_funcs = HashSet::new();
        let mut code_lo = base.saturating_add(0x1000);
        let mut code_hi = base.saturating_add(size as u64);
        let mut read_only = Vec::new();

        let slice = core::slice::from_raw_parts(bytes, size);
        if size >= 0x40 && &slice[0..2] == b"MZ" {
            let e_lfanew = u32::from_le_bytes(slice[0x3c..0x40].try_into().unwrap()) as usize;
            if e_lfanew + 24 + 240 <= size && &slice[e_lfanew..e_lfanew + 4] == b"PE\0\0" {
                let num_sec = u16::from_le_bytes(slice[e_lfanew + 6..e_lfanew + 8].try_into().unwrap()) as usize;
                let opt_size = u16::from_le_bytes(slice[e_lfanew + 20..e_lfanew + 22].try_into().unwrap()) as usize;
                let opt = e_lfanew + 24;
                let magic = u16::from_le_bytes(slice[opt..opt + 2].try_into().unwrap());
                if magic == 0x20b && opt + 112 + 32 <= size {
                    // DataDirectory[3] = Exception Directory (.pdata)
                    let dd_off = opt + 112 + 3 * 8;
                    let exc_rva = u32::from_le_bytes(slice[dd_off..dd_off + 4].try_into().unwrap()) as usize;
                    let exc_sz = u32::from_le_bytes(slice[dd_off + 4..dd_off + 8].try_into().unwrap()) as usize;
                    if exc_rva > 0 && exc_rva + exc_sz <= size {
                        let count = exc_sz / 12;
                        pdata.reserve(count);
                        for i in 0..count {
                            let off = exc_rva + i * 12;
                            let beg = u32::from_le_bytes(slice[off..off + 4].try_into().unwrap()) as u64;
                            let end = u32::from_le_bytes(slice[off + 4..off + 8].try_into().unwrap()) as u64;
                            let unw = u32::from_le_bytes(slice[off + 8..off + 12].try_into().unwrap()) as usize;
                            if beg < end && (end as usize) <= size {
                                pdata.push((base + beg, base + end));
                                if unw > 0 && unw < size {
                                    let flags = (slice[unw] >> 3) & 0x1f;
                                    if (flags & 0x03) != 0 {
                                        eh_funcs.insert(base + beg);
                                    }
                                }
                            }
                        }
                        pdata.sort_unstable_by_key(|&(lo, _)| lo);
                    }
                    // Find executable section bounds
                    let sec_off = opt + opt_size;
                    let mut min_x = u64::MAX;
                    let mut max_x = 0u64;
                    for s in 0..num_sec {
                        let o = sec_off + s * 40;
                        if o + 40 > size {
                            break;
                        }
                        let vsize = u32::from_le_bytes(slice[o + 8..o + 12].try_into().unwrap()) as u64;
                        let rva = u32::from_le_bytes(slice[o + 12..o + 16].try_into().unwrap()) as u64;
                        let chars = u32::from_le_bytes(slice[o + 36..o + 40].try_into().unwrap());
                        if chars & 0xA000_0000 == 0 {
                            read_only.push((base + rva, base + rva + vsize));
                        }
                        if (chars & 0x2000_0000) != 0 {
                            min_x = min_x.min(base + rva);
                            max_x = max_x.max(base + rva + vsize);
                        }
                    }
                    if min_x < max_x {
                        code_lo = min_x;
                        code_hi = max_x;
                    }
                }
            }
        }

        Self {
            base,
            bytes,
            size,
            pdata,
            eh_funcs,
            code_lo,
            code_hi,
            read_only,
        }
    }

    #[inline]
    pub fn contains_code(&self, va: u64) -> bool {
        va >= self.code_lo && va < self.code_hi
    }

    #[inline]
    pub fn is_eh_entry(&self, va: u64) -> bool {
        self.eh_funcs.contains(&va)
    }

    /// Return the `.pdata` `[lo, hi)` span containing `va`, if any.
    pub fn pdata_range_for(&self, va: u64) -> Option<(u64, u64)> {
        let idx = self.pdata.partition_point(|&(lo, _)| lo <= va);
        if idx == 0 {
            return None;
        }
        let (lo, hi) = self.pdata[idx - 1];
        if va >= lo && va < hi {
            Some((lo, hi))
        } else {
            None
        }
    }

    #[inline]
    pub fn slice_from(&self, va: u64, max_len: usize) -> Option<&[u8]> {
        if va < self.base {
            return None;
        }
        let off = (va - self.base) as usize;
        if off >= self.size {
            return None;
        }
        let avail = (self.size - off).min(max_len);
        Some(unsafe { core::slice::from_raw_parts(self.bytes.add(off), avail) })
    }
}

#[derive(Debug)]
pub struct DecodedFunction {
    pub entry: u64,
    pub bound_lo: u64,
    pub bound_hi: u64,
    pub instructions: BTreeMap<u64, Instruction>,
    /// Basic-block entry PCs (entry + all internal branch targets + post-branch fallthroughs).
    pub block_starts: BTreeSet<u64>,
    /// `jmp reg` of a switch statement -> the targets in its jump table.
    pub tables: HashMap<u64, Vec<u64>>,
    /// `call` to a small leaf function -> the copy of that function made for this call (`COPY_SHIFT`).
    pub copies: HashMap<u64, u64>,
    /// `ret` of such a copy -> the address its call returns to.
    pub copy_rets: HashMap<u64, u64>,
    /// The `call` of each copy; copy number n (from 1) is at `copy_calls[n - 1]`.
    pub copy_calls: Vec<u64>,
    /// `MappedPe::read_only` of its module.
    pub read_only: Vec<(u64, u64)>,
}

/// The instructions of copy number n of a function keep their address plus n << COPY_SHIFT, above any
/// guest module, so that each copy has its own blocks.
pub const COPY_SHIFT: u32 = 40;

/// The guest address of an instruction, also when it belongs to a copy.
#[inline]
pub fn guest_pc(pc: u64) -> u64 {
    pc & ((1 << COPY_SHIFT) - 1)
}

const LEAF_MAX_INSNS: usize = 24;
const LEAF_MAX_BYTES: u64 = 128;
/// Instructions that copies may add to one function.
const COPIES_MAX_INSNS: usize = 1500;

/// The instructions of the function at `entry` if it is a small leaf: nothing but plain code and forward
/// jumps inside it, ending in `ret`. Such a function costs less than the call to it.
fn leaf(pe: &MappedPe, entry: u64) -> Option<Vec<Instruction>> {
    if !pe.contains_code(entry) || pe.is_eh_entry(entry) {
        return None;
    }
    let end = entry + LEAF_MAX_BYTES;
    let mut body: BTreeMap<u64, Instruction> = BTreeMap::new();
    let mut queue = vec![entry];
    while let Some(mut pc) = queue.pop() {
        while !body.contains_key(&pc) {
            if pc < entry || pc >= end || body.len() >= LEAF_MAX_INSNS {
                return None;
            }
            let ins = Decoder::with_ip(64, pe.slice_from(pc, 15)?, pc, DecoderOptions::NONE).decode();
            if ins.is_invalid() || ins.len() == 0 || ins.has_rep_prefix() || ins.has_repne_prefix() {
                return None;
            }
            body.insert(pc, ins);
            match ins.flow_control() {
                FlowControl::Next => pc = ins.next_ip(),
                FlowControl::Return if ins.op_count() == 0 => break,
                FlowControl::ConditionalBranch | FlowControl::UnconditionalBranch => {
                    let near = matches!(ins.op0_kind(), OpKind::NearBranch64 | OpKind::NearBranch32 | OpKind::NearBranch16);
                    let target = ins.near_branch_target();
                    if !near || ins.op_count() != 1 || target <= pc {
                        return None; // (no loops: a copy has no safe point of its own)
                    }
                    queue.push(target);
                    if ins.flow_control() == FlowControl::UnconditionalBranch {
                        break;
                    }
                    pc = ins.next_ip();
                }
                _ => return None,
            }
        }
    }
    // No instruction may start inside another.
    let mut next = 0;
    for (&pc, ins) in &body {
        if pc < next {
            return None;
        }
        next = ins.next_ip();
    }
    Some(body.into_values().collect())
}

/// Copy the small leaf functions into the function that calls them, one copy for each call.
fn copy_leaves(pe: &MappedPe, f: &mut DecodedFunction) {
    let calls: Vec<(u64, u64, u64)> = f.instructions.values()
        .filter(|i| i.flow_control() == FlowControl::Call
            && matches!(i.op0_kind(), OpKind::NearBranch64 | OpKind::NearBranch32 | OpKind::NearBranch16))
        .map(|i| (i.ip(), i.near_branch_target(), i.next_ip()))
        .filter(|(_, target, next)| *target != f.entry && f.instructions.contains_key(next) && f.block_starts.contains(next))
        .collect();
    let mut known: HashMap<u64, Option<Vec<Instruction>>> = HashMap::new();
    let mut added = 0;
    for (call, target, back) in calls {
        let Some(body) = known.entry(target).or_insert_with(|| leaf(pe, target)) else { continue };
        if added + body.len() > COPIES_MAX_INSNS {
            continue;
        }
        added += body.len();
        f.copy_calls.push(call);
        let delta = (f.copy_calls.len() as u64) << COPY_SHIFT;
        f.copies.insert(call, target + delta);
        f.block_starts.insert(target + delta);
        for ins in body.iter() {
            // Decoded again at the new address, so that its jumps stay inside the copy.
            let pc = ins.ip() + delta;
            let Some(bytes) = pe.slice_from(ins.ip(), 15) else { continue };
            let ins = Decoder::with_ip(64, bytes, pc, DecoderOptions::NONE).decode();
            match ins.flow_control() {
                FlowControl::Return => {
                    f.copy_rets.insert(pc, back);
                }
                FlowControl::ConditionalBranch => {
                    f.block_starts.insert(ins.near_branch_target());
                    f.block_starts.insert(ins.next_ip());
                }
                FlowControl::UnconditionalBranch => {
                    f.block_starts.insert(ins.near_branch_target());
                }
                _ => {}
            }
            f.instructions.insert(pc, ins);
        }
    }
}

/// Targets of the jump table behind the `jmp reg` at `jmp`, as MSVC writes a switch:
///     mov ecx, [rdx+rax*4+table]      ; rdx = image base, entries are RVAs
///     add rcx, rdx
///     jmp rcx
/// Only entries inside the function count. Whatever is not found here still works: the jump then leaves
/// through the general path, which treats its target as a function of its own.
fn jump_table(
    pe: &MappedPe,
    instructions: &BTreeMap<u64, Instruction>,
    jmp: &Instruction,
    bound_lo: u64,
    bound_hi: u64,
) -> Vec<u64> {
    if jmp.op0_kind() != OpKind::Register {
        return Vec::new();
    }
    let reg = jmp.op0_register().full_register();
    let mut table = None;
    let mut limit = 1024usize;
    let mut next = jmp.ip();
    for (_, ins) in instructions.range(..jmp.ip()).rev().take(14) {
        if ins.next_ip() != next {
            break;
        }
        next = ins.ip();
        match table {
            None => {
                if ins.mnemonic() == Mnemonic::Mov
                    && ins.op0_kind() == OpKind::Register
                    && ins.op1_kind() == OpKind::Memory
                    && ins.op0_register().full_register() == reg
                {
                    if ins.op0_register().size() != 4
                        || ins.memory_index() == Register::None
                        || ins.memory_index_scale() != 4
                        || ins.memory_base() == Register::None
                        || ins.segment_prefix() != Register::None
                    {
                        return Vec::new();
                    }
                    table = Some(pe.base.wrapping_add(ins.memory_displacement64()));
                } else if matches!(ins.flow_control(), FlowControl::Call | FlowControl::IndirectCall) {
                    return Vec::new();
                }
            }
            Some(_) => {
                // cmp idx, N / ja default: at most N + 1 entries (a byte table in between only lowers it).
                if ins.mnemonic() == Mnemonic::Cmp && ins.op1_kind() != OpKind::Register && ins.op1_kind() != OpKind::Memory {
                    limit = limit.min((ins.immediate(1) as usize).saturating_add(1));
                    break;
                }
            }
        }
    }
    let Some(table) = table else { return Vec::new() };
    let mut out = Vec::new();
    for i in 0..limit as u64 {
        let Some(b) = pe.slice_from(table + i * 4, 4) else { break };
        if b.len() < 4 {
            break;
        }
        let t = pe.base + u32::from_le_bytes(b.try_into().unwrap()) as u64;
        if t < bound_lo || t >= bound_hi {
            break;
        }
        out.push(t);
    }
    out.sort_unstable();
    out.dedup();
    out
}

/// Decode a bounded CFG starting at `entry` using `iced-x86`.
pub fn decode_function(pe: &MappedPe, entry: u64, stop_pc: u64) -> Result<DecodedFunction, String> {
    // A function over the budget with its switch cases included still fits without them.
    decode_bounded(pe, entry, stop_pc, true).or_else(|_| decode_bounded(pe, entry, stop_pc, false))
}

fn decode_bounded(pe: &MappedPe, entry: u64, stop_pc: u64, follow_tables: bool) -> Result<DecodedFunction, String> {
    if !pe.contains_code(entry) {
        return Err(format!("entry 0x{entry:x} outside code range 0x{:x}..0x{:x}", pe.code_lo, pe.code_hi));
    }

    // Use `.pdata` range if available; otherwise a bounded 64 KiB leaf window.
    let (bound_lo, bound_hi) = if let Some((lo, hi)) = pe.pdata_range_for(entry) {
        (lo, hi.min(pe.code_hi))
    } else {
        (entry, entry.saturating_add(65536).min(pe.code_hi))
    };

    const MAX_INSNS: usize = 32768;
    let mut instructions: BTreeMap<u64, Instruction> = BTreeMap::new();
    let mut block_starts: BTreeSet<u64> = BTreeSet::new();
    let mut tables: HashMap<u64, Vec<u64>> = HashMap::new();
    let mut queue: VecDeque<u64> = VecDeque::new();

    block_starts.insert(entry);
    queue.push_back(entry);

    while let Some(mut pc) = queue.pop_front() {
        let mut after_call = false;
        while !instructions.contains_key(&pc) {
            if pc < bound_lo || pc >= bound_hi {
                break;
            }
            if instructions.len() >= MAX_INSNS {
                return Err(format!("instruction budget exceeded at 0x{entry:x}"));
            }
            let Some(bytes) = pe.slice_from(pc, 15) else {
                break;
            };
            let mut dec = Decoder::with_ip(64, bytes, pc, DecoderOptions::NONE);
            let ins = dec.decode();
            if ins.is_invalid() || ins.len() == 0 {
                break;
            }
            let next_pc = ins.next_ip();
            instructions.insert(pc, ins);
            let was_call = std::mem::replace(
                &mut after_call,
                matches!(ins.flow_control(), FlowControl::Call | FlowControl::IndirectCall),
            );

            // Cold-prefix checkpoint terminates this block explicitly.
            if stop_pc != 0 && pc == stop_pc {
                break;
            }

            match ins.flow_control() {
                FlowControl::Next => {
                    pc = next_pc;
                }
                FlowControl::UnconditionalBranch => {
                    if ins.op_count() == 1
                        && matches!(ins.op0_kind(), OpKind::NearBranch64 | OpKind::NearBranch32 | OpKind::NearBranch16)
                    {
                        let target = ins.near_branch_target();
                        if target >= bound_lo && target < bound_hi {
                            block_starts.insert(target);
                            if !instructions.contains_key(&target) {
                                queue.push_back(target);
                            }
                        }
                    }
                    break;
                }
                FlowControl::ConditionalBranch => {
                    let target = ins.near_branch_target();
                    if target >= bound_lo && target < bound_hi {
                        block_starts.insert(target);
                        if !instructions.contains_key(&target) {
                            queue.push_back(target);
                        }
                    }
                    if next_pc >= bound_lo && next_pc < bound_hi {
                        block_starts.insert(next_pc);
                        if !instructions.contains_key(&next_pc) {
                            queue.push_back(next_pc);
                        }
                    }
                    break;
                }
                FlowControl::Call | FlowControl::IndirectCall => {
                    // Calls return to next_pc (unless the callee doesn't return; safe to decode fallthrough).
                    if next_pc >= bound_lo && next_pc < bound_hi {
                        block_starts.insert(next_pc);
                        pc = next_pc;
                    } else {
                        break;
                    }
                }
                FlowControl::Interrupt => {
                    // Treat single mid-function `int3` (e.g. Unity DebugBreak) as fallthrough,
                    // while stopping at multi-byte `0xCC` inter-function padding.
                    // After a call, `int3` marks that the call never returns: what follows is often
                    // data (the jump tables of the function), not code.
                    if ins.mnemonic() == iced_x86::Mnemonic::Int3
                        && !was_call
                        && next_pc >= bound_lo
                        && next_pc < bound_hi
                        && pe.slice_from(next_pc, 1).map(|b| b[0] != 0xCC).unwrap_or(false)
                    {
                        pc = next_pc;
                    } else {
                        break;
                    }
                }
                FlowControl::IndirectBranch => {
                    if follow_tables {
                        let t = jump_table(pe, &instructions, &ins, bound_lo, bound_hi);
                        for &x in &t {
                            block_starts.insert(x);
                            if !instructions.contains_key(&x) {
                                queue.push_back(x);
                            }
                        }
                        if !t.is_empty() {
                            tables.insert(pc, t);
                        }
                    }
                    break;
                }
                FlowControl::Return | FlowControl::Exception => {
                    break;
                }
                FlowControl::XbeginXabortXend => {
                    pc = next_pc;
                }
            }
        }
    }

    if !instructions.contains_key(&entry) {
        return Err(format!("failed to decode entry instruction at 0x{entry:x}"));
    }

    let mut f = DecodedFunction {
        entry,
        bound_lo,
        bound_hi,
        instructions,
        block_starts,
        tables,
        copies: HashMap::new(),
        copy_rets: HashMap::new(),
        copy_calls: Vec::new(),
        read_only: pe.read_only.clone(),
    };
    if stop_pc == 0 {
        copy_leaves(pe, &mut f);
    }
    Ok(f)
}
