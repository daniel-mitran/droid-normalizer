#include "tags.h"
#include <cctype>
#include <cstring>
#include <string>

typedef std::vector<uint8_t> Bytes;

static uint32_t be32(const uint8_t *p) { return (uint32_t)p[0] << 24 | p[1] << 16 | p[2] << 8 | p[3]; }
static uint32_t le32(const uint8_t *p) { return (uint32_t)p[3] << 24 | p[2] << 16 | p[1] << 8 | p[0]; }
static uint32_t syncsafe(const uint8_t *p) { return (uint32_t)(p[0] & 127) << 21 | (p[1] & 127) << 14 | (p[2] & 127) << 7 | (p[3] & 127); }
static void put_le32(uint8_t *p, uint32_t v) { for (int i = 0; i < 4; ++i) p[i] = (uint8_t)(v >> (8 * i)); }

static bool is_gain_key(const std::string &key) {
    std::string k;
    for (char c : key) k += (char)tolower((unsigned char)c);
    return k.rfind("replaygain_", 0) == 0 || k.rfind("mp3gain_", 0) == 0;
}

// Removed frames become zero padding, so the tag keeps its size.
static void strip_id3v2_gain(Bytes &t) {
    int ver = t[3];
    if ((ver != 3 && ver != 4) || (t[5] & 0xC0) || (t[5] & 0x10)) return;  // unsync/ext. header/footer: leave as is
    Bytes out(t.begin(), t.begin() + 10);
    size_t p = 10;
    bool changed = false;
    while (p + 10 <= t.size() && t[p] != 0) {
        for (int i = 0; i < 4; ++i)
            if (!isupper(t[p + i]) && !isdigit(t[p + i])) return;
        uint32_t len = ver == 4 ? syncsafe(&t[p + 4]) : be32(&t[p + 4]);
        if (len > t.size() - p - 10) return;
        bool drop = !memcmp(&t[p], "RVA2", 4) || !memcmp(&t[p], "RVAD", 4) || !memcmp(&t[p], "RGAD", 4);
        if (!memcmp(&t[p], "TXXX", 4) && len > 1) {
            std::string key;  // drop NULs and BOMs, enough for ASCII keys in any encoding
            for (size_t i = p + 11; i < p + 10 + len && key.size() < 40; ++i)
                if (t[i] && t[i] < 0x80) key += (char)t[i];
            drop = is_gain_key(key);
        }
        if (drop) changed = true;
        else out.insert(out.end(), t.begin() + p, t.begin() + p + 10 + len);
        p += 10 + len;
    }
    if (!changed) return;
    out.resize(t.size(), 0);
    t.swap(out);
}

static void append_ape_without_gain(const uint8_t *body, size_t len, const uint8_t *footer, Bytes &out) {
    Bytes items;
    uint32_t count = le32(footer + 16), kept = 0;
    size_t p = 0;
    for (uint32_t i = 0; i < count; ++i) {
        if (p + 9 > len) return;
        uint32_t vlen = le32(body + p);
        size_t k = p + 8;
        while (k < len && body[k]) ++k;
        if (k >= len || vlen > len - k - 1) return;
        std::string key((const char *)body + p + 8, k - p - 8);
        size_t end = k + 1 + vlen;
        if (!is_gain_key(key)) { items.insert(items.end(), body + p, body + end); ++kept; }
        p = end;
    }
    if (!kept) return;
    uint8_t h[32];
    memcpy(h, footer, 32);
    put_le32(h + 12, (uint32_t)items.size() + 32);
    put_le32(h + 16, kept);
    put_le32(h + 20, 0xA0000000u);  // has header, this is the header
    out.insert(out.end(), h, h + 32);
    out.insert(out.end(), items.begin(), items.end());
    put_le32(h + 20, 0x80000000u);
    out.insert(out.end(), h, h + 32);
}

Tags read_tags(const uint8_t *d, size_t n) {
    Tags r;
    if (n > 10 && !memcmp(d, "ID3", 3) && d[3] < 0xFF) {
        size_t len = 10 + (size_t)syncsafe(d + 6) + ((d[5] & 0x10) ? 10 : 0);
        if (len <= n) {
            r.head.assign(d, d + len);
            strip_id3v2_gain(r.head);
        }
    }
    size_t end = n;
    bool v1 = n >= 128 && !memcmp(d + n - 128, "TAG", 3);
    if (v1) end -= 128;
    if (end >= 32 && !memcmp(d + end - 32, "APETAGEX", 8)) {
        const uint8_t *f = d + end - 32;
        uint32_t size = le32(f + 12);  // items + footer
        if (size >= 32 && size <= end) append_ape_without_gain(d + end - size, size - 32, f, r.tail);
    }
    if (v1) r.tail.insert(r.tail.end(), d + n - 128, d + n);
    return r;
}
