#!/usr/bin/env python3
"""Enrich Grocy products from Open Food Facts via their linked EAN barcodes.

Fills description and product picture for products where these are still
empty — existing data is never overwritten. Safe to re-run any time; only
missing details are fetched.

Usage: GROCY_API_KEY=... ./off-enrich.py [--grocy http://umbrel.local:9283]
"""
import base64
import json
import os
import re
import sys
import time
import urllib.request

GROCY = "http://umbrel.local:9283"
for i, a in enumerate(sys.argv):
    if a == "--grocy" and i + 1 < len(sys.argv):
        GROCY = sys.argv[i + 1]
KEY = os.environ.get("GROCY_API_KEY") or sys.exit("set GROCY_API_KEY")
UA = "platen-homeserver-off-enrich/1.0 (friedger@gmail.com)"


def grocy(method, path, data=None, binary=None):
    headers = {"GROCY-API-KEY": KEY, "User-Agent": UA}
    if binary is not None:
        body = binary
        headers["Content-Type"] = "application/octet-stream"
    elif data is not None:
        body = json.dumps(data).encode()
        headers["Content-Type"] = "application/json"
    else:
        body = None
    req = urllib.request.Request(GROCY + "/api" + path, method=method, headers=headers, data=body)
    with urllib.request.urlopen(req, timeout=30) as resp:
        raw = resp.read()
        return json.loads(raw) if raw and resp.headers.get_content_type() == "application/json" else None


def off_lookup(ean):
    url = (f"https://world.openfoodfacts.org/api/v2/product/{ean}.json"
           "?fields=product_name,product_name_de,brands,quantity,nutriscore_grade,"
           "categories_tags_de,categories_tags,energy-kcal_100g,nutriments,image_front_small_url,image_front_url")
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            d = json.load(resp)
        return d.get("product") if d.get("status") == 1 else None
    except Exception:
        return None


products = {p["id"]: p for p in grocy("GET", "/objects/products")}
by_product = {}
for b in grocy("GET", "/objects/product_barcodes"):
    if re.fullmatch(r"\d{8,14}", b["barcode"]):
        by_product.setdefault(b["product_id"], []).append(b["barcode"])

enriched, no_match = [], []
for pid, eans in sorted(by_product.items()):
    p = products.get(pid)
    if p is None:
        continue
    need_desc = not (p.get("description") or "").strip()
    need_pic = not p.get("picture_file_name")
    if not need_desc and not need_pic:
        continue

    off = None
    for ean in eans:
        off = off_lookup(ean)
        if off:
            break
        time.sleep(0.3)
    if not off:
        no_match.append(f"{p['name']} ({', '.join(eans)})")
        continue

    changes = {}
    if need_desc:
        bits = []
        name = off.get("product_name_de") or off.get("product_name")
        brand = (off.get("brands") or "").split(",")[0].strip()
        if name:
            bits.append(f"{name}{' (' + brand + ')' if brand else ''}")
        if off.get("quantity"):
            bits.append(f"Menge: {off['quantity']}")
        score = (off.get("nutriscore_grade") or "").upper()
        if score and score not in ("UNKNOWN", "NOT-APPLICABLE"):
            bits.append(f"Nutri-Score: {score}")
        kcal = (off.get("nutriments") or {}).get("energy-kcal_100g")
        if kcal:
            bits.append(f"Energie: {round(kcal)} kcal/100g")
        cats = off.get("categories_tags_de") or off.get("categories_tags") or []
        if cats:
            bits.append("Kategorie: " + cats[-1].split(":")[-1].replace("-", " "))
        if bits:
            changes["description"] = "<p>" + " · ".join(bits) + "</p><p><em>Quelle: Open Food Facts</em></p>"

    if need_pic:
        img_url = off.get("image_front_small_url") or off.get("image_front_url")
        if img_url:
            try:
                req = urllib.request.Request(img_url, headers={"User-Agent": UA})
                with urllib.request.urlopen(req, timeout=20) as resp:
                    img = resp.read()
                fname = f"off_{pid}.jpg"
                b64 = base64.b64encode(fname.encode()).decode()
                grocy("PUT", f"/files/productpictures/{b64}", binary=img)
                changes["picture_file_name"] = fname
            except Exception as e:
                print(f"  picture failed for {p['name']}: {e}", file=sys.stderr)

    if changes:
        grocy("PUT", f"/objects/products/{pid}", changes)
        enriched.append(f"{p['name']}: {' + '.join(k for k in ('description', 'picture_file_name') if k in changes)}")
    time.sleep(0.3)

print(f"enriched {len(enriched)} products:")
for line in enriched:
    print("  " + line)
if no_match:
    print(f"\nno Open Food Facts match ({len(no_match)}):")
    for line in no_match:
        print("  " + line)
