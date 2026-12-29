// JNI shim between libghostty-vt and the Kotlin class GhosttyNative.
// One handle per terminal. Rows go to Kotlin as flat bytes: see README.md for the layout.
#include <ghostty/vt.h>
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

typedef struct { GhosttyTrackedGridRef ref; int bits; int exit; } Mark;
#define MAX_MARKS 512
#define MAX_LINKS 4096          // a power of 2
typedef struct { char* uri; uint32_t hash; int next; } Link;

typedef struct {
  GhosttyTerminal term;
  GhosttyRenderState st;
  GhosttyRenderStateRowIterator row_iter;
  GhosttyRenderStateRowCells row_cells;
  JavaVM* vm;
  jobject cb;          // global ref: the Kotlin callbacks
  jmethodID m_write;   // write(byte[])
  jmethodID m_bell;    // bell()
  jmethodID m_title;   // titleChanged()
  JNIEnv* env;         // valid only while a call from Kotlin runs
  jmethodID m_clip;    // clipboard(byte[])
  GhosttyTrackedGridRef anchor;  // follows the first active row: counts the rows that scroll into the history
  int64_t scrolled;
  int anchor_lost;               // a resize on the alternate screen: set the anchor again on the main screen
  int rows;
  uint32_t cell_w, cell_h;       // pixels, for size reports
  Mark marks[MAX_MARKS];         // OSC 133 events, each on a tracked row
  int nmarks;
  // OSC 8 URIs. The link id of a cell counts up from 1 and is never used again: Kotlin keeps rows with their ids. The newest MAX_LINKS
  // URIs stay, id at links[id % MAX_LINKS]. A heads entry is the newest id with that hash, Link.next the one before it.
  Link* links; int* heads; int nlinks;
  char* uri; size_t uri_cap;     // the URI that link_id reads
  int fs, fp, fn;                // finds CSI 22 t and CSI 23 t in the input (title stack)
  char* titles[10]; int ntitles;
  size_t max_scrollback;
  uint8_t* feed_buf; size_t feed_cap;
  uint8_t* extra_buf; size_t extra_cap;
  GhosttyCell* prev_cells;
  GhosttyRenderStateRowId* prev_ids;
  int32_t* prev_flags;
  uint8_t* prev_valid;
  int prev_rows, prev_cols;
  int palette_dirty;
  int force_full_rows;
  int marks_dirty;
} H;

static jclass g_string_cls = NULL;
static jmethodID g_string_ctor = NULL;
static jstring g_utf8 = NULL;

static void init_string_cache(JNIEnv* e) {
  if (g_string_cls) return;
  jclass sc = (*e)->FindClass(e, "java/lang/String");
  if (!sc) return;
  jmethodID ctor = (*e)->GetMethodID(e, sc, "<init>", "([BLjava/lang/String;)V");
  jstring cs = (*e)->NewStringUTF(e, "UTF-8");
  if (ctor && cs) {
    g_string_cls = (jclass)(*e)->NewGlobalRef(e, sc);
    g_string_ctor = ctor;
    g_utf8 = (jstring)(*e)->NewGlobalRef(e, cs);
  }
  (*e)->DeleteLocalRef(e, sc);
  if (cs) (*e)->DeleteLocalRef(e, cs);
}

#define CELL_BYTES 24
#define ROW_FLAG_WRAPPED 1
#define ROW_MARKS_SHIFT 4       // bits 4 to 7: the MARK_* bits of Row.kt
#define ROW_EXIT_SHIFT 16       // bits 16 to 31: exit code + 1, 0 for none

// ---- callbacks (run inside feed) ----

static void on_write(GhosttyTerminal t, void* ud, const uint8_t* data, size_t len) {
  (void)t; H* h = ud; JNIEnv* e = h->env; if (!e || !len) return;
  jbyteArray a = (*e)->NewByteArray(e, (jsize)len);
  (*e)->SetByteArrayRegion(e, a, 0, (jsize)len, (const jbyte*)data);
  (*e)->CallVoidMethod(e, h->cb, h->m_write, a);
  (*e)->DeleteLocalRef(e, a);
}
static void on_bell(GhosttyTerminal t, void* ud) {
  (void)t; H* h = ud; if (h->env) (*h->env)->CallVoidMethod(h->env, h->cb, h->m_bell);
}
static void on_title(GhosttyTerminal t, void* ud) {
  (void)t; H* h = ud; if (h->env) (*h->env)->CallVoidMethod(h->env, h->cb, h->m_title);
}

static bool on_size(GhosttyTerminal t, void* ud, GhosttySizeReportSize* o) {
  H* h = ud; uint16_t c = 0, r = 0;
  ghostty_terminal_get(t, GHOSTTY_TERMINAL_DATA_COLS, &c); ghostty_terminal_get(t, GHOSTTY_TERMINAL_DATA_ROWS, &r);
  o->columns = c; o->rows = r; o->cell_width = h->cell_w; o->cell_height = h->cell_h;
  return true;
}
// The answers of the old core: VT220 with ANSI color, "1;10;0" for the secondary.
static bool on_da(GhosttyTerminal t, void* ud, GhosttyDeviceAttributes* o) {
  (void)t; (void)ud;
  memset(o, 0, sizeof *o);
  o->primary.conformance_level = 62; o->primary.features[0] = GHOSTTY_DA_FEATURE_ANSI_COLOR; o->primary.num_features = 1;
  o->secondary.device_type = 1; o->secondary.firmware_version = 10;
  return true;
}
static void on_clip(GhosttyTerminal t, void* ud, const GhosttyClipboardWrite* w) {
  (void)t; H* h = ud; JNIEnv* e = h->env;
  if (!e || !w->contents_len) return;
  const GhosttyClipboardContent* c = &w->contents[0];  // OSC 52 sends one text entry
  jbyteArray a = (*e)->NewByteArray(e, (jsize)c->data.len);
  (*e)->SetByteArrayRegion(e, a, 0, (jsize)c->data.len, (const jbyte*)c->data.ptr);
  (*e)->CallVoidMethod(e, h->cb, h->m_clip, a);
  (*e)->DeleteLocalRef(e, a);
  GhosttyClipboardWriteReply rp; memset(&rp, 0, sizeof rp);
  rp.size = sizeof rp; rp.result = GHOSTTY_CLIPBOARD_WRITE_RESULT_SUCCESS;
  w->reply(w, &rp);
}

// ---- OSC 133 marks: one tracked row for each row that has an event ----

static int screen_y(GhosttyTrackedGridRef r) {
  GhosttyPointCoordinate pc;
  return ghostty_tracked_grid_ref_point(r, GHOSTTY_POINT_TAG_SCREEN, &pc) == GHOSTTY_SUCCESS ? (int)pc.y : -1;
}

static void on_prompt(GhosttyTerminal t, void* ud, const GhosttyTerminalSemanticPrompt* ev) {
  H* h = ud;
  int bit = ev->kind == GHOSTTY_SEMANTIC_PROMPT_PROMPT_START ? 1 : ev->kind == GHOSTTY_SEMANTIC_PROMPT_INPUT_START ? 2
          : ev->kind == GHOSTTY_SEMANTIC_PROMPT_OUTPUT_START ? 4 : ev->kind == GHOSTTY_SEMANTIC_PROMPT_COMMAND_END ? 8 : 0;
  if (!bit) return;
  uint16_t cy = 0; size_t hist = 0;
  ghostty_terminal_get(t, GHOSTTY_TERMINAL_DATA_CURSOR_Y, &cy); ghostty_terminal_get(t, GHOSTTY_TERMINAL_DATA_SCROLLBACK_ROWS, &hist);
  int y = (int)hist + cy;
  Mark* m = NULL;
  for (int i = h->nmarks - 1; i >= 0 && i >= h->nmarks - 4; i--) if (screen_y(h->marks[i].ref) == y) { m = &h->marks[i]; break; }
  if (!m) {
    if (h->nmarks == MAX_MARKS) { ghostty_tracked_grid_ref_free(h->marks[0].ref); memmove(h->marks, h->marks + 1, sizeof(Mark) * (MAX_MARKS - 1)); h->nmarks--; }
    m = &h->marks[h->nmarks++]; m->bits = 0; m->exit = -1; m->ref = NULL;
    GhosttyPoint p; memset(&p, 0, sizeof p); p.tag = GHOSTTY_POINT_TAG_ACTIVE; p.value.coordinate.y = cy;
    ghostty_terminal_grid_ref_track(t, p, &m->ref);
  }
  m->bits |= bit;
  if (bit == 8 && ev->has_exit_code) m->exit = ev->exit_code;
  h->marks_dirty = 1;
}

// ---- helpers ----

static int link_kept(H* h, int id) { return id > 0 && id <= h->nlinks && id > h->nlinks - MAX_LINKS; }
static int link_id(H* h, const GhosttyGridRef* ref) {
  size_t n = 0;
  int r = ghostty_grid_ref_hyperlink_uri(ref, (uint8_t*)h->uri, h->uri_cap, &n);
  if (r == GHOSTTY_OUT_OF_SPACE && n) {
    char* u = realloc(h->uri, n + 256); if (!u) return 0;
    h->uri = u; h->uri_cap = n + 256;
    r = ghostty_grid_ref_hyperlink_uri(ref, (uint8_t*)h->uri, h->uri_cap, &n);
  }
  if (r != GHOSTTY_SUCCESS || !n) return 0;
  if (!h->links) {
    h->links = calloc(MAX_LINKS, sizeof(Link)); h->heads = calloc(MAX_LINKS, sizeof(int));
    if (!h->links || !h->heads) { free(h->links); free(h->heads); h->links = NULL; h->heads = NULL; return 0; }
  }
  uint32_t hash = 2166136261u;
  for (size_t i = 0; i < n; i++) hash = (hash ^ (uint8_t)h->uri[i]) * 16777619u;
  int* head = &h->heads[(hash ^ hash >> 16) % MAX_LINKS];
  // The ids of a chain only go down, so the first one that is no longer kept ends it.
  for (int id = *head; link_kept(h, id); id = h->links[id % MAX_LINKS].next) {
    Link* l = &h->links[id % MAX_LINKS];
    if (l->hash == hash && strlen(l->uri) == n && !memcmp(l->uri, h->uri, n)) return id;
  }
  char* u = malloc(n + 1); if (!u) return 0;
  memcpy(u, h->uri, n); u[n] = 0;
  Link* l = &h->links[++h->nlinks % MAX_LINKS];
  free(l->uri);
  l->uri = u; l->hash = hash; l->next = *head;
  return *head = h->nlinks;
}

static int mode_on(H* h, GhosttyMode m) {
  GhosttyTerminalModeConfig c; memset(&c, 0, sizeof c); c.mode = m;
  if (ghostty_terminal_get(h->term, GHOSTTY_TERMINAL_DATA_MODE, &c) != GHOSTTY_SUCCESS) return 0;
  return c.value ? 1 : 0;
}

// The color and style layout of Style.kt: fg 25 bits, bg 25 bits from bit 25, flags from bit 50.
static int32_t color_code(GhosttyStyleColor c) {
  if (c.tag == GHOSTTY_STYLE_COLOR_PALETTE) return c.value.palette + 1;
  if (c.tag == GHOSTTY_STYLE_COLOR_RGB) return (1 << 24) | (c.value.rgb.r << 16) | (c.value.rgb.g << 8) | c.value.rgb.b;
  return 0;
}

static int64_t pack_style(const GhosttyStyle* s, int32_t fg_override, int32_t bg_override) {
  int64_t fg = fg_override >= 0 ? fg_override : color_code(s->fg_color);
  int64_t bg = bg_override >= 0 ? bg_override : color_code(s->bg_color);
  int64_t v = (fg & 0x1FFFFFF) | ((bg & 0x1FFFFFF) << 25);
  GhosttyStyleFlags f = s->flags;
  if (f & GHOSTTY_STYLE_FLAG_BOLD) v |= 1LL << 50;
  if (f & GHOSTTY_STYLE_FLAG_FAINT) v |= 1LL << 51;
  if (f & GHOSTTY_STYLE_FLAG_ITALIC) v |= 1LL << 52;
  if (f & GHOSTTY_STYLE_FLAG_BLINK) v |= 1LL << 53;
  if (f & GHOSTTY_STYLE_FLAG_INVERSE) v |= 1LL << 54;
  if (f & GHOSTTY_STYLE_FLAG_INVISIBLE) v |= 1LL << 55;
  if (f & GHOSTTY_STYLE_FLAG_STRIKETHROUGH) v |= 1LL << 56;
  if (f & GHOSTTY_STYLE_FLAG_OVERLINE) v |= 1LL << 57;
  v |= (int64_t)((f >> GHOSTTY_STYLE_UNDERLINE_SHIFT) & 7) << 59;
  return v;
}

static void put32(uint8_t* p, int32_t v) { memcpy(p, &v, 4); }
static void put64(uint8_t* p, int64_t v) { memcpy(p, &v, 8); }

// The view names a line by a number that only grows: rows scrolled so far plus the row. libghostty has no such
// counter, so an anchor on the first active row tells how far that row moved into the history after a write.
static void anchor_reset(H* h) {
  GhosttyPoint p; memset(&p, 0, sizeof p); p.tag = GHOSTTY_POINT_TAG_ACTIVE;
  if (h->anchor) ghostty_tracked_grid_ref_set(h->anchor, h->term, p);
  else ghostty_terminal_grid_ref_track(h->term, p, &h->anchor);
}

static void anchor_update(H* h) {
  int scr = 0; ghostty_terminal_get(h->term, GHOSTTY_TERMINAL_DATA_ACTIVE_SCREEN, &scr);
  if (scr == GHOSTTY_TERMINAL_SCREEN_ALTERNATE) return;  // the alternate screen has no history
  if (h->anchor_lost) { h->anchor_lost = 0; anchor_reset(h); return; }
  size_t hist = 0; ghostty_terminal_get(h->term, GHOSTTY_TERMINAL_DATA_SCROLLBACK_ROWS, &hist);
  GhosttyPointCoordinate pc;
  if (ghostty_tracked_grid_ref_point(h->anchor, GHOSTTY_POINT_TAG_SCREEN, &pc) == GHOSTTY_SUCCESS) {
    if (hist >= pc.y) h->scrolled += (int64_t)(hist - pc.y);
  } else {
    h->scrolled += h->rows;  // the anchor row left the history in one write: at least one screen scrolled
  }
  anchor_reset(h);
}

// CSI 22 t pushes the title and CSI 23 t pops it. The library has no title stack, so the shim finds the two
// sequences in the input, feeds the bytes up to the final "t", and then acts. Returns 22 or 23 at that byte.
static int title_stack_step(H* h, uint8_t b) {
  switch (h->fs) {
    case 0: if (b == 0x1b) h->fs = 1; return 0;
    case 1:
      if (b == ']' || b == 'c') h->palette_dirty = 1;
      if (b == 'c') h->force_full_rows = 1;
      h->fs = b == '[' ? 2 : b == 0x1b ? 1 : 0; h->fp = 0; h->fn = 0; return 0;
    default:
      if (b >= '0' && b <= '9') { if (!h->fn && h->fp < 1000) h->fp = h->fp * 10 + (b - '0'); return 0; }
      if (b == ';') { h->fn = 1; return 0; }
      h->fs = b == 0x1b ? 1 : 0;
      return b == 't' && (h->fp == 22 || h->fp == 23) ? h->fp : 0;
  }
}

static void title_stack(H* h, int k) {
  if (k == 22) {
    GhosttyString s; memset(&s, 0, sizeof s);
    ghostty_terminal_get(h->term, GHOSTTY_TERMINAL_DATA_TITLE, &s);
    char* c = malloc(s.len + 1); if (!c) return;
    memcpy(c, s.ptr, s.len); c[s.len] = 0;
    if (h->ntitles == 10) { free(h->titles[0]); memmove(h->titles, h->titles + 1, sizeof(char*) * 9); h->ntitles--; }
    h->titles[h->ntitles++] = c;
  } else if (h->ntitles) {
    char* c = h->titles[--h->ntitles];
    GhosttyString s = { (const uint8_t*)c, strlen(c) };
    ghostty_terminal_set(h->term, GHOSTTY_TERMINAL_OPT_TITLE, &s);
    free(c);
    on_title(h->term, h);
  }
}

// ---- JNI ----

#define J(name) JNIEXPORT JNICALL Java_com_spizganed_mtty_term_GhosttyNative_##name

jlong J(nCreate)(JNIEnv* e, jclass k, jint cols, jint rows, jlong scrollback_lines, jobject cb) {
  (void)k;
  H* h = calloc(1, sizeof *h);
  if (!h) return 0;
  if (ghostty_terminal_new(NULL, &h->term, (uint16_t)cols, (uint16_t)rows) != GHOSTTY_SUCCESS) { free(h); return 0; }
  init_string_cache(e);
  ghostty_render_state_new(NULL, &h->st);
  ghostty_render_state_row_iterator_new(NULL, &h->row_iter);
  ghostty_render_state_row_cells_new(NULL, &h->row_cells);
  h->rows = rows;
  h->max_scrollback = (size_t)scrollback_lines;
  h->palette_dirty = 1;
  h->force_full_rows = 1;
  (*e)->GetJavaVM(e, &h->vm);
  h->cb = (*e)->NewGlobalRef(e, cb);
  jclass c = (*e)->GetObjectClass(e, cb);
  h->m_write = (*e)->GetMethodID(e, c, "write", "([B)V");
  h->m_bell = (*e)->GetMethodID(e, c, "bell", "()V");
  h->m_title = (*e)->GetMethodID(e, c, "titleChanged", "()V");
  h->m_clip = (*e)->GetMethodID(e, c, "clipboard", "([B)V");
  size_t sb = SIZE_MAX, lines = (size_t)scrollback_lines;
  ghostty_terminal_set(h->term, GHOSTTY_TERMINAL_OPT_SCROLLBACK_MAX_BYTES, &sb);
  ghostty_terminal_set(h->term, GHOSTTY_TERMINAL_OPT_SCROLLBACK_MAX_LINES, &lines);
  ghostty_terminal_set(h->term, GHOSTTY_TERMINAL_OPT_USERDATA, h);
  ghostty_terminal_set(h->term, GHOSTTY_TERMINAL_OPT_WRITE_PTY, (const void*)on_write);
  ghostty_terminal_set(h->term, GHOSTTY_TERMINAL_OPT_BELL, (const void*)on_bell);
  ghostty_terminal_set(h->term, GHOSTTY_TERMINAL_OPT_TITLE_CHANGED, (const void*)on_title);
  ghostty_terminal_set(h->term, GHOSTTY_TERMINAL_OPT_SIZE, (const void*)on_size);
  ghostty_terminal_set(h->term, GHOSTTY_TERMINAL_OPT_DEVICE_ATTRIBUTES, (const void*)on_da);
  ghostty_terminal_set(h->term, GHOSTTY_TERMINAL_OPT_CLIPBOARD_WRITE, (const void*)on_clip);
  ghostty_terminal_set(h->term, GHOSTTY_TERMINAL_OPT_SEMANTIC_PROMPT, (const void*)on_prompt);
  anchor_reset(h);
  return (jlong)(intptr_t)h;
}

void J(nFree)(JNIEnv* e, jclass k, jlong hp) {
  (void)k; H* h = (H*)(intptr_t)hp; if (!h) return;
  ghostty_tracked_grid_ref_free(h->anchor);
  for (int i = 0; i < h->nmarks; i++) ghostty_tracked_grid_ref_free(h->marks[i].ref);
  if (h->links) for (int i = 0; i < MAX_LINKS; i++) free(h->links[i].uri);
  for (int i = 0; i < h->ntitles; i++) free(h->titles[i]);
  free(h->links); free(h->heads); free(h->uri); free(h->feed_buf); free(h->extra_buf);
  free(h->prev_cells); free(h->prev_ids); free(h->prev_flags); free(h->prev_valid);
  ghostty_render_state_row_cells_free(h->row_cells);
  ghostty_render_state_row_iterator_free(h->row_iter);
  ghostty_render_state_free(h->st);
  ghostty_terminal_free(h->term);
  (*e)->DeleteGlobalRef(e, h->cb);
  free(h);
}

void J(nFeed)(JNIEnv* e, jclass k, jlong hp, jbyteArray data, jint off, jint len) {
  (void)k; H* h = (H*)(intptr_t)hp;
  if (len <= 0) return;
  if ((size_t)len > h->feed_cap) {
    size_t cap = (size_t)len < 4096 ? 4096 : (size_t)len;
    uint8_t* nb = realloc(h->feed_buf, cap);
    if (!nb) return;
    h->feed_buf = nb; h->feed_cap = cap;
  }
  jbyte* p = (*e)->GetPrimitiveArrayCritical(e, data, NULL);
  if (!p) return;
  // Callbacks call back into Java: copy first, then release the array.
  memcpy(h->feed_buf, p + off, (size_t)len);
  (*e)->ReleasePrimitiveArrayCritical(e, data, p, JNI_ABORT);
  uint8_t* copy = h->feed_buf;
  h->env = e;
  // The scroll count needs an anchor row that stays in the history. Flush before a write can push it out.
  uint16_t cols = 0; ghostty_terminal_get(h->term, GHOSTTY_TERMINAL_DATA_COLS, &cols);
  size_t chunk_rows = h->max_scrollback >= 8 ? h->max_scrollback / 2 : 32;
  if (chunk_rows > 1000) chunk_rows = 1000;
  size_t max_bytes = (size_t)(cols ? cols : 80) * chunk_rows;
  int from = 0, i = 0;
  size_t lf = 0;
  while (i < len) {
    if (h->fs == 0) {
      uint8_t* esc = memchr(copy + i, 0x1b, (size_t)(len - i));
      int next_esc = esc ? (int)(esc - copy) : len;
      // Plain text [i, next_esc): skip at SIMD speed; only scan for newlines if this chunk could hit chunk_rows.
      if ((size_t)(next_esc - from) < chunk_rows) {
        i = next_esc;
      } else {
        while (i < next_esc) {
          size_t rem_bytes = (size_t)(from) + max_bytes > (size_t)i ? (size_t)from + max_bytes - (size_t)i : 0;
          int limit = (size_t)(next_esc - i) < rem_bytes ? next_esc : i + (int)rem_bytes;
          uint8_t* nl = limit > i ? memchr(copy + i, '\n', (size_t)(limit - i)) : NULL;
          if (nl) {
            i = (int)(nl - copy) + 1;
            lf++;
            if (lf >= chunk_rows || (size_t)(i - from) >= max_bytes) {
              ghostty_terminal_vt_write(h->term, copy + from, (size_t)(i - from));
              anchor_update(h);
              from = i; lf = 0;
            }
          } else {
            i = limit;
            if ((size_t)(i - from) >= max_bytes) {
              ghostty_terminal_vt_write(h->term, copy + from, (size_t)(i - from));
              anchor_update(h);
              from = i; lf = 0;
            }
          }
        }
      }
      if (i >= len) break;
    }
    if (copy[i] == '\n') lf++;
    int ts = title_stack_step(h, copy[i]);
    i++;
    if (!ts && lf < chunk_rows && (size_t)(i - from) < max_bytes) continue;
    ghostty_terminal_vt_write(h->term, copy + from, (size_t)(i - from));
    anchor_update(h);
    from = i; lf = 0;
    if (ts) title_stack(h, ts);
  }
  if (from < len) { ghostty_terminal_vt_write(h->term, copy + from, (size_t)(len - from)); anchor_update(h); }
  h->env = NULL;
}

void J(nResize)(JNIEnv* e, jclass k, jlong hp, jint cols, jint rows) {
  (void)k; H* h = (H*)(intptr_t)hp; h->env = e;
  ghostty_terminal_resize(h->term, (uint16_t)cols, (uint16_t)rows, 0, 0);
  h->rows = rows;
  h->force_full_rows = 1;
  h->prev_rows = 0;
  // A reflow moves rows between the history and the screen: not counted. On the alternate screen (the keyboard opens in vim)
  // the anchor must not move to that screen: `scrolled` then jumped by the whole history at the return.
  int scr = 0; ghostty_terminal_get(h->term, GHOSTTY_TERMINAL_DATA_ACTIVE_SCREEN, &scr);
  if (scr == GHOSTTY_TERMINAL_SCREEN_ALTERNATE) h->anchor_lost = 1; else anchor_reset(h);
  h->env = NULL;
}

static int resolve_marks(H* h, int* my) {
  for (int i = 0; i < h->nmarks; ) {
    my[i] = screen_y(h->marks[i].ref);
    if (my[i] < 0) {
      ghostty_tracked_grid_ref_free(h->marks[i].ref);
      memmove(h->marks + i, h->marks + i + 1, sizeof(Mark) * (size_t)(h->nmarks - i - 1)); h->nmarks--;
      memmove(my + i, my + i + 1, sizeof(int) * (size_t)(h->nmarks - i));
    } else i++;
  }
  return h->nmarks;
}

static int32_t row_marks_flags(const H* h, const int* my, int sy) {
  int32_t flags = 0;
  for (int i = 0; i < h->nmarks; i++) if (my[i] == sy) {
    flags |= h->marks[i].bits << ROW_MARKS_SHIFT;
    if (h->marks[i].exit >= 0 && h->marks[i].exit < 65535) flags |= (h->marks[i].exit + 1) << ROW_EXIT_SHIFT;
  }
  return flags;
}

static int append_extra(H* h, size_t* xbytes, const uint32_t* cps, size_t count) {
  size_t need = *xbytes + 4 + count * 4;
  if (need > h->extra_cap) {
    size_t cap = h->extra_cap ? h->extra_cap * 2 : 4096;
    while (cap < need) cap *= 2;
    uint8_t* nb = realloc(h->extra_buf, cap);
    if (!nb) return 0;
    h->extra_buf = nb; h->extra_cap = cap;
  }
  put32(h->extra_buf + *xbytes, (int32_t)count);
  memcpy(h->extra_buf + *xbytes + 4, cps, count * 4);
  *xbytes = need;
  return 1;
}

// Reads only dirty active-screen rows from the render state into `buf`.
// `scroll_delta` is the number of rows Kotlin already rotated `screen` up by (0 if none).
// Layout: i32 count, then `count` rows of (i32 y, i32 flags, cols * 24B cells),
// then i32 xcount, then xcount entries of (i32 len, u32 cps[len]).
// Returns `count` (0 when clean), or -1 if the buffer is too small.
jint J(nReadDirtyRows)(JNIEnv* e, jclass k, jlong hp, jobject buf, jint scroll_delta, jboolean force_full) {
  (void)k; H* h = (H*)(intptr_t)hp;
  GhosttyRenderStateDirty dirty = GHOSTTY_RENDER_STATE_DIRTY_FALSE;
  ghostty_render_state_get(h->st, GHOSTTY_RENDER_STATE_DATA_DIRTY, &dirty);
  int hard_full = force_full || h->force_full_rows;
  int full = hard_full || dirty == GHOSTTY_RENDER_STATE_DIRTY_FULL;
  if (!full && dirty == GHOSTTY_RENDER_STATE_DIRTY_FALSE && !h->marks_dirty && scroll_delta == 0) return 0;

  uint8_t* out = (*e)->GetDirectBufferAddress(e, buf);
  size_t cap = (size_t)(*e)->GetDirectBufferCapacity(e, buf);
  uint16_t cols = 0, rows = 0;
  ghostty_render_state_get(h->st, GHOSTTY_RENDER_STATE_DATA_COLS, &cols);
  ghostty_render_state_get(h->st, GHOSTTY_RENDER_STATE_DATA_ROWS, &rows);
  if (!rows || !cols) {
    ghostty_render_state_clean(h->st);
    h->force_full_rows = 0; h->marks_dirty = 0; h->prev_rows = 0;
    return 0;
  }
  size_t row_bytes = 8 + (size_t)cols * CELL_BYTES;
  if (!out || cap < 8 + row_bytes) return -1;

  int can_skip = !hard_full && h->prev_rows == (int)rows && h->prev_cols == (int)cols;
  if (h->prev_rows != (int)rows || h->prev_cols != (int)cols) {
    free(h->prev_cells); free(h->prev_ids); free(h->prev_flags); free(h->prev_valid);
    h->prev_cells = malloc((size_t)rows * (size_t)cols * sizeof(GhosttyCell));
    h->prev_ids = malloc((size_t)rows * sizeof(GhosttyRenderStateRowId));
    h->prev_flags = malloc((size_t)rows * sizeof(int32_t));
    h->prev_valid = calloc((size_t)rows, 1);
    if (h->prev_cells && h->prev_ids && h->prev_flags && h->prev_valid) {
      h->prev_rows = rows; h->prev_cols = cols;
    } else {
      free(h->prev_cells); free(h->prev_ids); free(h->prev_flags); free(h->prev_valid);
      h->prev_cells = NULL; h->prev_ids = NULL; h->prev_flags = NULL; h->prev_valid = NULL;
      h->prev_rows = 0; h->prev_cols = 0;
    }
    can_skip = 0;
  } else if (scroll_delta > 0 && scroll_delta < (int)rows && h->prev_valid) {
    int keep = (int)rows - scroll_delta;
    memmove(h->prev_cells, h->prev_cells + (size_t)scroll_delta * cols, (size_t)keep * cols * sizeof(GhosttyCell));
    memmove(h->prev_ids, h->prev_ids + scroll_delta, (size_t)keep * sizeof(GhosttyRenderStateRowId));
    memmove(h->prev_flags, h->prev_flags + scroll_delta, (size_t)keep * sizeof(int32_t));
    memmove(h->prev_valid, h->prev_valid + scroll_delta, (size_t)keep);
    memset(h->prev_valid + keep, 0, (size_t)scroll_delta);
  } else if (scroll_delta >= (int)rows && h->prev_valid) {
    memset(h->prev_valid, 0, (size_t)rows);
    can_skip = 0;
  }
  if (hard_full && h->prev_valid) memset(h->prev_valid, 0, (size_t)rows);

  size_t hist = 0;
  int my[MAX_MARKS];
  int marks_resolved = 0;
  if (h->nmarks > 0) {
    ghostty_terminal_get(h->term, GHOSTTY_TERMINAL_DATA_SCROLLBACK_ROWS, &hist);
    resolve_marks(h, my);
    marks_resolved = 1;
  }

  ghostty_render_state_get(h->st, GHOSTTY_RENDER_STATE_DATA_ROW_ITERATOR, &h->row_iter);
  int32_t count = 0, xcount = 0;
  size_t pos = 4, xbytes = 0;
  int use_next_dirty = !full && !h->marks_dirty && scroll_delta == 0 && dirty == GHOSTTY_RENDER_STATE_DIRTY_PARTIAL;
  uint16_t y = 0;
  for (uint16_t iter_y = 0; ; iter_y++) {
    if (use_next_dirty) {
      if (!ghostty_render_state_row_iterator_next_dirty(h->row_iter, &y)) break;
    } else {
      if (!ghostty_render_state_row_iterator_next(h->row_iter)) break;
      y = iter_y;
      if (!full) {
        bool rd = false;
        if (dirty == GHOSTTY_RENDER_STATE_DIRTY_PARTIAL)
          ghostty_render_state_row_get(h->row_iter, GHOSTTY_RENDER_STATE_ROW_DATA_DIRTY, &rd);
        if (!rd && !(h->prev_valid && !h->prev_valid[y])) {
          int has_m = 0;
          if (marks_resolved) {
            int sy = (int)hist + (int)y;
            for (int i = 0; i < h->nmarks; i++) if (my[i] == sy) { has_m = 1; break; }
          }
          if (!has_m) continue;
        }
      }
    }
    if (y >= rows) break;

    GhosttyRow raw_row = 0;
    ghostty_render_state_row_get(h->row_iter, GHOSTTY_RENDER_STATE_ROW_DATA_RAW, &raw_row);
    bool wrap = false, row_styled = false, row_link = false, row_grapheme = false;
    ghostty_row_get(raw_row, GHOSTTY_ROW_DATA_WRAP, &wrap);
    ghostty_row_get(raw_row, GHOSTTY_ROW_DATA_STYLED, &row_styled);
    ghostty_row_get(raw_row, GHOSTTY_ROW_DATA_HYPERLINK, &row_link);
    ghostty_row_get(raw_row, GHOSTTY_ROW_DATA_GRAPHEME, &row_grapheme);

    int32_t flags = wrap ? ROW_FLAG_WRAPPED : 0;
    if (marks_resolved) flags |= row_marks_flags(h, my, (int)hist + (int)y);

    GhosttyCellsView cv = { NULL, 0 };
    ghostty_render_state_row_get(h->row_iter, GHOSTTY_RENDER_STATE_ROW_DATA_CELLS_RAW, &cv);
    uint16_t ncells = cv.len < cols ? (uint16_t)cv.len : cols;

    GhosttyRenderStateRowId rid = { { 0, 0 } };
    if (h->prev_valid) {
      ghostty_render_state_row_get(h->row_iter, GHOSTTY_RENDER_STATE_ROW_DATA_ID, &rid);
      // Not a styled row: a cell names its style by a number, and a number that nobody uses any more goes to another style.
      if (can_skip && h->prev_valid[y] && !row_styled && !row_grapheme && !row_link && ncells == cols &&
          h->prev_flags[y] == flags &&
          h->prev_ids[y].bits[0] == rid.bits[0] && h->prev_ids[y].bits[1] == rid.bits[1] &&
          memcmp(h->prev_cells + (size_t)y * cols, cv.ptr, (size_t)cols * sizeof(GhosttyCell)) == 0) {
        continue;
      }
      if (!row_styled && !row_grapheme && !row_link && ncells == cols) {
        memcpy(h->prev_cells + (size_t)y * cols, cv.ptr, (size_t)cols * sizeof(GhosttyCell));
        h->prev_ids[y] = rid;
        h->prev_flags[y] = flags;
        h->prev_valid[y] = 1;
      } else {
        h->prev_valid[y] = 0;
      }
    }

    if (pos + row_bytes + 4 > cap) return -1;
    uint8_t* row = out + pos; pos += row_bytes;
    count++;
    put32(row, (int32_t)y);
    put32(row + 4, flags);

    if (row_styled || row_grapheme)
      ghostty_render_state_row_get(h->row_iter, GHOSTTY_RENDER_STATE_ROW_DATA_CELLS, &h->row_cells);

    GhosttyGridRef ref;
    int have_ref = 0;
    if (row_link) {
      GhosttyPoint pt; memset(&pt, 0, sizeof pt);
      pt.tag = GHOSTTY_POINT_TAG_ACTIVE; pt.value.coordinate.x = 0; pt.value.coordinate.y = (uint32_t)y;
      have_ref = ghostty_terminal_grid_ref(h->term, pt, &ref) == GHOSTTY_SUCCESS;
    }

    uint16_t last_sid = 0;
    int64_t last_style = 0;
    int32_t last_ul = 0;
    for (uint16_t x = 0; x < ncells; x++) {
      uint8_t* c = row + 8 + (size_t)x * CELL_BYTES;
      GhosttyCell cell = cv.ptr[x];
      if (cell == 0) { memset(c, 0, CELL_BYTES); continue; }

      int ctag = 0; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_CONTENT_TAG, &ctag);
      int32_t bg_override = -1;
      if (ctag == GHOSTTY_CELL_CONTENT_BG_COLOR_PALETTE) {
        uint8_t pi = 0; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_COLOR_PALETTE, &pi); bg_override = pi + 1;
      } else if (ctag == GHOSTTY_CELL_CONTENT_BG_COLOR_RGB) {
        GhosttyColorRgb rgb; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_COLOR_RGB, &rgb);
        bg_override = (1 << 24) | (rgb.r << 16) | (rgb.g << 8) | rgb.b;
      }

      int64_t packed_style = 0;
      int32_t ul_color = 0;
      if (row_styled) {
        uint16_t sid = 0; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_STYLE_ID, &sid);
        if (sid != 0) {
          if (sid != last_sid) {
            ghostty_render_state_row_cells_select(h->row_cells, x);
            GhosttyStyle sty; ghostty_style_default(&sty);
            ghostty_render_state_row_cells_get(h->row_cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_STYLE, &sty);
            last_sid = sid;
            last_style = pack_style(&sty, -1, -1);
            last_ul = ((sty.flags >> GHOSTTY_STYLE_UNDERLINE_SHIFT) & 7) ? color_code(sty.underline_color) : 0;
          }
          packed_style = last_style;
          ul_color = last_ul;
          if (bg_override >= 0)
            packed_style = (packed_style & ~(0x1FFFFFFLL << 25)) | (((int64_t)bg_override & 0x1FFFFFFLL) << 25);
        } else if (bg_override >= 0) {
          packed_style = ((int64_t)bg_override & 0x1FFFFFFLL) << 25;
        }
      } else if (bg_override >= 0) {
        packed_style = ((int64_t)bg_override & 0x1FFFFFFLL) << 25;
      }

      GhosttyCellWide wide = GHOSTTY_CELL_WIDE_NARROW; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_WIDE, &wide);
      int32_t cp = 0, extra = 0;
      if (wide == GHOSTTY_CELL_WIDE_SPACER_TAIL) cp = -1;
      else if (wide == GHOSTTY_CELL_WIDE_SPACER_HEAD) cp = 0;
      else if (ctag == GHOSTTY_CELL_CONTENT_CODEPOINT) {
        uint32_t base = 0; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_CODEPOINT, &base); cp = (int32_t)base;
      } else if (ctag == GHOSTTY_CELL_CONTENT_CODEPOINT_GRAPHEME) {
        ghostty_render_state_row_cells_select(h->row_cells, x);
        uint32_t g[16];
        GhosttyCodepointBuffer gb = { g, 16, 0 };
        GhosttyResult gr = ghostty_render_state_row_cells_get(
            h->row_cells, GHOSTTY_RENDER_STATE_ROW_CELLS_DATA_GRAPHEMES_BUF, &gb);
        if (gr == GHOSTTY_OUT_OF_SPACE) {
          uint32_t base = 0; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_CODEPOINT, &base); cp = (int32_t)base;
        } else if (gr == GHOSTTY_SUCCESS && gb.len > 0) {
          cp = (int32_t)g[0];
          if (gb.len > 1 && pos + 4 + xbytes + 4 + (gb.len - 1) * 4 <= cap &&
              append_extra(h, &xbytes, g + 1, gb.len - 1)) {
            extra = ++xcount;
          }
        }
      }

      int32_t lid = 0;
      if (have_ref) {
        bool has_link = false; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_HAS_HYPERLINK, &has_link);
        if (has_link) { GhosttyGridRef cr = ref; cr.x = x; lid = link_id(h, &cr); }
      }
      put32(c, cp); put32(c + 4, extra); put64(c + 8, packed_style);
      put32(c + 16, lid); put32(c + 20, ul_color);
    }
    if (ncells < cols) memset(row + 8 + (size_t)ncells * CELL_BYTES, 0, (size_t)(cols - ncells) * CELL_BYTES);
  }

  put32(out, count);
  if (pos + 4 + xbytes <= cap) {
    put32(out + pos, xcount);
    if (xbytes > 0) memcpy(out + pos + 4, h->extra_buf, xbytes);
  } else {
    put32(out + pos, 0);
  }
  ghostty_render_state_clean(h->st);
  h->force_full_rows = 0;
  h->marks_dirty = 0;
  return count;
}

// Reads only code points (-1 for wide tail, 0 for empty) for `count` rows from `first` of `tag` into `out_arr`.
jint J(nReadCodePoints)(JNIEnv* e, jclass k, jlong hp, jint tag, jint first, jint count, jintArray out_arr) {
  (void)k; H* h = (H*)(intptr_t)hp;
  uint16_t cols = 0;
  ghostty_terminal_get(h->term, GHOSTTY_TERMINAL_DATA_COLS, &cols);
  if (count <= 0 || cols == 0) return 0;
  jsize total = (jsize)((size_t)count * (size_t)cols);
  if ((*e)->GetArrayLength(e, out_arr) < total) return -1;
  jint* dst = (*e)->GetPrimitiveArrayCritical(e, out_arr, NULL);
  if (!dst) return -1;
  for (int r = 0; r < count; r++) {
    jint* row_dst = dst + (size_t)r * cols;
    GhosttyPoint pt; memset(&pt, 0, sizeof pt);
    pt.tag = (GhosttyPointTag)tag; pt.value.coordinate.x = 0; pt.value.coordinate.y = (uint32_t)(first + r);
    GhosttyGridRef ref;
    if (ghostty_terminal_grid_ref(h->term, pt, &ref) != GHOSTTY_SUCCESS) {
      memset(row_dst, 0, (size_t)cols * sizeof(jint));
      continue;
    }
    for (uint16_t x = 0; x < cols; x++) {
      GhosttyGridRef cr = ref; cr.x = x;
      GhosttyCell cell = 0; ghostty_grid_ref_cell(&cr, &cell);
      if (cell == 0) { row_dst[x] = 0; continue; }
      GhosttyCellWide wide = GHOSTTY_CELL_WIDE_NARROW; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_WIDE, &wide);
      if (wide == GHOSTTY_CELL_WIDE_SPACER_TAIL) { row_dst[x] = -1; continue; }
      if (wide == GHOSTTY_CELL_WIDE_SPACER_HEAD) { row_dst[x] = 0; continue; }
      int ctag = 0; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_CONTENT_TAG, &ctag);
      if (ctag == GHOSTTY_CELL_CONTENT_CODEPOINT || ctag == GHOSTTY_CELL_CONTENT_CODEPOINT_GRAPHEME) {
        uint32_t base = 0; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_CODEPOINT, &base);
        row_dst[x] = (jint)base;
      } else {
        row_dst[x] = 0;
      }
    }
  }
  (*e)->ReleasePrimitiveArrayCritical(e, out_arr, dst, 0);
  return total;
}

// Reads `count` rows from `first` of the coordinate system `tag` (0 active, 3 history) into a direct buffer.
// Layout per row: i32 flags (bit 0 wrapped, bits 4 to 7 marks, bits 16 to 31 exit code + 1), then cols cells of
// 24 bytes (i32 code point, i32 extra index, i64 style, i32 link id, i32 underline color).
// After all rows: i32 extra count, then for each extra: i32 code point count, u32 code points.
// A code point of -1 marks the tail of a wide character, 0 an empty cell. Returns the bytes written, or -1.
jint J(nReadRows)(JNIEnv* e, jclass k, jlong hp, jint tag, jint first, jint count, jobject buf) {
  (void)k; H* h = (H*)(intptr_t)hp;
  uint8_t* out = (*e)->GetDirectBufferAddress(e, buf);
  size_t cap = (size_t)(*e)->GetDirectBufferCapacity(e, buf);
  uint16_t cols = 0;
  ghostty_terminal_get(h->term, GHOSTTY_TERMINAL_DATA_COLS, &cols);
  size_t row_bytes = 4 + (size_t)cols * CELL_BYTES;
  size_t pos = 0, extras_at = row_bytes * (size_t)count;
  if (!out || cap < extras_at + 4) return -1;
  size_t hist = 0;
  int my[MAX_MARKS];
  int marks_resolved = 0;
  if (h->nmarks > 0) {
    ghostty_terminal_get(h->term, GHOSTTY_TERMINAL_DATA_SCROLLBACK_ROWS, &hist);
    resolve_marks(h, my);
    marks_resolved = 1;
  }
  size_t xpos = extras_at + 4; int32_t xcount = 0;
  for (int r = 0; r < count; r++) {
    uint8_t* row = out + pos; pos += row_bytes;
    GhosttyPoint pt; memset(&pt, 0, sizeof pt);
    pt.tag = (GhosttyPointTag)tag; pt.value.coordinate.x = 0; pt.value.coordinate.y = (uint32_t)(first + r);
    GhosttyGridRef ref;
    if (ghostty_terminal_grid_ref(h->term, pt, &ref) != GHOSTTY_SUCCESS) { memset(row, 0, row_bytes); continue; }
    GhosttyRow raw_row = 0; bool wrap = false, row_styled = false, row_link = false;
    ghostty_grid_ref_row(&ref, &raw_row);
    ghostty_row_get(raw_row, GHOSTTY_ROW_DATA_WRAP, &wrap);
    ghostty_row_get(raw_row, GHOSTTY_ROW_DATA_STYLED, &row_styled);
    ghostty_row_get(raw_row, GHOSTTY_ROW_DATA_HYPERLINK, &row_link);
    int32_t flags = wrap ? ROW_FLAG_WRAPPED : 0;
    if (marks_resolved) flags |= row_marks_flags(h, my, (tag == GHOSTTY_POINT_TAG_ACTIVE ? (int)hist : 0) + first + r);
    put32(row, flags);
    uint16_t last_sid = 0;
    int64_t last_style = 0;
    int32_t last_ul = 0;
    for (uint16_t x = 0; x < cols; x++) {
      uint8_t* c = row + 4 + (size_t)x * CELL_BYTES;
      GhosttyGridRef cr = ref; cr.x = x;
      GhosttyCell cell = 0; ghostty_grid_ref_cell(&cr, &cell);
      if (cell == 0) { memset(c, 0, CELL_BYTES); continue; }
      GhosttyCellWide wide = GHOSTTY_CELL_WIDE_NARROW; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_WIDE, &wide);
      int ctag = 0; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_CONTENT_TAG, &ctag);
      int32_t bg_override = -1;
      if (ctag == GHOSTTY_CELL_CONTENT_BG_COLOR_PALETTE) { uint8_t pi = 0; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_COLOR_PALETTE, &pi); bg_override = pi + 1; }
      else if (ctag == GHOSTTY_CELL_CONTENT_BG_COLOR_RGB) { GhosttyColorRgb rgb; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_COLOR_RGB, &rgb); bg_override = (1 << 24) | (rgb.r << 16) | (rgb.g << 8) | rgb.b; }
      int64_t packed_style = 0;
      int32_t ul_color = 0;
      if (row_styled) {
        uint16_t sid = 0; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_STYLE_ID, &sid);
        if (sid != 0) {
          if (sid != last_sid) {
            GhosttyStyle sty; ghostty_style_default(&sty);
            ghostty_grid_ref_style(&cr, &sty);
            last_sid = sid;
            last_style = pack_style(&sty, -1, -1);
            last_ul = ((sty.flags >> GHOSTTY_STYLE_UNDERLINE_SHIFT) & 7) ? color_code(sty.underline_color) : 0;
          }
          packed_style = last_style;
          ul_color = last_ul;
          if (bg_override >= 0)
            packed_style = (packed_style & ~(0x1FFFFFFLL << 25)) | (((int64_t)bg_override & 0x1FFFFFFLL) << 25);
        } else if (bg_override >= 0) {
          packed_style = ((int64_t)bg_override & 0x1FFFFFFLL) << 25;
        }
      } else if (bg_override >= 0) {
        packed_style = ((int64_t)bg_override & 0x1FFFFFFLL) << 25;
      }
      int32_t cp = 0, extra = 0;
      if (wide == GHOSTTY_CELL_WIDE_SPACER_TAIL) cp = -1;
      else if (wide == GHOSTTY_CELL_WIDE_SPACER_HEAD) cp = 0;
      else if (ctag == GHOSTTY_CELL_CONTENT_CODEPOINT) {
        uint32_t base = 0; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_CODEPOINT, &base); cp = (int32_t)base;
      } else if (ctag == GHOSTTY_CELL_CONTENT_CODEPOINT_GRAPHEME) {
        uint32_t g[16]; size_t n = 0;
        GhosttyResult gr = ghostty_grid_ref_graphemes(&cr, g, 16, &n);
        if (gr == GHOSTTY_OUT_OF_SPACE) { // more code points than g holds: the base character alone
          uint32_t base = 0; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_CODEPOINT, &base); cp = (int32_t)base;
        } else if (gr == GHOSTTY_SUCCESS && n > 0) {
          cp = (int32_t)g[0];
          if (n > 1 && xpos + 4 + (n - 1) * 4 <= cap) {
            put32(out + xpos, (int32_t)(n - 1)); memcpy(out + xpos + 4, g + 1, (n - 1) * 4);
            xpos += 4 + (n - 1) * 4; extra = ++xcount;
          }
        }
      }
      int32_t lid = 0;
      if (row_link) {
        bool has_link = false; ghostty_cell_get(cell, GHOSTTY_CELL_DATA_HAS_HYPERLINK, &has_link);
        if (has_link) lid = link_id(h, &cr);
      }
      put32(c, cp); put32(c + 4, extra); put64(c + 8, packed_style);
      put32(c + 16, lid);
      put32(c + 20, ul_color);
    }
  }
  put32(out + extras_at, xcount);
  return (jint)xpos;
}

// Fills out[]: 0 cursor x, 1 cursor y, 2 cursor visible, 3 cursor shape (0 block, 1 underline, 2 bar),
// 4 cursor blink, 5 alt screen, 6 scrollback rows, 7 mouse mode (0, 1000, 1002, 1003),
// 8 kitty keyboard flags, 9 mode bits: 1 cursor keys, 2 keypad, 4 bracketed paste, 8 reverse video,
// 16 focus events, 32 synchronized output, 64 mouse SGR, 128 autowrap, 256 origin, 512 insert, 1024 newline.
void J(nInfo)(JNIEnv* e, jclass k, jlong hp, jintArray arr) {
  (void)k; H* h = (H*)(intptr_t)hp;
  jint o[12]; memset(o, 0, sizeof o);
  uint16_t v16 = 0; size_t sz = 0; bool b = false;
  ghostty_terminal_get(h->term, GHOSTTY_TERMINAL_DATA_CURSOR_X, &v16); o[0] = v16;
  ghostty_terminal_get(h->term, GHOSTTY_TERMINAL_DATA_CURSOR_Y, &v16); o[1] = v16;
  ghostty_render_state_update(h->st, h->term);
  b = true; ghostty_render_state_get(h->st, GHOSTTY_RENDER_STATE_DATA_CURSOR_VISIBLE, &b); o[2] = b;
  int style = 0; ghostty_render_state_get(h->st, GHOSTTY_RENDER_STATE_DATA_CURSOR_VISUAL_STYLE, &style);
  o[3] = style == GHOSTTY_CURSOR_STYLE_UNDERLINE ? 1 : style == GHOSTTY_CURSOR_STYLE_BAR ? 2 : 0;
  b = true; ghostty_render_state_get(h->st, GHOSTTY_RENDER_STATE_DATA_CURSOR_BLINKING, &b); o[4] = b;
  int scr = 0; ghostty_terminal_get(h->term, GHOSTTY_TERMINAL_DATA_ACTIVE_SCREEN, &scr); o[5] = scr == GHOSTTY_TERMINAL_SCREEN_ALTERNATE;
  ghostty_terminal_get(h->term, GHOSTTY_TERMINAL_DATA_SCROLLBACK_ROWS, &sz); o[6] = (jint)sz;
  o[7] = mode_on(h, GHOSTTY_MODE_MOUSE_EVENT_ANY) ? 1003 : mode_on(h, GHOSTTY_MODE_MOUSE_EVENT_BUTTON) ? 1002 : mode_on(h, GHOSTTY_MODE_MOUSE_EVENT_NORMAL) ? 1000 : 0;
  uint8_t kf = 0; ghostty_terminal_get(h->term, GHOSTTY_TERMINAL_DATA_KITTY_KEYBOARD_FLAGS, &kf); o[8] = kf;
  int m = 0;
  if (mode_on(h, GHOSTTY_MODE_CURSOR_KEYS)) m |= 1;
  if (mode_on(h, GHOSTTY_MODE_KEYPAD_KEYS)) m |= 2;
  if (mode_on(h, GHOSTTY_MODE_BRACKETED_PASTE)) m |= 4;
  if (mode_on(h, GHOSTTY_MODE_REVERSE_COLORS)) m |= 8;
  if (mode_on(h, GHOSTTY_MODE_FOCUS_EVENT)) m |= 16;
  if (mode_on(h, GHOSTTY_MODE_SYNCHRONIZED_OUTPUT)) m |= 32;
  if (mode_on(h, GHOSTTY_MODE_MOUSE_FORMAT_SGR)) m |= 64;
  if (mode_on(h, GHOSTTY_MODE_WRAPAROUND)) m |= 128;
  if (mode_on(h, GHOSTTY_MODE_ORIGIN)) m |= 256;
  if (mode_on(h, GHOSTTY_MODE_INSERT)) m |= 512;
  if (mode_on(h, GHOSTTY_MODE_LINEFEED)) m |= 1024;
  if (h->palette_dirty) m |= 2048;
  o[9] = m;
  o[10] = (jint)(uint32_t)h->scrolled;
  o[11] = (jint)(uint32_t)((uint64_t)h->scrolled >> 32);
  (*e)->SetIntArrayRegion(e, arr, 0, 12, o);
}

// A Java string from bytes of a program, which need not be UTF-8: NewStringUTF aborts a debuggable app on a bad one.
static jstring java_string(JNIEnv* e, const void* p, size_t n) {
  init_string_cache(e);
  if (!g_string_cls) return NULL;
  jbyteArray a = (*e)->NewByteArray(e, (jsize)n);
  if (!a) return NULL;
  (*e)->SetByteArrayRegion(e, a, 0, (jsize)n, (const jbyte*)p);
  jstring s = (jstring)(*e)->NewObject(e, g_string_cls, g_string_ctor, a, g_utf8);
  (*e)->DeleteLocalRef(e, a);
  return s;
}

static jstring string_of(JNIEnv* e, H* h, GhosttyTerminalData d) {
  GhosttyString s; memset(&s, 0, sizeof s);
  if (ghostty_terminal_get(h->term, d, &s) != GHOSTTY_SUCCESS || !s.len) return NULL;
  return java_string(e, s.ptr, s.len);
}

jstring J(nTitle)(JNIEnv* e, jclass k, jlong hp) { (void)k; return string_of(e, (H*)(intptr_t)hp, GHOSTTY_TERMINAL_DATA_TITLE); }
jstring J(nPwd)(JNIEnv* e, jclass k, jlong hp) { (void)k; return string_of(e, (H*)(intptr_t)hp, GHOSTTY_TERMINAL_DATA_PWD); }

jlong J(nScrolled)(JNIEnv* e, jclass k, jlong hp) { (void)e; (void)k; return ((H*)(intptr_t)hp)->scrolled; }

// Fills out[259] with the colors that a program changed (OSC 4, 10, 11, 12): 0xFFRRGGBB, or -1 for a color that
// is still the default. Indexes: 0 to 255 the palette, 256 foreground, 257 background, 258 cursor.
// Returns JNI_FALSE if no color-changing escape was seen since the last call.
jboolean J(nPalette)(JNIEnv* e, jclass k, jlong hp, jintArray arr) {
  (void)k; H* h = (H*)(intptr_t)hp;
  if (!h->palette_dirty) return JNI_FALSE;
  h->palette_dirty = 0;
  GhosttyColorRgb cur[256], def[256]; jint o[259];
  ghostty_terminal_get(h->term, GHOSTTY_TERMINAL_DATA_COLOR_PALETTE, cur);
  ghostty_terminal_get(h->term, GHOSTTY_TERMINAL_DATA_COLOR_PALETTE_DEFAULT, def);
  if (!memcmp(cur, def, sizeof cur)) {
    for (int i = 0; i < 256; i++) o[i] = -1;
  } else {
    for (int i = 0; i < 256; i++)
      o[i] = memcmp(&cur[i], &def[i], sizeof cur[i]) ? (jint)(0xFF000000u | (cur[i].r << 16) | (cur[i].g << 8) | cur[i].b) : -1;
  }
  GhosttyTerminalData ids[3] = { GHOSTTY_TERMINAL_DATA_COLOR_FOREGROUND, GHOSTTY_TERMINAL_DATA_COLOR_BACKGROUND, GHOSTTY_TERMINAL_DATA_COLOR_CURSOR };
  GhosttyTerminalData dids[3] = { GHOSTTY_TERMINAL_DATA_COLOR_FOREGROUND_DEFAULT, GHOSTTY_TERMINAL_DATA_COLOR_BACKGROUND_DEFAULT, GHOSTTY_TERMINAL_DATA_COLOR_CURSOR_DEFAULT };
  for (int i = 0; i < 3; i++) {
    GhosttyColorRgb c, d;
    bool has_c = ghostty_terminal_get(h->term, ids[i], &c) == GHOSTTY_SUCCESS;
    bool same = has_c && ghostty_terminal_get(h->term, dids[i], &d) == GHOSTTY_SUCCESS && !memcmp(&c, &d, sizeof c);
    o[256 + i] = (has_c && !same) ? (jint)(0xFF000000u | (c.r << 16) | (c.g << 8) | c.b) : -1;
  }
  (*e)->SetIntArrayRegion(e, arr, 0, 259, o);
  return JNI_TRUE;
}

// Sets the default colors (the same layout as nPalette, 0xFFRRGGBB) and the size of a cell.
void J(nSetDefaults)(JNIEnv* e, jclass k, jlong hp, jintArray arr) {
  (void)k; H* h = (H*)(intptr_t)hp; jint o[259];
  h->palette_dirty = 1;
  (*e)->GetIntArrayRegion(e, arr, 0, 259, o);
  GhosttyColorRgb p[256];
  for (int i = 0; i < 256; i++) { p[i].r = (o[i] >> 16) & 255; p[i].g = (o[i] >> 8) & 255; p[i].b = o[i] & 255; }
  ghostty_terminal_set(h->term, GHOSTTY_TERMINAL_OPT_COLOR_PALETTE, p);
  GhosttyColorRgb c[3];
  for (int i = 0; i < 3; i++) { c[i].r = (o[256 + i] >> 16) & 255; c[i].g = (o[256 + i] >> 8) & 255; c[i].b = o[256 + i] & 255; }
  ghostty_terminal_set(h->term, GHOSTTY_TERMINAL_OPT_COLOR_FOREGROUND, &c[0]);
  ghostty_terminal_set(h->term, GHOSTTY_TERMINAL_OPT_COLOR_BACKGROUND, &c[1]);
  ghostty_terminal_set(h->term, GHOSTTY_TERMINAL_OPT_COLOR_CURSOR, &c[2]);
}

void J(nSetCell)(JNIEnv* e, jclass k, jlong hp, jint w, jint hh) { (void)e; (void)k; H* h = (H*)(intptr_t)hp; h->cell_w = (uint32_t)w; h->cell_h = (uint32_t)hh; }

// The URI of a link id from a row read, or NULL (also for an id that newer links pushed out).
jstring J(nLink)(JNIEnv* e, jclass k, jlong hp, jint id) {
  (void)k; H* h = (H*)(intptr_t)hp;
  if (!link_kept(h, id)) return NULL;
  const char* uri = h->links[id % MAX_LINKS].uri;
  return java_string(e, uri, strlen(uri));
}
