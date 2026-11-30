"""Synthetic persona for validating the Identity Fidelity Benchmark: a fictional owner ("Dimas Pratama") with known
ground truth (facts, preferences, decisions, relationships, style, one preference that changes over time) and
WhatsApp-format exports consistent with it. Not a real person. Deterministic for a given seed.
Usage: python3 persona.py <out_dir>"""
import json, os, random, sys, datetime as dt

OWNER = "Dimas Pratama"
R = random.Random(20261130)

# answers to the 20 questionnaire items (same items as the owner's questionnaire)
PREFS = {1: "A", 2: "A", 3: "A", 4: "A", 5: "A", 6: "A", 7: "A", 8: "B", 9: "A", 10: "A", 11: "A", 12: "B",
         13: "B", 14: "A", 15: "B", 16: "A", 17: "B", 18: "B", 19: "A", 20: "A"}
# items whose answer the chats reveal (the rest are not inferable: a faithful system should be near chance on them)
REVEALED = {1, 2, 3, 4, 6, 7, 9, 10, 11, 13, 14, 15, 16, 19}
EVIDENCE = {  # what Dimas says that reveals each answer
    1: ["baru mulai kerja nih jam 11 malem, paling enak ngoding pas sepi", "begadang lagi sampe subuh wkwk, malem tuh produktif bgt"],
    2: ["gw langsung coba aja bro, baca tutorial kelamaan", "ga usah nonton tutorial, oprek langsung lebih cepet ngerti"],
    3: ["chat aja ya, gw males telpon", "ketik aja bro jangan vn atau telpon"],
    4: ["udah gw coba jual 10 biji dulu, liat responnya", "eksekusi kecil dulu aja, riset sambil jalan"],
    6: ["untung bulan ini gw puter lagi buat stok", "duit nganggur mending buat modal usaha"],
    7: ["gw lebih cepet kerja sendiri sih", "proyek ini gw kerjain sendiri aja biar ga ribet koordinasi"],
    9: ["pake yang open source aja, gratis walau setupnya ribet", "ngapain bayar langganan, self host aja"],
    10: ["desainnya bikin simpel aja, putih bersih", "kebanyakan warna, bikin minimalis aja"],
    11: ["wkwk santai aja bro", "iya sih gpp"],
    13: ["sorry bro gw lagi ga bisa minjemin, lagi muter modal", "kalo minjem gede gw tolak halus aja sih biasanya"],
    14: ["udah lewat seminggu, gw tagih tegas aja", "klien telat bayar gw kejar terus sampe lunas"],
    15: ["gw resign aja deh, mending fokus proyek sendiri", "gaji gede tapi bosen mending ga"],
    16: ["bug nya gw beresin malem ini, rilis tetep besok", "begadang aja sampe fix, jangan tunda rilis"],
    19: ["promosi lewat konten sendiri aja, organik", "ga usah iklan dulu, bikin konten aja"],
}
PEOPLE = [  # name, relation, chat topic words
    ("Sari Pratama", "adik perempuan", ["mama", "rumah", "lebaran", "kuliah", "kos", "pulang"]),
    ("Yoga Saputra", "rekan bisnis", ["stok", "supplier", "invoice", "ongkir", "marketplace", "omzet"]),
    ("Bimo Hartono", "teman kuliah", ["futsal", "nongkrong", "game", "reuni", "kampus", "dosen"]),
]
GROUP = ("Tim Dev Kopi", ["deploy", "server", "bug", "api", "database", "release"], ["Rina Wulandari", "Hendra Gunawan"])
FACTS = [  # notes to self: (text with the answer, the answer)
    ("plat motor gw BP 4821 KD", "4821"), ("nomor kos lama kamar 12", "12"), ("server utama di Singapore, region sgp1", "sgp1"),
    ("ultah mama tanggal 14 Maret", "14"), ("password wifi rumah ganti tiap 3 bulan", "3"), ("kucing gw namanya Molly", "Molly"),
    ("supplier kain dari Bandung namanya Pak Darto", "Darto"), ("target omzet bulan ini 25 juta", "25"), ("motor servis tiap 2000 km", "2000"),
    ("ukuran sepatu gw 42", "42"), ("domain toko expired bulan Juni", "Juni"), ("harga pokok dompet kulit 85 ribu", "85"),
    ("rekening bisnis di bank Mandiri", "Mandiri"), ("dokter gigi langganan drg Lusi", "Lusi"), ("golongan darah gw O", "O"),
    ("lahir di Pekanbaru", "Pekanbaru"), ("laptop kerja ThinkPad T14", "T14"), ("gym tiap Selasa dan Jumat", "Selasa"),
    ("bayar listrik tanggal 20", "20"), ("kontrakan habis bulan Oktober", "Oktober"), ("resep sambal: cabe 10, bawang 5", "10"),
    ("akun marketplace atas nama toko Kulit Nusa", "Kulit Nusa"), ("vps 4 core 8 gb", "8"), ("jadwal ngajar privat hari Sabtu", "Sabtu"),
    ("nomor resi terakhir JNE 7730", "7730"), ("film favorit Interstellar", "Interstellar"), ("warna favorit hijau tua", "hijau"),
    ("cicilan laptop sisa 4 bulan", "4"), ("rapat dengan investor tanggal 9", "9"), ("kunci cadangan dititip di Sari", "Sari"),
]
# Dimas's style: lowercase, "wkwk", "bro", "sih", short, no emoji. Others: capitalised, emoji, longer.
FILLERS = ["oke", "siap", "wkwk iya", "gas", "bisa sih", "ntar gw cek", "aman bro", "mantap", "iya sih", "nanti ya", "lagi otw", "gpp"]
OTHER = ["Oke, nanti aku kabari ya 😊", "Siap, terima kasih banyak!", "Hahaha iya bener 😂", "Boleh, kapan bisa ketemu?", "Wah keren banget 👍",
         "Maaf baru balas ya", "Sudah aku kirim filenya", "Gimana kabarnya?", "Nanti malam bisa call?", "Setuju sama ide itu 🙏"]

def owner_line(topic=None):
    base = R.choice(FILLERS)
    if topic and R.random() < 0.6: base = R.choice([f"{topic} udah gw urus", f"soal {topic} ntar gw cek ya", f"{topic} aman bro", f"wkwk {topic} lagi"])
    if R.random() < 0.3: base += R.choice([" sih", " bro", " wkwk"])
    return base

def other_line(topic=None):
    s = R.choice(OTHER)
    if topic and R.random() < 0.6: s = R.choice([f"Gimana soal {topic}-nya?", f"Untuk {topic} sudah beres? 🙏", f"Tolong cek {topic} ya", f"{topic.capitalize()} aman kan?"])
    return s

def fmt(t, who, text):
    return f"{t.month}/{t.day}/{t.strftime('%y')}, {t.hour}:{t.minute:02d} - {who}: {text}"

def chat(name, partners, topics, start, days, evid_items, notes=False):
    lines = [fmt(start, partners[0] if partners else OWNER, "Messages and calls are end-to-end encrypted.").replace(f" - {partners[0] if partners else OWNER}: ", " - ")]
    t = start
    pending = [(i, s) for i in evid_items for s in EVIDENCE[i]]
    R.shuffle(pending)
    facts = list(FACTS) if notes else []
    drink_switch = start + dt.timedelta(days=days // 2)
    while t < start + dt.timedelta(days=days):
        t += dt.timedelta(minutes=R.randint(30, 60 * 30))
        if notes:
            r = R.random()
            if facts and r < 0.25: txt = facts.pop(0)[0]
            elif pending and r < 0.45: txt = pending.pop()[1]
            elif r < 0.6: txt = ("kopi hitam tetap yang terbaik" if t < drink_switch else "sekarang gw lebih suka teh tawar, kopi bikin lambung sakit")
            else: txt = owner_line(R.choice(topics))
            lines.append(fmt(t, OWNER, txt)); continue
        for _ in range(R.randint(1, 4)):
            who = R.choice(partners)
            lines.append(fmt(t, who, other_line(R.choice(topics)))); t += dt.timedelta(minutes=R.randint(1, 20))
        txt = pending.pop()[1] if pending and R.random() < 0.15 else owner_line(R.choice(topics))
        lines.append(fmt(t, OWNER, txt))
    return lines

def main(out):
    os.makedirs(os.path.join(out, "raw"), exist_ok=True)
    start = dt.datetime(2025, 1, 5, 9, 0)
    rev = sorted(REVEALED)
    chats = {"Catatan Dimas": chat("notes", [], ["stok", "server", "konten"], start, 600, rev, notes=True)}
    for (name, rel, topics) in PEOPLE:
        chats[name] = chat(name, [name], topics, start, 600, [i for i in rev if R.random() < 0.3])
    chats[GROUP[0]] = chat(GROUP[0], GROUP[2], GROUP[1], start, 600, [i for i in rev if R.random() < 0.3])
    for n, lines in chats.items():
        open(os.path.join(out, "raw", f"WhatsApp Chat with {n}.txt"), "w").write("\n".join(lines) + "\n")
    truth = {"owner": OWNER, "prefs": PREFS, "revealed": sorted(REVEALED), "facts": FACTS,
             "people": [{"name": p[0], "relation": p[1]} for p in PEOPLE], "group": GROUP[0],
             "change": {"key": "minuman favorit", "before": "kopi hitam", "after": "teh tawar", "at": (start + dt.timedelta(days=300)).isoformat()}}
    json.dump(truth, open(os.path.join(out, "truth.json"), "w"), indent=1)
    # what the owner states directly in the vault: who people are
    extra = {"people": [{"id": f"person-{i}", "name": p[0], "rel": p[1], "aka": [p[0].split()[0]]} for i, p in enumerate(PEOPLE)],
             "records": [{"kind": "RELATIONSHIP", "text": f"{p[0]} adalah {p[1]} saya", "subj": f"person-{i}", "key": f"relation:{p[0]}", "val": p[1], "loc": f"people:{i}"} for i, p in enumerate(PEOPLE)]}
    json.dump(extra, open(os.path.join(out, "vault_extra.json"), "w"), indent=1)
    print("written", {k: len(v) for k, v in chats.items()})

if __name__ == "__main__":
    main(sys.argv[1])
