#!/usr/bin/env python3
"""
يبني كتاب الافتتاحيات (app/src/main/assets/book.tsv) من ملف tools/lines.txt

صيغة كل سطر في lines.txt:   اسم الافتتاحية | 1. e4 e5 2. Nf3 Nc6 ...
- الحركات بصيغة SAN العادية.
- السكربت يتحقق من قانونية كل نقلة، وأي خطأ يوقف البناء مع رقم السطر.
- لإضافة افتتاحيات جديدة: أضف أسطراً في lines.txt ثم شغّل:  python3 tools/build_book.py

صيغة الناتج (TSV):  placement \t side \t uci:count,uci:count \t name
placement = 64 حرفاً، الفهرس = rank*8+file  (a1=0 ... h8=63)، حرف كبير=أبيض، صغير=أسود، '.' فارغ
"""
import os
import re
import sys
from collections import OrderedDict

FILES = "abcdefgh"


def sq(f, r):
    return r * 8 + f


def parse_sq(s):
    return sq(FILES.index(s[0]), int(s[1]) - 1)


def sq_name(i):
    return FILES[i % 8] + str(i // 8 + 1)


START = "".join(
    "RNBQKBNR"[f] if r == 0 else "P" if r == 1 else "p" if r == 6
    else "rnbqkbnr"[f] if r == 7 else "."
    for r in range(8) for f in range(8)
)

KNIGHT = ((1, 2), (2, 1), (-1, 2), (-2, 1), (1, -2), (2, -1), (-1, -2), (-2, -1))
KING = ((1, 0), (-1, 0), (0, 1), (0, -1), (1, 1), (1, -1), (-1, 1), (-1, -1))
ROOK = ((1, 0), (-1, 0), (0, 1), (0, -1))
BISHOP = ((1, 1), (1, -1), (-1, 1), (-1, -1))


def color(ch):
    return "w" if ch.isupper() else "b"


class Pos:
    def __init__(self):
        self.b = list(START)
        self.turn = "w"
        self.castle = set("KQkq")
        self.ep = None

    def clone(self):
        p = Pos()
        p.b = self.b[:]
        p.turn = self.turn
        p.castle = set(self.castle)
        p.ep = self.ep
        return p

    def attacked(self, i, by):
        f, r = i % 8, i // 8
        b = self.b
        pawn = "P" if by == "w" else "p"
        dr = -1 if by == "w" else 1
        for df in (-1, 1):
            ff, rr = f + df, r + dr
            if 0 <= ff < 8 and 0 <= rr < 8 and b[sq(ff, rr)] == pawn:
                return True
        kn = "N" if by == "w" else "n"
        for df, dr2 in KNIGHT:
            ff, rr = f + df, r + dr2
            if 0 <= ff < 8 and 0 <= rr < 8 and b[sq(ff, rr)] == kn:
                return True
        kg = "K" if by == "w" else "k"
        for df, dr2 in KING:
            ff, rr = f + df, r + dr2
            if 0 <= ff < 8 and 0 <= rr < 8 and b[sq(ff, rr)] == kg:
                return True
        for dirs, kinds in ((ROOK, "RQ"), (BISHOP, "BQ")):
            kinds = kinds if by == "w" else kinds.lower()
            for df, dr2 in dirs:
                ff, rr = f + df, r + dr2
                while 0 <= ff < 8 and 0 <= rr < 8:
                    ch = b[sq(ff, rr)]
                    if ch != ".":
                        if ch in kinds:
                            return True
                        break
                    ff += df
                    rr += dr2
        return False

    def pseudo(self):
        moves = []
        c = self.turn
        b = self.b
        opp = "b" if c == "w" else "w"
        for i in range(64):
            ch = b[i]
            if ch == "." or color(ch) != c:
                continue
            f, r = i % 8, i // 8
            t = ch.upper()
            if t == "P":
                d = 1 if c == "w" else -1
                start = 1 if c == "w" else 6
                rr = r + d
                if not (0 <= rr < 8):
                    continue
                if rr in (0, 7):
                    raise ValueError("promotion not supported in opening lines")
                if b[sq(f, rr)] == ".":
                    moves.append((i, sq(f, rr), "n"))
                    if r == start and b[sq(f, r + 2 * d)] == ".":
                        moves.append((i, sq(f, r + 2 * d), "dbl"))
                for df in (-1, 1):
                    ff = f + df
                    if 0 <= ff < 8:
                        tgt = sq(ff, rr)
                        tc = b[tgt]
                        if tc != "." and color(tc) != c:
                            moves.append((i, tgt, "n"))
                        elif tgt == self.ep and tc == ".":
                            moves.append((i, tgt, "ep"))
            elif t == "N" or t == "K":
                for df, dr2 in (KNIGHT if t == "N" else KING):
                    ff, rr = f + df, r + dr2
                    if 0 <= ff < 8 and 0 <= rr < 8:
                        tc = b[sq(ff, rr)]
                        if tc == "." or color(tc) != c:
                            moves.append((i, sq(ff, rr), "n"))
            else:
                dirs = ROOK if t == "R" else BISHOP if t == "B" else ROOK + BISHOP
                for df, dr2 in dirs:
                    ff, rr = f + df, r + dr2
                    while 0 <= ff < 8 and 0 <= rr < 8:
                        tc = b[sq(ff, rr)]
                        if tc == ".":
                            moves.append((i, sq(ff, rr), "n"))
                        else:
                            if color(tc) != c:
                                moves.append((i, sq(ff, rr), "n"))
                            break
                        ff += df
                        rr += dr2
        # castling
        r = 0 if c == "w" else 7
        K = "K" if c == "w" else "k"
        R = "R" if c == "w" else "r"
        e = sq(4, r)
        if b[e] == K and not self.attacked(e, opp):
            if (("K" if c == "w" else "k") in self.castle and b[sq(7, r)] == R
                    and b[sq(5, r)] == "." and b[sq(6, r)] == "."
                    and not self.attacked(sq(5, r), opp) and not self.attacked(sq(6, r), opp)):
                moves.append((e, sq(6, r), "ck"))
            if (("Q" if c == "w" else "q") in self.castle and b[sq(0, r)] == R
                    and b[sq(1, r)] == "." and b[sq(2, r)] == "." and b[sq(3, r)] == "."
                    and not self.attacked(sq(2, r), opp) and not self.attacked(sq(3, r), opp)):
                moves.append((e, sq(2, r), "cq"))
        return moves

    def apply(self, m):
        i, j, sp = m
        p = self.clone()
        b = p.b
        ch = b[i]
        c = self.turn
        b[j] = ch
        b[i] = "."
        if sp == "ep":
            b[sq(j % 8, i // 8)] = "."
        r = i // 8
        if sp == "ck":
            b[sq(5, r)] = b[sq(7, r)]
            b[sq(7, r)] = "."
        if sp == "cq":
            b[sq(3, r)] = b[sq(0, r)]
            b[sq(0, r)] = "."
        for s_, rt in ((0, "Q"), (7, "K"), (56, "q"), (63, "k")):
            if i == s_ or j == s_:
                p.castle.discard(rt)
        if ch == "K":
            p.castle.discard("K")
            p.castle.discard("Q")
        if ch == "k":
            p.castle.discard("k")
            p.castle.discard("q")
        p.ep = (i + j) // 2 if sp == "dbl" else None
        p.turn = "b" if c == "w" else "w"
        return p

    def legal(self):
        out = []
        k = "K" if self.turn == "w" else "k"
        opp = "b" if self.turn == "w" else "w"
        for m in self.pseudo():
            p = self.apply(m)
            ksq = p.b.index(k)
            if not p.attacked(ksq, opp):
                out.append(m)
        return out


SAN_RE = re.compile(r"^([NBRQK])?([a-h])?([1-8])?(x)?([a-h][1-8])$")


def san_to_move(pos, san):
    s = san.rstrip("+#!?")
    legal = pos.legal()
    if s in ("O-O", "0-0"):
        c = [m for m in legal if m[2] == "ck"]
    elif s in ("O-O-O", "0-0-0"):
        c = [m for m in legal if m[2] == "cq"]
    else:
        mt = SAN_RE.match(s)
        if not mt:
            raise ValueError("cannot parse SAN '%s'" % san)
        piece = mt.group(1) or "P"
        dfile, drank = mt.group(2), mt.group(3)
        dest = parse_sq(mt.group(5))
        c = [
            m for m in legal
            if m[1] == dest and pos.b[m[0]].upper() == piece and m[2] not in ("ck", "cq")
            and (dfile is None or FILES[m[0] % 8] == dfile)
            and (drank is None or str(m[0] // 8 + 1) == drank)
        ]
    if len(c) != 1:
        raise ValueError("move '%s' is %s" % (san, "illegal" if not c else "ambiguous"))
    return c[0]


def main():
    here = os.path.dirname(os.path.abspath(__file__))
    lines_path = os.path.join(here, "lines.txt")
    out_path = os.path.join(here, "..", "app", "src", "main", "assets", "book.tsv")
    if len(sys.argv) > 1:
        out_path = sys.argv[1]
    book = OrderedDict()
    end_names = {}
    pass_names = {}
    n_lines = 0
    errors = 0
    for ln, raw in enumerate(open(lines_path, encoding="utf-8"), 1):
        raw = raw.strip()
        if not raw or raw.startswith("#"):
            continue
        name, _, moves = raw.partition("|")
        name = name.strip()
        tokens = [t for t in moves.split() if not re.match(r"^\d+\.+$", t)]
        pos = Pos()
        try:
            for idx, san in enumerate(tokens):
                key = "".join(pos.b) + pos.turn
                m = san_to_move(pos, san)
                uci = sq_name(m[0]) + sq_name(m[1])
                ent = book.setdefault(key, OrderedDict())
                ent[uci] = ent.get(uci, 0) + 1
                if idx > 0:
                    pass_names.setdefault(key, name)
                pos = pos.apply(m)
            end_names.setdefault("".join(pos.b) + pos.turn, name)
            n_lines += 1
        except ValueError as e:
            errors += 1
            print("line %d (%s): %s" % (ln, name, e))
    if errors:
        print("%d error(s). Book not written." % errors)
        sys.exit(1)
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    with open(out_path, "w", encoding="utf-8", newline="\n") as f:
        for key, ent in book.items():
            order = list(ent.keys())
            moves = sorted(order, key=lambda u: (-ent[u], order.index(u)))
            name = end_names.get(key) or pass_names.get(key) or ""
            f.write("%s\t%s\t%s\t%s\n" % (
                key[:64], key[64], ",".join("%s:%d" % (u, ent[u]) for u in moves), name))
    print("OK: %d lines, %d positions -> %s" % (n_lines, len(book), os.path.normpath(out_path)))


if __name__ == "__main__":
    main()
