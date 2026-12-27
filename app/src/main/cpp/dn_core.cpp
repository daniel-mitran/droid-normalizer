#include "dn_core.h"
#include "limiter.h"
#include "tags.h"

#include <cstdio>
#include <cstring>
#include <memory>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#define MINIMP3_FLOAT_OUTPUT
#include "minimp3_ex.h"
#include "ebur128.h"
#include "lame.h"

namespace {

constexpr size_t kBlock = 1152 * 4;
constexpr double kSilenceLufs = -60.0;

double to_db(double v) { return v > 0 ? 20.0 * std::log10(v) : -200.0; }
double from_db(double v) { return std::pow(10.0, v / 20.0); }

struct Mapped {
    const uint8_t *data = nullptr;
    size_t size = 0;
    bool open(const char *path) {
        int fd = ::open(path, O_RDONLY | O_CLOEXEC);
        if (fd < 0) return false;
        struct stat st;
        if (!fstat(fd, &st) && st.st_size > 0) {
            void *p = mmap(nullptr, (size_t)st.st_size, PROT_READ, MAP_PRIVATE, fd, 0);
            if (p != MAP_FAILED) { data = (const uint8_t *)p; size = (size_t)st.st_size; }
        }
        ::close(fd);
        return data != nullptr;
    }
    ~Mapped() { if (data) munmap((void *)data, size); }
};

struct Decoder {
    mp3dec_ex_t d;
    bool ok;
    explicit Decoder(const Mapped &m) { ok = !mp3dec_ex_open_buf(&d, m.data, m.size, MP3D_SEEK_TO_SAMPLE); }
    ~Decoder() { if (ok) mp3dec_ex_close(&d); }
    Decoder(const Decoder &) = delete;
    int channels() const { return d.info.channels; }
    int rate() const { return d.info.hz; }
    uint64_t frames() const { return d.info.channels ? d.samples / d.info.channels : 0; }
    size_t read(float *buf, size_t n) { return mp3dec_ex_read(&d, buf, n * channels()) / channels(); }
    bool failed() const { return d.last_error != 0; }
};

struct Meter {
    ebur128_state *st;
    int ch;
    Meter(int channels, int rate, bool peak) : ch(channels) {
        st = ebur128_init((unsigned)channels, (unsigned long)rate,
                          EBUR128_MODE_I | EBUR128_MODE_HISTOGRAM | (peak ? EBUR128_MODE_TRUE_PEAK : 0));
        // Mono files play on both speakers, so they count as such.
        if (st && channels == 1) ebur128_set_channel(st, 0, EBUR128_DUAL_MONO);
    }
    ~Meter() { if (st) ebur128_destroy(&st); }
    Meter(const Meter &) = delete;
    void add(const float *b, size_t n) { ebur128_add_frames_float(st, b, n); }
    double lufs() { double v; return ebur128_loudness_global(st, &v) ? -HUGE_VAL : v; }
    double peak() {
        double m = 0, v;
        for (int c = 0; c < ch; ++c) if (!ebur128_true_peak(st, (unsigned)c, &v)) m = std::max(m, v);
        return m;
    }
};

struct Progress {
    dn_progress cb; void *user; double from = 0, to = 0;
    void range(double a, double b) { from = a; to = b; }
    bool cancelled(uint64_t done, uint64_t total) {
        double f = total ? std::min(1.0, (double)done / (double)total) : 1.0;
        return cb && cb(user, from + (to - from) * f);
    }
};

struct FrameStats { uint64_t frames = 0, kbps = 0; uint64_t count[641] = {0}; int layer = 0; };

int on_frame(void *user, const uint8_t *, int, int, size_t, uint64_t, mp3dec_frame_info_t *i) {
    auto *s = (FrameStats *)user;
    s->frames++; s->kbps += (uint64_t)i->bitrate_kbps; s->layer = i->layer;
    if (i->bitrate_kbps >= 0 && i->bitrate_kbps <= 640) s->count[i->bitrate_kbps]++;
    return 0;
}

// Runs the whole file through gain (and limiter), handing exactly
// `frames()` output frames to `sink`. Returns DN_OK or an error.
template <class Sink>
int render(const Mapped &m, double gain, bool limit, double ceiling, Progress &pr, Sink sink) {
    auto dec = std::make_unique<Decoder>(m);
    if (!dec->ok) return DN_E_FORMAT;
    const int ch = dec->channels();
    const uint64_t total = dec->frames();
    std::vector<float> buf(kBlock * ch);
    std::unique_ptr<Limiter> lim;
    size_t drop = 0;
    if (limit) { lim = std::make_unique<Limiter>(ch, dec->rate(), ceiling); drop = (size_t)lim->latency(); }
    uint64_t in = 0, out = 0;
    bool eof = false;
    while (true) {
        size_t n = 0;
        if (!eof) {
            n = dec->read(buf.data(), kBlock);
            if (n < kBlock) { eof = true; if (dec->failed()) return DN_E_FORMAT; }
            in += n;
        }
        if (n == 0) {                       // flush the limiter
            if (out >= in) break;
            n = kBlock;
            std::fill(buf.begin(), buf.end(), 0.f);
        }
        for (size_t i = 0; i < n * ch; ++i) buf[i] = (float)(buf[i] * gain);
        if (lim) lim->process(buf.data(), n);
        size_t skip = std::min(drop, n);
        drop -= skip;
        size_t len = (size_t)std::min<uint64_t>(n - skip, in - out);
        if (len) { int r = sink(buf.data() + skip * ch, len); if (r) return r; }
        out += len;
        if (pr.cancelled(out, total)) return DN_E_CANCELLED;
    }
    return DN_OK;
}

struct Encoder {
    lame_t l = nullptr;
    FILE *f = nullptr;
    std::vector<uint8_t> buf;
    ~Encoder() { if (l) lame_close(l); if (f) fclose(f); }
};

int encode(const Mapped &m, const Tags &tags, const char *out_path, int ch, int rate,
           const FrameStats &fs, int bitrate, double gain, bool limit, double ceiling, Progress &pr) {
    Encoder e;
    e.l = lame_init();
    if (!e.l) return DN_E_MEMORY;
    lame_set_num_channels(e.l, ch);
    lame_set_in_samplerate(e.l, rate);
    lame_set_out_samplerate(e.l, rate);
    lame_set_mode(e.l, ch == 1 ? MONO : JOINT_STEREO);
    lame_set_write_id3tag_automatic(e.l, 0);
    lame_set_bWriteVbrTag(e.l, 1);
    lame_set_findReplayGain(e.l, 0);
    lame_set_quality(e.l, 3);

    int mean = (int)((fs.kbps + fs.frames / 2) / fs.frames);
    int top = 0;
    for (int i = 1; i <= 640; ++i) if (fs.count[i] > fs.count[top]) top = i;
    bool cbr = fs.count[top] + 1 + fs.frames / 200 >= fs.frames;
    if (bitrate > 0) {
        lame_set_VBR(e.l, vbr_off);
        lame_set_brate(e.l, bitrate);
    } else if (cbr) {
        lame_set_VBR(e.l, vbr_off);
        lame_set_brate(e.l, top);
    } else {
        lame_set_VBR(e.l, vbr_mtrh);
        int per = ch == 1 ? mean * 2 : mean;
        lame_set_VBR_quality(e.l, per >= 210 ? 0.f : per >= 180 ? 1.f : per >= 155 ? 2.f : per >= 120 ? 4.f : 5.f);
    }
    if (lame_init_params(e.l) < 0) return DN_E_ENCODE;
    // LAME's presets quietly attenuate the input (up to -0.45 dB); undo that.
    const float undo = lame_get_scale(e.l) > 0 ? 1.f / lame_get_scale(e.l) : 1.f;

    e.f = fopen(out_path, "wb+");
    if (!e.f) return DN_E_WRITE;
    if (!tags.head.empty() && fwrite(tags.head.data(), 1, tags.head.size(), e.f) != tags.head.size()) return DN_E_WRITE;

    e.buf.resize(kBlock * 5 / 4 + 7200 * 4);
    std::vector<float> l(kBlock), r(kBlock);
    int rc = render(m, gain, limit, ceiling, pr, [&](const float *p, size_t n) {
        for (size_t i = 0; i < n; ++i) { l[i] = p[i * ch] * undo; r[i] = p[i * ch + ch - 1] * undo; }
        int b = lame_encode_buffer_ieee_float(e.l, l.data(), r.data(), (int)n, e.buf.data(), (int)e.buf.size());
        if (b < 0) return (int)DN_E_ENCODE;
        return fwrite(e.buf.data(), 1, (size_t)b, e.f) == (size_t)b ? (int)DN_OK : (int)DN_E_WRITE;
    });
    if (rc) return rc;
    int b = lame_encode_flush(e.l, e.buf.data(), (int)e.buf.size());
    if (b < 0) return DN_E_ENCODE;
    if (fwrite(e.buf.data(), 1, (size_t)b, e.f) != (size_t)b) return DN_E_WRITE;
    if (!tags.tail.empty() && fwrite(tags.tail.data(), 1, tags.tail.size(), e.f) != tags.tail.size()) return DN_E_WRITE;
    size_t t = lame_get_lametag_frame(e.l, e.buf.data(), e.buf.size());
    if (t > 0 && t <= e.buf.size()) {
        if (fseek(e.f, (long)tags.head.size(), SEEK_SET) || fwrite(e.buf.data(), 1, t, e.f) != t) return DN_E_WRITE;
    }
    if (fflush(e.f) || fsync(fileno(e.f))) return DN_E_WRITE;
    return DN_OK;
}

int normalize(const char *in_path, const char *out_path, const dn_options &opt, dn_result &res, Progress &pr) {
    Mapped src;
    if (!src.open(in_path)) return DN_E_OPEN;

    FrameStats fs;
    mp3dec_iterate_buf(src.data, src.size, on_frame, &fs);
    if (!fs.frames || fs.layer != 3) return DN_E_FORMAT;

    int ch, rate;
    uint64_t frames;
    {
        auto d = std::make_unique<Decoder>(src);
        if (!d->ok || d->channels() < 1 || d->channels() > 2 || d->rate() <= 0) return DN_E_FORMAT;
        ch = d->channels(); rate = d->rate(); frames = d->frames();
    }

    // Pass 1: measure.
    pr.range(0, 0.15);
    double in_lufs, in_peak;
    {
        Meter mt(ch, rate, true);
        if (!mt.st) return DN_E_MEMORY;
        int rc = render(src, 1.0, false, 1.0, pr, [&](const float *p, size_t n) { mt.add(p, n); return 0; });
        if (rc) return rc;
        in_lufs = mt.lufs(); in_peak = mt.peak();
    }
    res.in_lufs = res.out_lufs = in_lufs;
    res.in_peak_db = res.out_peak_db = to_db(in_peak);
    if (!(in_lufs > kSilenceLufs)) return DN_SKIPPED_SILENT;
    if (std::fabs(in_lufs - opt.target_lufs) <= opt.tolerance_lu) return DN_SKIPPED_ON_TARGET;

    // Pass 2: if peaks would pass the ceiling, limit and make up what that costs.
    const double ceiling = from_db(opt.ceiling_dbtp);
    double gain_db = opt.target_lufs - in_lufs;
    const bool limit = in_peak * from_db(gain_db) > ceiling;
    pr.range(0.15, 0.30);
    if (limit) {
        for (int i = 0; i < 4; ++i) {
            pr.range(0.15 + i * 0.0375, 0.15 + (i + 1) * 0.0375);
            Meter mt(ch, rate, false);
            if (!mt.st) return DN_E_MEMORY;
            int rc = render(src, from_db(gain_db), true, ceiling, pr, [&](const float *p, size_t n) { mt.add(p, n); return 0; });
            if (rc) return rc;
            double miss = opt.target_lufs - mt.lufs();
            if (std::fabs(miss) < 0.1) break;
            gain_db += std::min(miss * 1.2, 3.0);
        }
    }
    res.gain_db = gain_db;
    res.limited = limit;

    // Pass 3: encode.
    pr.range(0.30, 0.93);
    Tags tags = read_tags(src.data, src.size);
    int rc = encode(src, tags, out_path, ch, rate, fs, opt.bitrate_kbps, from_db(gain_db), limit, ceiling, pr);
    if (rc) return rc;

    // Pass 4: decode what was written; the original is about to be replaced by it.
    pr.range(0.93, 1.0);
    Mapped out;
    if (!out.open(out_path)) return DN_E_VERIFY;
    {
        auto d = std::make_unique<Decoder>(out);
        if (!d->ok || d->channels() != ch || d->rate() != rate) return DN_E_VERIFY;
        uint64_t got = d->frames();
        // Never shorter. At the very lowest bitrates LAME has no room for its
        // gapless tag, so up to a few frames of padding stay at the edges.
        if (got + 1152 < frames || got > frames + 4 * 1152) return DN_E_VERIFY;
    }
    Meter mt(ch, rate, true);
    if (!mt.st) return DN_E_MEMORY;
    uint64_t got = 0;
    rc = render(out, 1.0, false, 1.0, pr, [&](const float *p, size_t n) { mt.add(p, n); got += n; return 0; });
    if (rc) return rc == DN_E_CANCELLED ? rc : (int)DN_E_VERIFY;
    res.out_lufs = mt.lufs(); res.out_peak_db = to_db(mt.peak());
    if (got + 1152 < frames || !(std::fabs(res.out_lufs - opt.target_lufs) < 3.0)) return DN_E_VERIFY;
    return DN_OK;
}

}  // namespace

int dn_normalize(const char *in_path, const char *out_path, const dn_options *opt,
                 dn_result *res, dn_progress progress, void *user) {
    *res = dn_result{};
    Progress pr{progress, user};
    int rc;
    try { rc = normalize(in_path, out_path, *opt, *res, pr); }
    catch (const std::bad_alloc &) { rc = DN_E_MEMORY; }
    if (rc != DN_OK) unlink(out_path);
    return rc;
}
