#!/usr/bin/env python3
import argparse
import pathlib
import re
import subprocess as sp

MAX_ENTRIES_STABLE = 15
MAX_ENTRIES_DEV = 20
MAX_TOTAL_CHARS = 14000

SECTION_HEADER_RE = re.compile(r"^###\s+(.+)$")
BUILD_NUM_RE = re.compile(r"(?:[0-9a-f]{7}#(\d+)|Niobi_\d+\.\d+\.[0-9a-f]{7}_(\d+)\.apk(?:\.enc)?)", re.I)
COMMIT_HASH_RE = re.compile(r"(?:коммита\s+|\(|v?\d+\.\d+\.|Niobi_\d+\.\d+\.)([0-9a-f]{7})(?:[#_\-)\s]|$|\.apk(?:\.enc)?)", re.I)
LEGACY_FOOTER_RE = re.compile(r"^Сборка\s+(v?\S+(?:\s*\([0-9a-f]{7}\))?)\s*$", re.I)


def read_version_base() -> str:
    gp = pathlib.Path("gradle.properties")
    if not gp.is_file():
        return ""
    m = re.search(r"(?m)^\s*NIOBI_VERSION_BASE\s*=\s*(\S+)", gp.read_text("utf-8", errors="replace"))
    return m.group(1).strip() if m else ""


def git_out(*args: str) -> str:
    r = sp.run(["git", *args], capture_output=True, text=True)
    return r.stdout.strip() if r.returncode == 0 else ""


def extract_build_num(text: str) -> int | None:
    m = BUILD_NUM_RE.search(text)
    if not m:
        return None
    raw = m.group(1) or m.group(2)
    return int(raw) if raw else None


def extract_hash(text: str) -> str:
    m = COMMIT_HASH_RE.search(text)
    return m.group(1).lower() if m else ""


def parse_existing_sections(raw_text: str) -> list[tuple[str, str]]:
    text = raw_text.strip()
    if not text:
        return []

    sections: list[tuple[str, str]] = []
    cur_header: str | None = None
    cur_lines: list[str] = []

    for raw in text.splitlines():
        m = SECTION_HEADER_RE.match(raw.strip())
        if m:
            if cur_header is not None:
                body = "\n".join(cur_lines).strip()
                if body:
                    sections.append((cur_header, body))
            cur_header = m.group(1).strip()
            cur_lines = []
        elif cur_header is not None:
            cur_lines.append(raw.rstrip())

    if cur_header is not None:
        body = "\n".join(cur_lines).strip()
        if body:
            sections.append((cur_header, body))

    if sections:
        return sections

    # Миграция старого одиночного формата: "Что нового:\n• ...\n\nСборка v..."
    lines = [ln.strip() for ln in text.splitlines() if ln.strip()]
    footer_hdr = ""
    body_lines: list[str] = []
    for ln in lines:
        fm = LEGACY_FOOTER_RE.match(ln)
        if fm:
            footer_hdr = fm.group(1).strip()
            continue
        if ln.lower() == "что нового:":
            continue
        body_lines.append(ln)
    if footer_hdr and body_lines:
        if not footer_hdr.startswith("v"):
            footer_hdr = "v" + footer_hdr
        return [(footer_hdr, "\n".join(body_lines))]
    return []


def collect_current_bullets(prev_tag_ref: str, max_commits: int, version_base: str = "") -> list[str]:
    prev_sha = git_out("rev-parse", "--verify", prev_tag_ref) if prev_tag_ref else ""
    head_sha = git_out("rev-parse", "HEAD")
    has_prev_range = bool(prev_sha and head_sha and prev_sha != head_sha and git_out("merge-base", prev_sha, "HEAD"))

    if has_prev_range:
        changed = git_out("diff", "--name-only", f"{prev_sha}..HEAD").splitlines()
    else:
        changed = git_out("diff-tree", "--no-commit-id", "--name-only", "-r", "HEAD").splitlines()

    lines: list[str] = []
    cl = pathlib.Path("CHANGELOG.md")
    if "CHANGELOG.md" in changed and cl.exists():
        sections_cl: list[tuple[str, list[str]]] = []
        cur_h: str | None = None
        cur_items: list[str] = []
        for raw in cl.read_text("utf-8", errors="replace").splitlines():
            s = raw.strip()
            if s.startswith("## "):
                if cur_h is not None and cur_items:
                    sections_cl.append((cur_h, cur_items))
                cur_h = s[3:].strip()
                cur_items = []
            elif cur_h is not None and s:
                if s.startswith(("- ", "* ")):
                    s = "• " + s[2:].strip()
                cur_items.append(s)
        if cur_h is not None and cur_items:
            sections_cl.append((cur_h, cur_items))
        if sections_cl:
            matched = None
            if version_base:
                for hdr_cl, items_cl in sections_cl:
                    if re.search(rf"(?<![0-9.]){re.escape(version_base)}(?![0-9.])", hdr_cl):
                        matched = items_cl
                        break
            lines = list(matched if matched is not None else sections_cl[0][1])

    if not lines:
        if has_prev_range:
            log_raw = git_out("log", "--no-merges", "--pretty=format:• %s", f"{prev_sha}..HEAD")
            lines = [x.strip() for x in log_raw.splitlines() if x.strip()][:max_commits]
        if not lines:
            subj = git_out("log", "-1", "--pretty=format:%s")
            body = git_out("log", "-1", "--pretty=format:%b")
            if subj:
                lines.append(f"• {subj}")
            for bl in body.splitlines():
                bs = bl.strip()
                if bs:
                    lines.append(bs if bs.startswith("•") else f"• {bs.lstrip('-* ')}")
    return lines


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("ver", nargs="?", default="dev")
    ap.add_argument("sha", nargs="?", default="")
    ap.add_argument("--channel", choices=["stable", "dev"], default="stable")
    ap.add_argument("--prev-tag", default="")
    ap.add_argument("--prev-notes", default="")
    args = ap.parse_args()

    version_base = read_version_base()
    ver = args.ver.strip() or (f"{version_base}.{args.sha.strip()}" if version_base and args.sha.strip() else "dev")
    sha = args.sha.strip()
    prev_tag = args.prev_tag.strip() or ("refs/tags/dev" if args.channel == "dev" else "refs/tags/latest")
    max_entries = MAX_ENTRIES_DEV if args.channel == "dev" else MAX_ENTRIES_STABLE
    max_commits = 12 if args.channel == "dev" else 15

    ver_clean = ver.removeprefix("v")
    if version_base and not re.match(r"^\d+\.\d+", ver_clean):
        ver_clean = f"{version_base}.{ver_clean}"
    cur_header = f"v{ver_clean} ({sha})" if sha and sha.lower() not in ver_clean.lower() else f"v{ver_clean}"
    cur_build = extract_build_num(cur_header)
    cur_hash = extract_hash(cur_header) or sha.lower()[:7]

    bullets = collect_current_bullets(prev_tag, max_commits=max_commits, version_base=version_base)
    cur_body = "\n".join(bullets).strip() or "• Техническое обновление и исправления."

    prev_sections: list[tuple[str, str]] = []
    if args.prev_notes:
        pn_path = pathlib.Path(args.prev_notes)
        if pn_path.is_file():
            prev_sections = parse_existing_sections(pn_path.read_text("utf-8", errors="replace"))

    merged: list[tuple[str, str]] = [(cur_header, cur_body)]
    for hdr, body in prev_sections:
        if hdr.strip().lower() == cur_header.strip().lower():
            continue
        p_build = extract_build_num(hdr)
        p_hash = extract_hash(hdr)
        if cur_build is not None and p_build is not None and p_build == cur_build:
            continue
        if (cur_build is None or p_build is None) and cur_hash and p_hash and p_hash == cur_hash:
            continue
        merged.append((hdr, body))
        if len(merged) >= max_entries:
            break

    chunks: list[str] = []
    total_len = 0
    for idx, (hdr, body) in enumerate(merged):
        block = f"### {hdr}\n{body}"
        sep_len = 2 if chunks else 0
        if idx > 0 and total_len + sep_len + len(block) > MAX_TOTAL_CHARS:
            break
        chunks.append(block)
        total_len += sep_len + len(block)

    print("\n\n".join(chunks))


if __name__ == "__main__":
    main()
