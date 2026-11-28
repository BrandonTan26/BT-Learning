import os
import re
import csv
import json
import zipfile
import sqlite3
import xml.etree.ElementTree as ET

ASSETS_DIR = "app/src/main/assets"
KISI_DIR = os.path.join(ASSETS_DIR, "kisi_kisi")
DB_OUT = os.path.join(ASSETS_DIR, "prebuilt_btlearning.db")
MANIFEST_OUT = os.path.join(ASSETS_DIR, "prebuilt_manifest.json")

NON_ALNUM = re.compile(r"[^a-z0-9\s]")
MULTI_SPACE = re.compile(r"\s+")

def normalize(text: str) -> str:
    text = text.lower().replace("\n", " ").replace("\r", " ")
    text = NON_ALNUM.sub(" ", text)
    return MULTI_SPACE.sub(" ", text).strip()

def col_ref_to_index(ref: str) -> int:
    if not ref:
        return -1
    col = 0
    for ch in ref:
        if 'A' <= ch <= 'Z':
            col = col * 26 + (ord(ch) - ord('A') + 1)
        elif 'a' <= ch <= 'z':
            col = col * 26 + (ord(ch) - ord('a') + 1)
        else:
            break
    return col - 1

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
            t = MULTI_SPACE.sub(" ", raw.lower().strip())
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
            q = row.get(self.q_idx, "").strip()
            a = row.get(self.a_idx, "").strip()
            letter = a.lower().rstrip(".").strip()
            if len(letter) == 1 and letter in self.opt_idx:
                resolved = row.get(self.opt_idx[letter], "").strip()
                if resolved:
                    a = resolved
            if len(q) >= 6 and a and q != a:
                return (q, a)
            return None

        ordered = [row[k].strip() for k in sorted(row.keys()) if row[k].strip()]
        if len(ordered) < 2:
            return None
        if ordered[0].lower() in ("no", "nomor", "id", "soal", "pertanyaan") and ordered[1].lower() in ("soal", "pertanyaan", "jawaban", "kunci"):
            return None
        start = 1 if re.match(r"^\d+\.?$", ordered[0]) and len(ordered) >= 3 else 0
        q = ordered[start]
        if len(ordered) >= start + 5:
            a = ordered[-1]
        elif len(ordered) > start + 1:
            a = ordered[start + 1]
        else:
            a = ordered[-1]
        letter = a.lower().rstrip(".").strip()
        if len(letter) == 1 and 'a' <= letter <= 'e' and len(ordered) >= start + 4:
            opt_pos = start + 1 + (ord(letter) - ord('a'))
            if opt_pos < len(ordered) - 1:
                a = ordered[opt_pos]
        if len(q) >= 6 and a and q != a:
            return (q, a)
        return None

def parse_xlsx(path: str):
    out = []
    shared = []
    with zipfile.ZipFile(path, "r") as z:
        if "xl/sharedStrings.xml" in z.namelist():
            root = ET.fromstring(z.read("xl/sharedStrings.xml"))
            for si in root.iter():
                if si.tag.endswith("}si") or si.tag == "si":
                    texts = [t.text for t in si.iter() if (t.tag.endswith("}t") or t.tag == "t") and t.text]
                    shared.append("".join(texts).strip())

        sheet_names = sorted([n for n in z.namelist() if n.startswith("xl/worksheets/sheet") and n.endswith(".xml")])
        for sn in sheet_names:
            mapping = ColumnMapping()
            root = ET.fromstring(z.read(sn))
            for row_el in root.iter():
                if not (row_el.tag.endswith("}row") or row_el.tag == "row"):
                    continue
                row_map = {}
                fallback_col = 0
                for c_el in row_el:
                    if not (c_el.tag.endswith("}c") or c_el.tag == "c"):
                        continue
                    cell_type = c_el.attrib.get("t")
                    ref_idx = col_ref_to_index(c_el.attrib.get("r", ""))
                    cur_col = ref_idx if ref_idx >= 0 else fallback_col
                    fallback_col = cur_col + 1
                    val_parts = [
                        child.text for child in c_el.iter()
                        if (child.tag.endswith("}v") or child.tag == "v" or child.tag.endswith("}t") or child.tag == "t") and child.text
                    ]
                    raw = "".join(val_parts).strip()
                    if cell_type == "s" and raw.isdigit():
                        idx = int(raw)
                        val = shared[idx] if 0 <= idx < len(shared) else raw
                    else:
                        val = raw
                    if val:
                        row_map[cur_col] = val
                if row_map and not mapping.detect_header(row_map):
                    qa = mapping.extract_qa(row_map)
                    if qa:
                        out.append(qa)
    return out

def parse_csv(path: str):
    out = []
    mapping = ColumnMapping()
    with open(path, "r", encoding="utf-8", errors="ignore") as f:
        sample = f.read(2048)
        f.seek(0)
        delim = ";" if sample.count(";") > sample.count(",") else ","
        for cols in csv.reader(f, delimiter=delim):
            row_map = {i: v.strip() for i, v in enumerate(cols) if v.strip()}
            if row_map and not mapping.detect_header(row_map):
                qa = mapping.extract_qa(row_map)
                if qa:
                    out.append(qa)
    return out

def parse_json(path: str):
    out = []
    with open(path, "r", encoding="utf-8", errors="ignore") as f:
        arr = json.load(f)
    if isinstance(arr, list):
        for o in arr:
            if not isinstance(o, dict):
                continue
            q = str(o.get("question") or o.get("soal") or "").strip()
            a = str(o.get("answer") or o.get("jawaban") or "").strip()
            if q and a:
                out.append((q, a))
    return out

def extract_text_block(text: str):
    out = []
    lines = [l.strip() for l in text.splitlines() if l.strip()]
    cur_q = []
    for line in lines:
        m = re.match(r"^(?:jawaban|kunci|answer|jwb)\s*[:=\-]\s*(.+)$", line, re.IGNORECASE)
        if m and cur_q:
            q = re.sub(r"^\d+[.)]\s*", "", " ".join(cur_q)).strip()
            a = m.group(1).strip()
            if len(q) >= 6 and a:
                out.append((q, a))
            cur_q = []
        elif " | " in line:
            parts = line.split(" | ", 1)
            if len(parts) == 2 and len(parts[0].strip()) >= 6 and parts[1].strip():
                out.append((parts[0].strip(), parts[1].strip()))
        else:
            if sum(len(x) for x in cur_q) > 500:
                cur_q = []
            cur_q.append(line)
    return out

def parse_pdf(path: str):
    try:
        from pypdf import PdfReader
    except ImportError:
        return []
    out = []
    reader = PdfReader(path)
    for page in reader.pages:
        out.extend(extract_text_block(page.extract_text() or ""))
    return out

def parse_txt(path: str):
    with open(path, "r", encoding="utf-8", errors="ignore") as f:
        return extract_text_block(f.read())

def main():
    os.makedirs(ASSETS_DIR, exist_ok=True)
    if os.path.exists(DB_OUT):
        os.remove(DB_OUT)

    conn = sqlite3.connect(DB_OUT)
    cur = conn.cursor()
    cur.execute("CREATE TABLE android_metadata (locale TEXT)")
    cur.execute("INSERT INTO android_metadata VALUES ('en_US')")
    cur.execute("CREATE TABLE qa_entries (id INTEGER PRIMARY KEY AUTOINCREMENT, source_file TEXT NOT NULL, question TEXT NOT NULL, answer TEXT NOT NULL, norm_question TEXT NOT NULL)")
    cur.execute("CREATE VIRTUAL TABLE qa_fts USING fts4(content='qa_entries', norm_question, answer)")
    cur.execute("CREATE TRIGGER qa_ai AFTER INSERT ON qa_entries BEGIN INSERT INTO qa_fts(docid, norm_question, answer) VALUES (new.id, new.norm_question, new.answer); END;")
    cur.execute("CREATE TRIGGER qa_ad AFTER DELETE ON qa_entries BEGIN DELETE FROM qa_fts WHERE docid = old.id; END;")
    cur.execute("CREATE TABLE nik_accounts (id INTEGER PRIMARY KEY AUTOINCREMENT, nik TEXT NOT NULL UNIQUE, password TEXT NOT NULL)")
    cur.execute("CREATE TABLE quiz_history (id INTEGER PRIMARY KEY AUTOINCREMENT, timestamp INTEGER NOT NULL, question TEXT NOT NULL, selected_answer TEXT NOT NULL, source_type TEXT NOT NULL, confidence INTEGER NOT NULL)")
    cur.execute("CREATE INDEX idx_qa_source ON qa_entries(source_file)")
    cur.execute("PRAGMA user_version = 1")

    imported_files = []
    seen_pairs = set()
    total_rows = 0

    if os.path.isdir(KISI_DIR):
        for fname in sorted(os.listdir(KISI_DIR)):
            fpath = os.path.join(KISI_DIR, fname)
            if not os.path.isfile(fpath):
                continue
            lower = fname.lower()
            if not lower.endswith((".xlsx", ".csv", ".json", ".pdf", ".txt")):
                continue
            try:
                if lower.endswith(".xlsx"):
                    pairs = parse_xlsx(fpath)
                elif lower.endswith(".csv"):
                    pairs = parse_csv(fpath)
                elif lower.endswith(".json"):
                    pairs = parse_json(fpath)
                elif lower.endswith(".pdf"):
                    pairs = parse_pdf(fpath)
                else:
                    pairs = parse_txt(fpath)

                rows = []
                for q, a in pairs:
                    if not q or not a:
                        continue
                    nq = normalize(q)
                    na = normalize(a)
                    sig = (nq, na)
                    if sig in seen_pairs:
                        continue
                    seen_pairs.add(sig)
                    rows.append((fname, q, a, nq))

                cur.executemany(
                    "INSERT INTO qa_entries (source_file, question, answer, norm_question) VALUES (?, ?, ?, ?)",
                    rows
                )
                imported_files.append(fname)
                total_rows += len(rows)
                print(f"[OK] {fname}: {len(rows)} soal unik")
            except Exception as e:
                print(f"[SKIP] {fname}: {e}")

    conn.commit()
    cur.execute("VACUUM")
    conn.close()

    with open(MANIFEST_OUT, "w", encoding="utf-8") as mf:
        json.dump(imported_files, mf)

    print(f"TOTAL PREBUILT DB BERSIH: {total_rows} soal unik dari {len(imported_files)} file -> {DB_OUT}")

if __name__ == "__main__":
    main()
