#pragma once
#ifdef __cplusplus
extern "C" {
#endif

enum {
    DN_OK = 0,             /* output written and verified */
    DN_SKIPPED_ON_TARGET = 1,
    DN_SKIPPED_SILENT = 2, /* silent, or too short to measure */
    DN_E_OPEN = -1,        /* cannot read input */
    DN_E_FORMAT = -2,      /* not an MP3 we can handle */
    DN_E_ENCODE = -3,
    DN_E_WRITE = -4,
    DN_E_VERIFY = -5,      /* output did not match the input */
    DN_E_CANCELLED = -6,
    DN_E_MEMORY = -7
};

typedef struct {
    double target_lufs;    /* e.g. -14 */
    double ceiling_dbtp;   /* e.g. -1 */
    double tolerance_lu;   /* already this close => skipped */
    int bitrate_kbps;      /* 0 = like the source */
} dn_options;

typedef struct {
    double in_lufs, in_peak_db;
    double out_lufs, out_peak_db;
    double gain_db;
    int limited;           /* 1 if the limiter was needed */
} dn_result;

/* progress 0..1; return non-zero to cancel */
typedef int (*dn_progress)(void *user, double progress);

int dn_normalize(const char *in_path, const char *out_path, const dn_options *opt,
                 dn_result *res, dn_progress progress, void *user);

#ifdef __cplusplus
}
#endif
