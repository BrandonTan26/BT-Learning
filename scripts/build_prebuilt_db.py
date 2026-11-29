import csv
import gzip
import hashlib
import json
import os
import re
import shutil
import sqlite3
import time
from pathlib import Path

try:
    import openpyxl
except ImportError:
    openpyxl = None

try:
    from pypdf import PdfReader
except ImportError:
    PdfReader = None

KISI_DIR = Path("app/src/main/assets/kisi_kisi")
ASSETS_DIR = Path("app/src/main/assets")
OUT_DIR = Path("build_output")

DB_PATH = ASSETS_DIR / "prebuilt_btlearning.db"
MANIFEST_PATH = ASSETS_DIR / "prebuilt_manifest.json"
META_ASSET_PATH = ASSETS_DIR / "db_meta.json"
META_OUT_PATH = OUT_DIR / "db_meta.json"
GZ_OUT_PATH = OUT_DIR / "prebuilt_btlearning.db.gz"

NON_ALNUM = re.compile(r"[^a-z0-9\s]")
MULTI_SPACE = re.compile(r"\s+")
OPTION_PREFIX = re.compile(r"^(?:[a-e]|\d{1,2})\s*[.)\-:]\s*", re.IGNORECASE)


def normalize(text: str) -> str:
    if not text:
        return ""
    s = str(text).lower().replace("\n", " ").replace("\r", " ")
    s = NON_ALNUM.sub(" ", s)
    return MULTI_SPACE.sub(" ", s).strip()


class ColumnMapping:
    def __init__(self):
        self.q_idx = -1
        self.a_idx = -1
        self.opt_idx = {}

    def detect_header(self, row: dict) -> bool:
        found_q = -1
        found_a = -1
        found_strict_key = -1
        found_opts = {}
        for idx, raw in row.items():
            t = MULTI_SPACE.sub(" ", str(raw).lower().strip())
            if not t:
                continue
            if t in ("a", "a.", "opsi a", "pilihan a", "option a", "jawaban a"):
                found_opts["a"] = idx
            elif t in ("b", "b.", "opsi b", "pilihan b", "option b", "jawaban b"):
                found_opts["b"] = idx
            elif t in ("c", "c.", "opsi c", "pilihan c", "option c", "jawaban c"):
                found_opts["c"] = idx
            elif t in ("d", "d.", "opsi d", "pilihan d", "option d", "jawaban d"):
                found_opts["d"] = idx
            elif t in ("e", "e.", "opsi e", "pilihan e", "option e", "jawaban e"):
                found_opts["e"] = idx
            elif "kunci" in t or t in ("jawaban benar", "correct answer"):
                found_strict_key = idx
            elif t in ("jawaban", "answer", "jwb") or "jawaban" in t:
                if found_a == -1:
                    found_a = idx
            elif t in ("soal", "pertanyaan", "question") or "pertanyaan" in t or "soal" in t:
                if found_q == -1:
                    found_q = idx

        final_a = found_strict_key if found_strict_key != -1 else found_a
        if found_q != -1 and final_a != -1:
            self.q_idx = found_q
            self.a_idx = final_a
            self.opt_idx = found_opts
            return True
        return False

    def extract_qa(self, row: dict):
        if self.q_idx != -1 and self.a_idx != -1:
            q = str(row.get(self.q_idx, "")).strip()
            a = str(row.get(self.a_idx, "")).strip()
            letter = a.lower().rstrip(".").strip()
            if len(letter) == 1 and letter in self.opt_idx:
                resolved = str(row.get(self.opt_idx[letter], "")).strip()
                if resolved:
                    a = resolved
            if len(q) >= 6 and a and q != a:
                return q, a
            return None

        ordered = [str(row[k]).strip() for k in sorted(row.keys()) if str(row[k]).strip()]
        if len(ordered) < 2:
            return None
        if ordered[0].lower() in ("no", "nomor", "id", "soal", "pertanyaan") and ordered[1].lower() in (
            "soal",
            "pertanyaan",
            "jawaban",
            "kunci",
        ):
            return None
        start = 1 if (re.match(r"^\d+\.?$", ordered[0]) and len(ordered) >= 3) else 0
        q = ordered[start]
        if len(ordered) >= start + 5:
            a = ordered[-1]
        elif len(ordered) > start + 1:
            a = ordered[start + 1]
        else:
            a = ordered[-1]

        letter = a.lower().rstrip(".").strip()
        if len(letter) == 1 and "a" <= letter <= "e" and len(ordered) >= start + 4:
            opt_pos = start + 1 + (ord(letter) - ord("a"))
            if opt_pos < len(ordered) - 1:
                a = ordered[opt_pos]

        if len(q) >= 6 and a and q != a:
            return q, a
        return None


def parse_xlsx(path: Path):
    if openpyxl is None:
        print(f"SKIP {path.name}: openpyxl not installed")
        return []
    out = []
    wb = openpyxl.load_workbook(path, read_only=True, data_only=True)
    try:
        for ws in wb.worksheets:
            mapping = ColumnMapping()
            for r in ws.iter_rows(values_only=True):
                row_map = {}
                for idx, val in enumerate(r):
                    if val is not None:
                        s = str(val).strip()
                        if s:
                            row_map[idx] = s
                if not row_map:
                    continue
                if mapping.detect_header(row_map):
                    continue
                qa = mapping.extract_qa(row_map)
                if qa:
                    out.append(qa)
    finally:
        wb.close()
    return out


def parse_csv(path: Path):
    out = []
    mapping = ColumnMapping()
    with path.open("r", encoding="utf-8-sig", errors="ignore") as f:
        sample = f.read(2048)
        f.seek(0)
        delim = ";" if sample.count(";") > sample.count(",") else ","
        reader = csv.reader(f, delimiter=delim)
        for cols in reader:
            row_map = {i: c.strip() for i, c in enumerate(cols) if c and c.strip()}
            if not row_map:
                continue
            if mapping.detect_header(row_map):
                continue
            qa = mapping.extract_qa(row_map)
            if qa:
                out.append(qa)
    return out


def parse_json(path: Path):
    out = []
    data = json.loads(path.read_text(encoding="utf-8", errors="ignore"))
    if isinstance(data, list):
        for o in data:
            if not isinstance(o, dict):
                continue
            q = str(o.get("question") or o.get("soal") or "").strip()
            a = str(o.get("answer") or o.get("jawaban") or "").strip()
            if len(q) >= 6 and a:
                out.append((q, a))
    return out


def extract_text_block(text: str):
    out = []
    lines = [ln.strip() for ln in text.splitlines() if ln.strip()]
    cur_q = []
    ans_re = re.compile(r"^(?:jawaban|kunci|answer|jwb)\s*[:=\-]\s*(.+)$", re.IGNORECASE)
    for line in lines:
        m = ans_re.match(line)
        if m and cur_q:
            q = re.sub(r"^\d+[.)]\s*", "", " ".join(cur_q)).strip()
            a = m.group(1).strip()
            if len(q) >= 6 and a:
                out.append((q, a))
            cur_q = []
        elif " | " in line:
            p = line.split(" | ", 1)
            if len(p[0].strip()) >= 6 and p[1].strip():
                out.append((p[0].strip(), p[1].strip()))
        else:
            if len(" ".join(cur_q)) > 500:
                cur_q = []
            cur_q.append(line)
    return out


def parse_pdf(path: Path):
    if PdfReader is None:
        print(f"SKIP {path.name}: pypdf not installed")
        return []
    out = []
    reader = PdfReader(str(path))
    for page in reader.pages:
        txt = page.extract_text() or ""
        out.extend(extract_text_block(txt))
    return out


def parse_txt(path: Path):
    return extract_text_block(path.read_text(encoding="utf-8", errors="ignore"))


def build_db():
    ASSETS_DIR.mkdir(parents=True, exist_ok=True)
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    if DB_PATH.exists():
        DB_PATH.unlink()

    conn = sqlite3.connect(str(DB_PATH))
    cur = conn.cursor()
    cur.execute(
        "CREATE TABLE IF NOT EXISTS qa_entries ("
        "id INTEGER PRIMARY KEY AUTOINCREMENT, "
        "source_file TEXT NOT NULL, "
        "question TEXT NOT NULL, "
        "answer TEXT NOT NULL, "
        "norm_question TEXT NOT NULL)"
    )
    cur.execute("CREATE VIRTUAL TABLE IF NOT EXISTS qa_fts USING fts4(content='qa_entries', norm_question, answer)")
    cur.execute(
        "CREATE TRIGGER IF NOT EXISTS qa_ai AFTER INSERT ON qa_entries BEGIN "
        "INSERT INTO qa_fts(docid, norm_question, answer) VALUES (new.id, new.norm_question, new.answer); END;"
    )
    cur.execute(
        "CREATE TRIGGER IF NOT EXISTS qa_ad AFTER DELETE ON qa_entries BEGIN "
        "DELETE FROM qa_fts WHERE docid = old.id; END;"
    )
    cur.execute(
        "CREATE TABLE IF NOT EXISTS nik_accounts ("
        "id INTEGER PRIMARY KEY AUTOINCREMENT, "
        "nik TEXT NOT NULL UNIQUE, "
        "password TEXT NOT NULL)"
    )
    cur.execute(
        "CREATE TABLE IF NOT EXISTS quiz_history ("
        "id INTEGER PRIMARY KEY AUTOINCREMENT, "
        "timestamp INTEGER NOT NULL, "
        "question_no TEXT NOT NULL DEFAULT '', "
        "question TEXT NOT NULL, "
        "selected_answer TEXT NOT NULL, "
        "source_type TEXT NOT NULL, "
        "confidence INTEGER NOT NULL)"
    )
    cur.execute("CREATE INDEX IF NOT EXISTS idx_qa_source ON qa_entries(source_file)")
    cur.execute("CREATE INDEX IF NOT EXISTS idx_qa_norm ON qa_entries(norm_question)")

    supported = (".xlsx", ".csv", ".json", ".pdf", ".txt")
    files = sorted([p for p in KISI_DIR.glob("*") if p.is_file() and p.suffix.lower() in supported]) if KISI_DIR.exists() else []

    seen_global = set()
    included_modules = []
    total_inserted = 0
    hasher = hashlib.sha256()

    for fpath in files:
        ext = fpath.suffix.lower()
        try:
            if ext == ".xlsx":
                rows = parse_xlsx(fpath)
            elif ext == ".csv":
                rows = parse_csv(fpath)
            elif ext == ".json":
                rows = parse_json(fpath)
            elif ext == ".pdf":
                rows = parse_pdf(fpath)
            else:
                rows = parse_txt(fpath)
        except Exception as exc:
            print(f"ERROR parsing {fpath.name}: {exc}")
            continue

        batch = []
        for q, a in rows:
            nq = normalize(q)
            na = normalize(OPTION_PREFIX.sub("", a))
            if len(nq) < 6 or not na:
                continue
            dedup_key = (nq, na)
            if dedup_key in seen_global:
                continue
            seen_global.add(dedup_key)
            batch.append((fpath.name, q, a, nq))
            hasher.update(f"{fpath.name}|{nq}|{na}\n".encode("utf-8", errors="ignore"))

        if batch:
            cur.executemany(
                "INSERT INTO qa_entries (source_file, question, answer, norm_question) VALUES (?, ?, ?, ?)",
                batch,
            )
            included_modules.append(fpath.name)
            total_inserted += len(batch)
            print(f"[OK] {fpath.name}: +{len(batch)} soal unik")
        else:
            print(f"[KOSONG/DUPLIKAT] {fpath.name}: 0 soal baru")

    conn.commit()
    cur.execute("VACUUM")
    conn.commit()
    conn.close()

    with DB_PATH.open("rb") as f_in, gzip.open(GZ_OUT_PATH, "wb", compresslevel=9) as f_out:
        shutil.copyfileobj(f_in, f_out)

    db_hash = hasher.hexdigest()[:16] if total_inserted > 0 else "empty"
    version_str = f"{int(time.time())}-{db_hash}"
    meta = {
        "version": version_str,
        "hash": db_hash,
        "module_count": len(included_modules),
        "qa_count": total_inserted,
        "modules": included_modules,
    }

    MANIFEST_PATH.write_text(json.dumps(included_modules, ensure_ascii=False, indent=2), encoding="utf-8")
    META_ASSET_PATH.write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")
    META_OUT_PATH.write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")

    raw_kb = DB_PATH.stat().st_size / 1024
    gz_kb = GZ_OUT_PATH.stat().st_size / 1024
    print(f"TOTAL PREBUILT DB BERSIH: {total_inserted} soal unik dari {len(included_modules)} modul")
    print(f"Ukuran DB: {raw_kb:.1f} KB -> GZIP: {gz_kb:.1f} KB | Version: {version_str}")


if __name__ == "__main__":
    build_db()
