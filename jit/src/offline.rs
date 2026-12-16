//! Offline checks of the translator on a PE file, without running the program:
//!   JIT_PE=<file> JIT_BASE=<hex> JIT_VA=<hex>[,<hex>...] cargo test --release clif -- --nocapture
//! prints the Cranelift IR of those functions before and after optimisation.

use crate::{decoder, lower};

fn var(n: &str) -> Option<String> {
    std::env::var(n).ok().filter(|v| !v.is_empty())
}
pub fn hex(s: &str) -> u64 {
    u64::from_str_radix(s.trim().trim_start_matches("0x"), 16).expect("hex number")
}

/// The image as the loader lays it out (headers and sections; no relocations, no imports).
pub fn load(path: &str) -> Vec<u8> {
    let f = std::fs::read(path).expect("JIT_PE");
    let u16a = |o: usize| u16::from_le_bytes(f[o..o + 2].try_into().unwrap()) as usize;
    let u32a = |o: usize| u32::from_le_bytes(f[o..o + 4].try_into().unwrap()) as usize;
    let nt = u32a(0x3c);
    let (nsec, optsz, opt) = (u16a(nt + 6), u16a(nt + 20), nt + 24);
    let mut img = vec![0u8; u32a(opt + 56)];
    let hdr = u32a(opt + 60);
    img[..hdr].copy_from_slice(&f[..hdr]);
    for s in 0..nsec {
        let o = opt + optsz + s * 40;
        let (vs, rva, rs, ro) = (u32a(o + 8), u32a(o + 12), u32a(o + 16), u32a(o + 20));
        let n = rs.min(vs.max(rs)).min(img.len() - rva);
        img[rva..rva + n].copy_from_slice(&f[ro..ro + n]);
    }
    img
}

/// `JIT_ISA=arm`: the code of an ARM64 device.
fn compile(d: &decoder::DecodedFunction, eh: bool) -> Result<lower::CompiledCode, String> {
    if var("JIT_ISA").as_deref() == Some("arm") {
        return lower::compile_function_for_isa(d, 0, true, eh, lower::aarch64_android_isa());
    }
    lower::compile_function(d, 0, true, eh)
}

#[test]
fn clif() {
    let (Some(path), Some(base), Some(vas)) = (var("JIT_PE"), var("JIT_BASE"), var("JIT_VA")) else { return };
    let img = load(&path);
    let pe = unsafe { decoder::MappedPe::from_memory(hex(&base), img.as_ptr(), img.len()) };
    std::env::set_var("NINAH_JIT_CLIF", "1");
    let times: usize = var("JIT_TIMES").and_then(|t| t.parse().ok()).unwrap_or(1);
    for va in vas.split(',').map(hex) {
        for _ in 0..times {
            let d = decoder::decode_function(&pe, va, 0).unwrap();
            let c = compile(&d, pe.is_eh_entry(va)).unwrap();
            println!("{va:#x}: {} instructions, {} bytes", d.instructions.len(), c.bytes.len());
        }
    }
}

/// The same function must always give the same code: JIT_TIMES compilations of JIT_VA are compared.
#[test]
fn stable() {
    let (Some(path), Some(base), Some(vas)) = (var("JIT_PE"), var("JIT_BASE"), var("JIT_VA")) else { return };
    let img = load(&path);
    let pe = unsafe { decoder::MappedPe::from_memory(hex(&base), img.as_ptr(), img.len()) };
    let times: usize = var("JIT_TIMES").and_then(|t| t.parse().ok()).unwrap_or(100);
    for va in vas.split(',').map(hex) {
        let mut seen: std::collections::BTreeMap<Vec<u8>, usize> = Default::default();
        for _ in 0..times {
            let d = decoder::decode_function(&pe, va, 0).unwrap();
            let c = compile(&d, pe.is_eh_entry(va)).unwrap();
            *seen.entry(c.bytes).or_default() += 1;
        }
        println!("{va:#x}: {} different results: {:?}", seen.len(), seen.iter().map(|(b, n)| (b.len(), *n)).collect::<Vec<_>>());
    }
}

/// Where the functions without unwind data (leaves) start: what lies between those of .pdata, after the padding.
fn leaves(pe: &decoder::MappedPe, img: &[u8]) -> Vec<u64> {
    let byte = |va: u64| img[(va - pe.base) as usize];
    let (mut v, mut end) = (Vec::new(), pe.code_lo);
    for &(lo, hi) in pe.pdata.iter().chain(std::iter::once(&(pe.code_hi, pe.code_hi))) {
        let mut a = end;
        while a < lo {
            if byte(a) == 0xCC { a += 1; continue; }
            v.push(a);
            a += 1;
            while a < lo && !(a % 16 == 0 && byte(a - 1) == 0xCC) { a += 1; }
        }
        end = end.max(hi);
    }
    v
}

/// Every function of the module: JIT_TIMES compilations must agree, and none may fail.
/// JIT_LEAVES=1: the functions that have no unwind data as well.
#[test]
fn all() {
    let (Some(path), Some(base)) = (var("JIT_PE"), var("JIT_BASE")) else { return };
    let img = load(&path);
    let pe = unsafe { decoder::MappedPe::from_memory(hex(&base), img.as_ptr(), img.len()) };
    let times: usize = var("JIT_TIMES").and_then(|t| t.parse().ok()).unwrap_or(2);
    let threads: usize = var("JIT_THREADS").and_then(|t| t.parse().ok()).unwrap_or(8);
    let mut all: Vec<u64> = pe.pdata.iter().map(|&(va, _)| va).collect();
    if var("JIT_LEAVES").is_some() { all = leaves(&pe, &img); }
    let next = std::sync::atomic::AtomicUsize::new(0);
    let sum = std::sync::Mutex::new((0usize, 0usize, 0usize, 0usize)); // functions, bytes, unstable, errors
    std::thread::scope(|s| {
        for _ in 0..threads {
            s.spawn(|| loop {
                let i = next.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                let Some(&va) = all.get(i) else { break };
                let mut first: Option<Vec<u8>> = None;
                let (mut bad, mut err) = (0, 0);
                for _ in 0..times {
                    let r = decoder::decode_function(&pe, va, 0).and_then(|d| compile(&d, pe.is_eh_entry(va)));
                    match r {
                        Ok(c) => match &first {
                            None => first = Some(c.bytes),
                            Some(f) if *f != c.bytes => { bad = 1; break }
                            _ => {}
                        },
                        Err(e) => { println!("{va:#x}: {e}"); err = 1; break }
                    }
                }
                if bad != 0 { println!("{va:#x}: not always the same code"); }
                let mut t = sum.lock().unwrap();
                t.0 += 1; t.1 += first.map_or(0, |f| f.len()); t.2 += bad; t.3 += err;
            });
        }
    });
    let t = sum.lock().unwrap();
    let exact = lower::EXACT.load(std::sync::atomic::Ordering::Relaxed);
    println!("{} functions, {} bytes of code, {} unstable, {} errors, {exact} compiled twice", t.0, t.1, t.2, t.3);
}
