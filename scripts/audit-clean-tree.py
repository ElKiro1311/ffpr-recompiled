#!/usr/bin/env python3
"""Checks that the tree holds nothing that should not be published. Exit code 1 if it finds a file of a game, something
compiled, a folder or an address of somebody's computer, or a private key.
"""
import re
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent

FORBIDDEN_EXTS = {
    ".exe", ".dll", ".so", ".apk", ".idsig", ".assets", ".resS", ".resource",
    ".bundle", ".pak", ".dxbc", ".keystore", ".jks", ".p12", ".pem", ".key",
    ".o", ".a", ".jpg", ".jpeg", ".png", ".webp", ".bmp", ".dds", ".wav",
    ".ogg", ".mp3", ".mp4", ".webm", ".bin",
}

FORBIDDEN_PATTERNS = [
    (re.compile(r"[A-Z]:[\\/]+Users[\\/]+(?!Player\b)\w+", re.I), "folder of somebody's computer"),
    (re.compile(r"/home/\w+|/mnt/(cache|user)\b"), "folder of somebody's computer"),
    (re.compile(r"\b(192\.168|10\.\d{1,3}|172\.(1[6-9]|2\d|3[01]))\.\d{1,3}\.\d{1,3}\b"), "address of a private network"),
    (re.compile(r"-----BEGIN (RSA |EC |OPENSSH )?PRIVATE KEY-----"), "private key"),
]

SKIP_DIRS = {
    ".git", "ref", "gen", "build", "work", "out",
    "third_party", "target", "jniLibs", "__pycache__",
}

# This file holds the patterns themselves.
SELF_REL = Path("scripts/audit-clean-tree.py")

# Paths of the computer that builds: ignored by git.
SKIP_FILES = {Path("tools/local.env")}

# The pictures of the project itself.
ALLOWED_MEDIA_PATTERNS = (
    re.compile(r"^android/app/src/main/res/mipmap-[a-z0-9-]+/ic_launcher[a-z0-9_]*\.png$"),
    re.compile(r"^docs/icon[a-z0-9_]*\.png$"),
)


def is_allowed_media(rel: Path) -> bool:
    s = rel.as_posix()
    return any(p.match(s) for p in ALLOWED_MEDIA_PATTERNS)


def is_function_list(p, rel) -> bool:
    """assets/functions/<build id>.bin: addresses of functions (tools/function_list.py) and nothing else."""
    if not re.fullmatch(r"android/app/src/main/assets/functions/[0-9a-f]{16}\.bin", rel.as_posix()):
        return False
    data = p.read_bytes()
    if len(data) % 4:
        return False
    offsets = [int.from_bytes(data[i:i + 4], "little") for i in range(0, len(data), 4)]     # from 0x140000000
    return len(set(offsets)) == len(offsets) and all(o < 0x2000000 or 0x40000000 <= o < 0x47000000 for o in offsets)


def main() -> int:
    errors = []
    file_count = 0
    for p in sorted(REPO.rglob("*")):
        if not p.is_file():
            continue
        rel = p.relative_to(REPO)
        if any(part in SKIP_DIRS for part in rel.parts) or rel in SKIP_FILES:
            continue
        file_count += 1
        if is_allowed_media(rel) or is_function_list(p, rel):
            continue
        if p.suffix.lower() in FORBIDDEN_EXTS:
            errors.append(f"FORBIDDEN_EXT: {rel}")
            continue
        if rel == SELF_REL:
            continue
        try:
            text = p.read_text(encoding="utf-8", errors="ignore")
        except OSError as exc:
            errors.append(f"READ_ERR: {rel}: {exc}")
            continue
        for pat, label in FORBIDDEN_PATTERNS:
            m = pat.search(text)
            if m:
                errors.append(f"FORBIDDEN_{label.upper().replace(' ', '_')}: {rel} ({m.group(0)!r})")

    if errors:
        print(f"AUDIT FAILED ({len(errors)} findings across {file_count} files):", file=sys.stderr)
        for e in errors[:100]:
            print("  -", e, file=sys.stderr)
        return 1

    print(f"AUDIT PASS: {file_count} files verified clean (0 forbidden binaries, 0 private paths/IPs/keys)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
