// Desktop runner for the same engine the app uses:
//   dn_cli in.mp3 out.mp3 [target LUFS] [bitrate, 0 = like source]
#include "dn_core.h"
#include <cstdio>
#include <cstdlib>

int main(int argc, char **argv) {
    if (argc < 3) return 2;
    dn_options o{argc > 3 ? atof(argv[3]) : -14.0, -1.0, 0.5, argc > 4 ? atoi(argv[4]) : 0};
    dn_result r;
    int rc = dn_normalize(argv[1], argv[2], &o, &r, nullptr, nullptr);
    printf("rc=%d in=%.2f LUFS %.2f dBTP  out=%.2f LUFS %.2f dBTP  gain=%+.2f limited=%d\n",
           rc, r.in_lufs, r.in_peak_db, r.out_lufs, r.out_peak_db, r.gain_db, r.limited);
    return rc < 0;
}
