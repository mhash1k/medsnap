#!/usr/bin/env python3
"""Builds app/src/main/assets/seed/medicines.csv from the MedEx-derived
"Assorted Medicine Dataset of Bangladesh" (medicine.csv, ~21.7k brands) plus the
hand-curated rows already in the seed (Bangla names, voice aliases, strip sizes).

Usage: python3 tools/build_seed.py path/to/medicine.csv

Nothing is skipped: when two products would share (brand, strength, form) in the
app, the later one gets its dosage form / pack size added to the strength.
Pieces per strip are a best guess from the pack size; prices are the dataset's
(2022) MRPs and stay unverified until the shop confirms them.
"""
import csv, re, sys, collections, os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SEED = os.path.join(ROOT, "app/src/main/assets/seed/medicines.csv")
FIELDS = ["brand", "generic", "strength", "form", "kind", "company", "pieces_per_strip", "strips_per_box",
          "strip_price", "unit_price", "bangla_name", "voice_aliases", "price_verified"]

def form_of(df):
    d = df.lower()
    if "tablet" in d and "for " not in d: return "TABLET"
    if "capsule" in d: return "CAPSULE"
    if any(k in d for k in ("injection", "infusion", "injectable")): return "INJECTION"
    if any(k in d for k in ("cream", "ointment", "gel", "lotion", "paste")): return "CREAM"
    if any(k in d for k in ("drop", "ophthalmic", "otic", "ear ", "eye ")): return "DROPS"
    if any(k in d for k in ("syrup", "suspension", "solution", "elixir", "emulsion", "liquid", "mixture")): return "SYRUP"
    return "OTHER"

def money(s):
    return float(s.replace(",", ""))

def strip_size(n):
    """Pieces in one strip, guessed from the pieces in a pack."""
    if n <= 15: return n
    for p in (10, 14, 15, 12, 8, 7, 6, 5, 4):
        if n % p == 0: return p
    return n

NUM = r"([\d,]+(?:\.\d+)?)"
def packages(container):
    """Splits the MedEx package text into (label, price, pack_count) items."""
    out = []
    for m in re.finditer(r"(Unit Price|[^,(]+?):\s*৳\s*" + NUM + r"(?:,\s*\((\d+)'s pack:\s*৳\s*" + NUM + r"\))?", container):
        out.append((m.group(1).strip(), money(m.group(2)), int(m.group(3)) if m.group(3) else None))
    return out

def fmt(x):
    return f"{x:.2f}"

def convert(row):
    """One dataset row -> one or more seed rows (one per bottle/tube size for liquids etc.)."""
    form = form_of(row["dosage form"])
    base = dict(brand=row["brand name"].strip(), generic=row["generic"].strip(), strength=row["strength"].strip(),
                form=form, company=row["manufacturer"].strip(), bangla_name="", voice_aliases="", price_verified="false")
    pk = packages(row["package container"])
    unit_piece = [p for p in pk if p[0] == "Unit Price"]
    piece_pack = [p for p in pk if re.match(r"^[\d\s&()]+(tablet|capsule)s?\s+(strip|pack|kit)$", p[0], re.I)]
    if unit_piece or (form in ("TABLET", "CAPSULE") and not pk):
        # Sold by the piece: strip of N, box of M strips.
        price, n = (unit_piece[0][1], unit_piece[0][2]) if unit_piece else (0.0, None)
        n = max([p[2] for p in unit_piece if p[2]] or [n or 10])
        pps = strip_size(n)
        return [dict(base, kind="STRIP", pieces_per_strip=pps, strips_per_box=max(1, n // pps),
                     strip_price=fmt(price * pps) if price else "", unit_price="")]
    if piece_pack:
        label, price, packs = piece_pack[0]
        nums = [int(x) for x in re.findall(r"\d+", label)]
        pps = max(1, max(nums) if nums else 1)
        return [dict(base, kind="STRIP", pieces_per_strip=pps, strips_per_box=packs or 1, strip_price=fmt(price), unit_price="")]
    if not pk:
        return [dict(base, kind="UNIT", pieces_per_strip=1, strips_per_box=1, strip_price="", unit_price="")]
    rows = []
    for label, price, packs in pk:
        rows.append(dict(base, kind="UNIT", pieces_per_strip=1, strips_per_box=packs or 1, strip_price="",
                         unit_price=fmt(price), _size=label))
    return rows

def readable_form(df):
    """'Tablet (Enteric Coated)' -> 'Enteric Coated Tablet'."""
    m = re.match(r"^(.+?)\s*\((.+)\)$", df.strip())
    return f"{m.group(2)} {m.group(1)}" if m else df.strip()

def key(r):
    return (r["brand"].lower(), re.sub(r"\s+", " ", r["strength"].lower()), r["form"])

def main(src):
    curated = list(csv.DictReader(open(SEED, encoding="utf-8")))
    data = list(csv.DictReader(open(src, encoding="utf-8")))
    out, seen = [], {}
    shown = set()  # (brand, strength) as the user sees it in lists
    def label(r):
        return (r["brand"].lower(), re.sub(r"\s+", " ", r["strength"].lower()))
    for r in curated:
        seen[key(r)] = r
        shown.add(label(r))
        out.append(r)
    stats = collections.Counter()
    for row in data:
        conv = convert(row)
        multi = len(conv) > 1
        for i, r in enumerate(conv):
            size = r.pop("_size", None)
            k = key(r)
            if k in seen and seen[k] in curated and i == 0:
                # Same product as a hand-made row: keep its strip size, names and aliases; take the dataset price.
                c = seen[k]
                if r["kind"] == "STRIP" and r["strip_price"] and c["kind"] == "STRIP":
                    per_piece = float(r["strip_price"]) / int(r["pieces_per_strip"])
                    c["strip_price"] = fmt(per_piece * int(c["pieces_per_strip"] or 10))
                elif r["kind"] == "UNIT" and r["unit_price"] and c["kind"] == "UNIT":
                    c["unit_price"] = r["unit_price"]
                c["company"] = c["company"] or r["company"]
                stats["merged"] += 1
                continue
            if multi and size:
                r["strength"] = f'{r["strength"]} ({size})'.strip() if r["strength"] else size
            company = re.sub(r"\s+", " ", r["company"]).strip()
            if key(r) in seen:
                # Same brand name, strength and form from another company (common for generic-named products).
                r["strength"] = f'{r["strength"]} ({company})'.strip()
            elif r["form"] == "OTHER" or label(r) in shown:
                # Same name and strength in another form (e.g. Napa 500 mg suppository): name the form.
                r["strength"] = f'{r["strength"]} ({readable_form(row["dosage form"])})'.strip()
            n = 2
            base_strength = r["strength"]
            while key(r) in seen:
                r["strength"] = f"{base_strength} #{n}"; n += 1
            seen[key(r)] = r
            shown.add(label(r))
            out.append(r)
            stats["added"] += 1
    with open(SEED, "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, FIELDS, extrasaction="ignore")
        w.writeheader()
        w.writerows(out)
    print(f"dataset rows: {len(data)}, curated rows: {len(curated)}, merged into curated: {stats['merged']}, "
          f"added: {stats['added']}, total medicines: {len(out)}")

if __name__ == "__main__":
    main(sys.argv[1])
