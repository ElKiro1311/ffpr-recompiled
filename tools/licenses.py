#!/usr/bin/env python3
"""Writes android/app/src/main/assets/licenses.txt: the notices of everything that is linked into the app.

usage: licenses.py   (needs cargo; reads the licence files of the crates from the local cargo registry)
"""
import glob
import json
import os
import re
import subprocess

PORT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(PORT, "android", "app", "src", "main", "assets", "licenses.txt")
DXVK = [os.path.join(PORT, "third_party", "dxvk-native", "LICENSE"), os.path.join(PORT, "..", "work", "android", "dxvk-src", "LICENSE")]

OWNERS = {"iced-x86": ["Copyright (C) 2018-present iced project and contributors"]}      # its package has no licence file


def read(path):
    with open(path, encoding="utf-8", errors="replace") as f:
        return f.read().strip()


def crates():
    meta = json.loads(subprocess.check_output(
        ["cargo", "metadata", "--format-version", "1", "--offline", "--filter-platform", "aarch64-linux-android"], cwd=os.path.join(PORT, "jit")))
    nodes = {n["id"]: n for n in meta["resolve"]["nodes"]}
    pkgs = {p["id"]: p for p in meta["packages"]}
    root = meta["resolve"]["root"]
    seen, todo = set(), [root]
    while todo:
        i = todo.pop()
        if i not in seen:
            seen.add(i)
            todo += [d["pkg"] for d in nodes[i]["deps"] if any(k["kind"] is None for k in d["dep_kinds"])]
    seen.discard(root)
    return sorted((pkgs[i] for i in seen), key=lambda p: (p["name"], p["version"]))


def main():
    parts = [("This app", read(os.path.join(PORT, "LICENSE")))]
    parts.append(("DXVK and DXVK Native", read(next(p for p in DXVK if os.path.exists(p)))))
    parts.append(("SDL 3", read(os.path.join(PORT, "third_party", "SDL3-3.2.12", "LICENSE.txt"))))
    parts.append(("libadrenotools", read(os.path.join(PORT, "third_party", "libadrenotools", "LICENSE"))))
    parts.append(("linkernsbypass", read(os.path.join(PORT, "third_party", "libadrenotools", "lib", "linkernsbypass", "LICENSE"))))
    parts.append(("RecompLauncher save door (RecompSaveDoor.java), from RecompLauncher by elripalda: GNU GPL 3.0. "
                  "Because the app includes it, the app as a whole is distributed under the GPL 3.0; its own code is also under the MIT licence above",
                  read(os.path.join(PORT, "android", "app", "src", "main", "java", "com", "recomplauncher", "savedoor", "LICENSE"))))
    apache, llvm, mit, rest = [], [], [], []
    apache_text = None
    for p in crates():
        folder = os.path.dirname(p["manifest_path"])
        files = [f for f in glob.glob(glob.escape(folder) + "/*") if re.match(r"(?i)(licen[cs]e|copying)", os.path.basename(f)) and os.path.isfile(f)]
        name = "%s %s" % (p["name"], p["version"])
        own = next((f for f in files if re.search(r"(?i)mit", os.path.basename(f))), None)
        if "LLVM-exception" in p["license"]:
            llvm.append(name)
            text = next((read(f) for f in files if "LLVM" in read(f) and "Apache License" in read(f)), None)
            apache_text = apache_text or text
        elif "MIT" in p["license"]:
            text = read(own) if own else next((read(f) for f in files if "Permission is hereby granted" in read(f)), "")
            notice = [l.strip() for l in text.splitlines() if re.match(r"(?i)\s*copyright (\(c\)|©|\d)", l)]
            notice = notice or OWNERS.get(p["name"]) or ["by " + ", ".join(re.sub(r" <.*?>", "", a) for a in p["authors"]) if p["authors"] else p["repository"] or ""]
            mit.append((name, notice))
        else:
            rest.append((name, p["license"], "\n\n".join(read(f) for f in files)))
    assert apache_text, "no Apache 2.0 text with the LLVM exception found"
    mit_text = read(os.path.join(PORT, "LICENSE"))
    mit_body = mit_text[mit_text.index("Permission is hereby granted"):]
    lines = ["%s%s" % (n, "".join("\n    " + c for c in notice)) for n, notice in mit]
    parts.append(("Rust libraries under the MIT licence", "\n".join(lines) + "\n\n" + mit_body))
    parts.append(("Rust libraries (Cranelift and others) and the LLVM runtime libraries (libc++, libunwind, compiler-rt), under the Apache License 2.0 with LLVM exceptions",
                  "\n".join(llvm) + "\n\n" + apache_text))
    for name, lic, text in rest:
        parts.append(("%s (%s)" % (name, lic), text))
    with open(OUT, "w", encoding="utf-8", newline="\n") as f:
        for title, text in parts:
            f.write("=== %s ===\n\n%s\n\n\n" % (title, text.replace("\r\n", "\n")))
    print(OUT, os.path.getsize(OUT), "bytes,", len(parts), "parts")


main()
