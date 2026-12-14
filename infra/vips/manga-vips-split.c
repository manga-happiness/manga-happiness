#define _POSIX_C_SOURCE 200809L
#include <errno.h>
#include <poll.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <vips/vips.h>

#define MAX_PARTS 10000
#define RECORD_SIZE 96
#define MEMORY_LIMIT (64 * G_GUINT64_CONSTANT(1024) * 1024)

typedef struct {
    int height;
    const char *extension;
    int quality;
} Part;

static atomic_int_fast64_t deadline;

/* Docker exec can disconnect during a blocking codec call. Watch the pipe independently. */
static gpointer watch_input(gpointer unused) {
    (void)unused;
    struct pollfd input = { .fd = STDIN_FILENO };
    for (;;) {
        int result = poll(&input, 1, 50);
        if (result > 0 || (result < 0 && errno != EINTR)) _exit(125);
        if (g_get_monotonic_time() >= atomic_load(&deadline)) _exit(124);
    }
}

static int number(const char *value, int maximum) {
    char *end;
    if (value == NULL || value[0] < '0' || value[0] > '9') return -1;
    errno = 0;
    long parsed = strtol(value, &end, 10);
    return errno == 0 && *end == '\0' && parsed <= maximum ? (int)parsed : -1;
}

static int read_record(char *record) {
    if (fgets(record, RECORD_SIZE, stdin) == NULL) return -1;
    size_t length = strlen(record);
    if (length == 0 || record[length - 1] != '\n') return -1;
    record[length - 1] = '\0';
    return 0;
}

static gboolean read_plan(Part *parts, int count, int height, gboolean jpeg_only) {
    int remaining = height;
    for (int i = 0; i < count; i++) {
        char record[RECORD_SIZE];
        if (read_record(record) != 0) return FALSE;
        g_auto(GStrv) fields = g_strsplit(record, " ", 4);
        if (g_strv_length(fields) != 3) return FALSE;
        int rows = number(fields[0], remaining);
        int quality = number(fields[2], 100);
        const char *extension;
        if (strcmp(fields[1], "jpg") == 0) extension = "jpg";
        else if (!jpeg_only && strcmp(fields[1], "webp") == 0) extension = "webp";
        else if (!jpeg_only && strcmp(fields[1], "png") == 0) extension = "png";
        else return FALSE;
        if (rows < 1 || quality < 1 || (jpeg_only && rows != parts[i].height)) return FALSE;
        parts[i] = (Part){ rows, extension, quality };
        remaining -= rows;
    }
    return remaining == 0;
}

static VipsImage *materialize(VipsImage *image, const char *directory) {
    guint64 pixel_bytes;
    guint64 row_bytes;
    if (!g_uint64_checked_mul(&pixel_bytes, vips_format_sizeof(image->BandFmt), image->Bands) ||
        !g_uint64_checked_mul(&row_bytes, pixel_bytes, image->Xsize)) return NULL;
    if (row_bytes <= MEMORY_LIMIT / (guint64)image->Ysize) return vips_image_copy_memory(image);

    g_autofree char *temporary = g_build_filename(directory, "decoded.v", NULL);
    if (vips_image_write_to_file(image, temporary, NULL) != 0) return NULL;
    return vips_image_new_from_file(temporary, "access", VIPS_ACCESS_RANDOM, NULL);
}

static int save_part(VipsImage *decoded, const char *directory, int index, int top, const Part *part) {
    g_autofree char *name = g_strdup_printf("part-%05d.%s", index + 1, part->extension);
    g_autofree char *path = g_build_filename(directory, name, NULL);
    VipsImage *crop = NULL;
    if (vips_extract_area(decoded, &crop, 0, top, decoded->Xsize, part->height, NULL) != 0) return -1;

    int result;
    if (strcmp(part->extension, "jpg") == 0) {
        VipsArrayDouble *white = vips_array_double_newv(3, 255.0, 255.0, 255.0);
        result = vips_jpegsave(crop, path, "Q", part->quality, "optimize_coding", TRUE,
            "background", white, "keep", VIPS_FOREIGN_KEEP_ICC, NULL);
        vips_area_unref(VIPS_AREA(white));
    } else if (strcmp(part->extension, "webp") == 0) {
        result = vips_webpsave(crop, path, "Q", part->quality, "keep", VIPS_FOREIGN_KEEP_ICC, NULL);
    } else {
        result = vips_pngsave(crop, path, "keep", VIPS_FOREIGN_KEEP_ICC, NULL);
    }
    g_object_unref(crop);
    return result;
}

static void write_parts(VipsImage *decoded, const char *directory, const Part *parts, int count) {
    int top = 0;
    for (int i = 0; i < count; i++) {
        if (save_part(decoded, directory, i, top, &parts[i]) != 0) {
            vips_error_clear();
            printf("PART %d\n", i);
            return;
        }
        top += parts[i].height;
    }
    puts("OK");
}

static int split_page(VipsImage *source, const char *directory) {
    VipsImage *decoded = NULL;
    g_autofree Part *parts = NULL;
    int height = source->Ysize;
    int pages = vips_image_get_n_pages(source);
    int previous_count = 0;
    int result = 1;

    printf("PAGE %d %d %d\n", source->Xsize, height, pages);
    for (int attempt = 0; attempt <= 2; attempt++) {
        char record[RECORD_SIZE];
        if (read_record(record) != 0) break;
        if (strcmp(record, "FINISH") == 0) {
            result = 0;
            break;
        }
        if (attempt == 2 || pages != 1) break;
        g_auto(GStrv) fields = g_strsplit(record, " ", 4);
        if (g_strv_length(fields) != 3 || strcmp(fields[0], "WRITE") != 0) break;
        int count = number(fields[1], MAX_PARTS);
        int budget_ms = number(fields[2], G_MAXINT);
        if (count < 2 || budget_ms < 1 || (attempt == 1 && count != previous_count)) break;
        if (attempt == 0) {
            atomic_store(&deadline, g_get_monotonic_time() + (gint64)budget_ms * 1000);
            parts = g_new0(Part, count);
        }
        if (!read_plan(parts, count, height, attempt == 1)) break;
        if (attempt == 0) {
            decoded = materialize(source, directory);
            g_clear_object(&source);
            if (decoded == NULL) break;
        }
        write_parts(decoded, directory, parts, count);
        previous_count = count;
    }
    g_clear_object(&source);
    g_clear_object(&decoded);
    return result;
}

int main(int argc, char **argv) {
    if (argc != 4) return 2;
    int inspection_ms = number(argv[3], G_MAXINT);
    if (inspection_ms < 1) return 2;

    setvbuf(stdout, NULL, _IOLBF, 0);
    atomic_init(&deadline, g_get_monotonic_time() + (gint64)inspection_ms * 1000);
    g_thread_unref(g_thread_new("watch-input", watch_input, NULL));

    if (VIPS_INIT(argv[0]) != 0) return 1;
    vips_concurrency_set(1);
    vips_cache_set_max(0);
    VipsImage *source = vips_image_new_from_file(argv[1], "access", VIPS_ACCESS_SEQUENTIAL,
        "fail_on", VIPS_FAIL_ON_ERROR, NULL);
    int result = source != NULL ? split_page(source, argv[2]) : 1;
    vips_shutdown();
    return result;
}
