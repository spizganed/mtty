// mtty-ptyhost: the PTY host of mtty in C. It owns the terminals of the sessions, apart from mttyd, so the programs
// keep running when mttyd stops, crashes or updates. Each session has a libghostty-vt terminal (the parser of the app):
// an attach gets a snapshot of the screen and its history, `screen` reads lines, `commands` gives the OSC 133 command marks,
// and the OSC 7501, OSC 9;4 and notification sequences of a program come out as events. Plan: docs/PTYHOST.md.
//
// Protocol on a Unix socket, frames of [type: 1 byte][length: 4 bytes, big endian][payload]:
//   J  a JSON object. Client to host: {op, rid?, ...}; the host answers with the same rid.
//   D  terminal bytes: [id length: 1 byte][id][bytes]. Client to host: input for that session. Host to client: its output.
// Ops: hello, spawn (replace: a new program in a live session, as tmux respawn-window -k), list, attach, detach, resize, screen, commands, kill, forget, quit. Events: exit, status, progress, notify, and error (input dropped).
// Start: mtty-ptyhost <socket path>. A second host on the same socket exits at once.
#define _GNU_SOURCE
#include <ghostty/vt.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <signal.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/time.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <termios.h>
#include <time.h>
#include <unistd.h>

#define VERSION 7
#define HISTORY 5000          // history lines of each session (about 1.5 KB each at 80 columns)
#define HISTORY_BYTES (64 << 20) // and their bytes: lines of 1000 columns or many combining marks took 500 MB
#define MAX_CLIENTS 64
#define MAX_SESSIONS 128
#define MAX_CMDS 200          // the newest command marks of each session
#define MAX_OUT (16 << 20)    // a client that falls this far behind is dropped
#define BATCH_MS 4            // output of a session waits this long for more before it goes out

extern char** environ;

// ---- growable buffer ----

// bad: it could not grow and takes no more. No memory never ends the host: the sessions of the user live in it.
typedef struct { char* p; size_t head, n, cap; int bad; } Buf;
static inline size_t b_len(const Buf* b) { return b->n - b->head; }
static inline char* b_data(const Buf* b) { return b->p + b->head; }
static int b_need(Buf* b, size_t more) {
  if (b->bad) return 0;
  if (b->n + more <= b->cap) return 1;
  size_t len = b->n - b->head;
  if (b->head > 0) {
    if (len) memmove(b->p, b->p + b->head, len);
    b->n = len; b->head = 0;
    if (b->n + more <= b->cap) return 1;
  }
  size_t c = b->cap ? b->cap : 256;
  while (c < b->n + more) c *= 2;
  char* p = realloc(b->p, c); if (!p) { b->bad = 1; return 0; }
  b->p = p; b->cap = c;
  return 1;
}
static void b_put(Buf* b, const void* d, size_t n) { if (n && b_need(b, n)) { memcpy(b->p + b->n, d, n); b->n += n; } }
static void b_chr(Buf* b, char c) { if (b_need(b, 1)) b->p[b->n++] = c; }
static void b_cat(Buf* b, const char* s) { b_put(b, s, strlen(s)); }
static void b_fmt(Buf* b, const char* f, ...) {
  va_list a; va_start(a, f); char t[256]; int n = vsnprintf(t, sizeof t, f, a); va_end(a);
  if (n > 0) b_put(b, t, (size_t)n < sizeof t ? (size_t)n : sizeof t - 1);
}
static void b_drop(Buf* b, size_t n) {
  b->head += n;
  if (b->head >= b->n) {
    b->head = b->n = 0;
    if (b->cap > 65536) {
      char* p = realloc(b->p, 65536);
      if (p) { b->p = p; b->cap = 65536; }
    }
  } else if (b->head >= b->cap / 2) {
    size_t len = b->n - b->head;
    memmove(b->p, b->p + b->head, len);
    b->n = len; b->head = 0;
  }
}
// The length of the UTF-8 sequence at s, 0 when it is not valid (also for an overlong form and a surrogate).
static size_t u8_len(const unsigned char* s, size_t n) {
  unsigned c = s[0], lo = 0x80, hi = 0xbf; size_t len;
  if (c >= 0xc2 && c <= 0xdf) len = 2;
  else if (c >= 0xe0 && c <= 0xef) { len = 3; if (c == 0xe0) lo = 0xa0; if (c == 0xed) hi = 0x9f; }
  else if (c >= 0xf0 && c <= 0xf4) { len = 4; if (c == 0xf0) lo = 0x90; if (c == 0xf4) hi = 0x8f; }
  else return 0;
  if (len > n || s[1] < lo || s[1] > hi) return 0;
  for (size_t i = 2; i < len; i++) if ((s[i] & 0xc0) != 0x80) return 0;
  return len;
}
// A JSON string. A byte that is no UTF-8 (a program can put any byte into a notification) becomes U+FFFD: mttyd drops a frame
// that is not valid.
static void b_jstr(Buf* b, const char* s, size_t n) {
  b_need(b, n + 2); b_chr(b, '"');
  for (size_t i = 0; i < n; i++) {
    unsigned char c = (unsigned char)s[i];
    if (c == '"' || c == '\\') { char e[2] = { '\\', (char)c }; b_put(b, e, 2); }
    else if (c == '\n') b_cat(b, "\\n");
    else if (c == '\r') b_cat(b, "\\r");
    else if (c == '\t') b_cat(b, "\\t");
    else if (c < 0x20 || c == 0x7f) b_fmt(b, "\\u%04x", c);
    else if (c < 0x80) b_chr(b, (char)c);
    else {
      size_t l = u8_len((const unsigned char*)s + i, n - i);
      if (l) { b_put(b, s + i, l); i += l - 1; } else b_cat(b, "\xef\xbf\xbd");
    }
  }
  b_chr(b, '"');
}
static void b_jcstr(Buf* b, const char* s) { if (s) b_jstr(b, s, strlen(s)); else b_cat(b, "null"); }

// ---- a small JSON reader: objects, arrays, strings, numbers, true, false, null ----

enum { JNULL, JBOOL, JNUM, JSTR, JARR, JOBJ };
typedef struct Jv { int t; double n; char* s; int len; struct Jv* v; char** k; } Jv;

static int j_oom; // the parse failed for lack of memory, not for bad text

static void j_free(Jv* j) {
  if (j->t == JSTR) free(j->s);
  if (j->t == JARR || j->t == JOBJ) {
    for (int i = 0; i < j->len; i++) { j_free(&j->v[i]); if (j->k) free(j->k[i]); }
    free(j->v); free(j->k);
  }
}
static void j_ws(const char** p) { while (**p == ' ' || **p == '\n' || **p == '\r' || **p == '\t') (*p)++; }
static int hex_val(char c) { return c >= '0' && c <= '9' ? c - '0' : (c | 32) >= 'a' && (c | 32) <= 'f' ? (c | 32) - 'a' + 10 : -1; }
// Four hex digits at q; -1 when one is no hex digit or the text ends.
static int hex4(const char* q, unsigned* out) {
  unsigned u = 0;
  for (int i = 0; i < 4; i++) { int h = q[i] ? hex_val(q[i]) : -1; if (h < 0) return -1; u = u * 16 + (unsigned)h; }
  *out = u; return 0;
}
static int j_str(const char** p, char** out) {
  if (**p != '"') return -1;
  (*p)++;
  Buf b = { 0 };
  while (**p && **p != '"') {
    if (**p != '\\') { b_put(&b, *p, 1); (*p)++; continue; }
    (*p)++;
    char c = **p; if (!c) break;
    (*p)++;
    if (c == 'n') b_cat(&b, "\n"); else if (c == 'r') b_cat(&b, "\r"); else if (c == 't') b_cat(&b, "\t");
    else if (c == 'b') b_cat(&b, "\b"); else if (c == 'f') b_cat(&b, "\f");
    else if (c == 'u') {
      unsigned u = 0;
      if (hex4(*p, &u)) { free(b.p); return -1; }
      *p += 4;
      // A surrogate pair: the second half follows as \uDC00..\uDFFF.
      if (u >= 0xd800 && u < 0xdc00 && (*p)[0] == '\\' && (*p)[1] == 'u') {
        unsigned l = 0;
        if (!hex4(*p + 2, &l) && l >= 0xdc00 && l < 0xe000) { u = 0x10000 + ((u - 0xd800) << 10) + (l - 0xdc00); *p += 6; }
      }
      char e[4]; int n;
      if (u < 0x80) { e[0] = (char)u; n = 1; }
      else if (u < 0x800) { e[0] = (char)(0xc0 | u >> 6); e[1] = (char)(0x80 | (u & 63)); n = 2; }
      else if (u < 0x10000) { e[0] = (char)(0xe0 | u >> 12); e[1] = (char)(0x80 | (u >> 6 & 63)); e[2] = (char)(0x80 | (u & 63)); n = 3; }
      else { e[0] = (char)(0xf0 | u >> 18); e[1] = (char)(0x80 | (u >> 12 & 63)); e[2] = (char)(0x80 | (u >> 6 & 63)); e[3] = (char)(0x80 | (u & 63)); n = 4; }
      b_put(&b, e, (size_t)n);
    } else b_put(&b, &c, 1);
  }
  if (**p != '"') { free(b.p); return -1; }
  (*p)++;
  b_put(&b, "", 1);
  if (b.bad) { j_oom = 1; free(b.p); return -1; }
  *out = b.p;
  return 0;
}
static int j_parse(const char** p, Jv* j, int depth) {
  memset(j, 0, sizeof *j);
  if (depth > 16) return -1;
  j_ws(p);
  char c = **p;
  if (c == '"') { j->t = JSTR; return j_str(p, &j->s); }
  if (c == '{' || c == '[') {
    j->t = c == '{' ? JOBJ : JARR; (*p)++;
    j_ws(p);
    if (**p == (c == '{' ? '}' : ']')) { (*p)++; return 0; }
    int cap = 0;
    for (;;) {
      char* key = NULL;
      if (j->t == JOBJ) { j_ws(p); if (j_str(p, &key)) return -1; j_ws(p); if (**p != ':') { free(key); return -1; } (*p)++; }
      if (j->len == cap) {
        int ncap = cap ? cap * 2 : 8;
        Jv* nv = realloc(j->v, sizeof(Jv) * (size_t)ncap);
        if (!nv) { j_oom = 1; free(key); return -1; }
        j->v = nv;
        if (j->t == JOBJ) {
          char** nk = realloc(j->k, sizeof(char*) * (size_t)ncap);
          if (!nk) { j_oom = 1; free(key); return -1; }
          j->k = nk;
        }
        cap = ncap;
      }
      if (j->t == JOBJ) j->k[j->len] = key;
      if (j_parse(p, &j->v[j->len], depth + 1)) { j->len++; return -1; }
      j->len++;
      j_ws(p);
      if (**p == ',') { (*p)++; continue; }
      if (**p == (j->t == JOBJ ? '}' : ']')) { (*p)++; return 0; }
      return -1;
    }
  }
  if (!strncmp(*p, "true", 4)) { j->t = JBOOL; j->n = 1; *p += 4; return 0; }
  if (!strncmp(*p, "false", 5)) { j->t = JBOOL; *p += 5; return 0; }
  if (!strncmp(*p, "null", 4)) { *p += 4; return 0; }
  char* end; j->n = strtod(*p, &end);
  if (end == *p) return -1;
  j->t = JNUM; *p = end;
  return 0;
}
static Jv* j_get(Jv* o, const char* key) {
  if (!o || o->t != JOBJ) return NULL;
  for (int i = 0; i < o->len; i++) if (!strcmp(o->k[i], key)) return &o->v[i];
  return NULL;
}
static const char* j_s(Jv* o, const char* key) { Jv* v = j_get(o, key); return v && v->t == JSTR ? v->s : NULL; }
static double j_n(Jv* o, const char* key, double def) { Jv* v = j_get(o, key); return v && (v->t == JNUM || v->t == JBOOL) ? v->n : def; }
static int j_has(Jv* o, const char* key) { Jv* v = j_get(o, key); return v && v->t != JNULL; }

// ---- sessions and clients ----

// start_alt, end_alt: the mark is a row of the alternate screen. A row of one screen means nothing while the other one shows.
typedef struct { GhosttyTrackedGridRef start, end; int exit, start_alt, end_alt; } Cmd;

typedef struct Session {
  char id[81];
  pid_t pid;
  int fd;                   // the PTY master, -1 once the program ended and its output is read
  GhosttyTerminal term;
  char* file; char* cwd;
  char* name;               // the window name of mttyd: the harness (claude, codex, shell)
  int64_t created;          // ms
  int cols, rows;
  int exited, code, sig;
  int attached[MAX_CLIENTS];  // 1 for each client that follows the output
  int nattached;
  Cmd cmds[MAX_CMDS]; int ncmds;
  Buf pending;              // output not yet sent (BATCH_MS)
  int64_t pending_since;
  // The last OSC 7501 report: the exact state of an agent that sends it.
  int st_state, st_kind, st_progress; char* st_title; char* st_message;
  // Input the PTY did not take yet (its program does not read). Flushed on POLLOUT; capped at IN_QUEUE_MAX.
  char* in_buf; size_t in_len, in_cap;
} Session;
#define IN_QUEUE_MAX (4u << 20) // far above a chat message or a paste: only a program that does not read fills it

typedef struct { int fd; Buf in, out; } Client;

static Session* sessions[MAX_SESSIONS];
static Client clients[MAX_CLIENTS];
static int listen_fd = -1;
static sigset_t wait_mask; // the mask while the host waits: SIGCHLD comes only then, so none is lost between reap() and ppoll()
static char* sock_path;

static int64_t now_ms(void) { struct timespec t; clock_gettime(CLOCK_REALTIME, &t); return (int64_t)t.tv_sec * 1000 + t.tv_nsec / 1000000; }
static int64_t mono_ms(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return (int64_t)t.tv_sec * 1000 + t.tv_nsec / 1000000; }

static Session* find(const char* id) {
  if (!id) return NULL;
  for (int i = 0; i < MAX_SESSIONS; i++) if (sessions[i] && !strcmp(sessions[i]->id, id)) return sessions[i];
  return NULL;
}
static int live(void) { int n = 0; for (int i = 0; i < MAX_SESSIONS; i++) if (sessions[i] && !sessions[i]->exited) n++; return n; }

// ---- frames ----

static void drop_client(int c);
static void send_frame(int c, char type, const void* p, size_t n) {
  Client* k = &clients[c];
  if (k->fd < 0) return;
  if (b_len(&k->out) + n + 5 > MAX_OUT || !b_need(&k->out, n + 5)) { drop_client(c); return; }
  unsigned char h[5] = { (unsigned char)type, (unsigned char)(n >> 24), (unsigned char)(n >> 16), (unsigned char)(n >> 8), (unsigned char)n };
  b_put(&k->out, h, 5); b_put(&k->out, p, n);
}
// A client whose message has no memory goes: it connects again and reads the state anew.
static void send_json(int c, Buf* j) { if (j->bad) drop_client(c); else send_frame(c, 'J', b_data(j), b_len(j)); }
static void send_data(int c, const char* id, const char* d, size_t n) {
  Client* k = &clients[c];
  if (k->fd < 0) return;
  size_t idn = strlen(id);
  size_t flen = 1 + idn + n;
  if (b_len(&k->out) + flen + 5 > MAX_OUT || !b_need(&k->out, flen + 5)) { drop_client(c); return; }
  unsigned char h[6] = {
    'D',
    (unsigned char)(flen >> 24), (unsigned char)(flen >> 16),
    (unsigned char)(flen >> 8), (unsigned char)flen,
    (unsigned char)idn
  };
  b_put(&k->out, h, 6);
  b_put(&k->out, id, idn);
  b_put(&k->out, d, n);
}
static void broadcast_json(Buf* j) { for (int c = 0; c < MAX_CLIENTS; c++) if (clients[c].fd >= 0) send_json(c, j); }

static void flush_pending(Session* s) {
  if (!b_len(&s->pending)) return;
  for (int c = 0; c < MAX_CLIENTS; c++) if (s->attached[c]) send_data(c, s->id, b_data(&s->pending), b_len(&s->pending));
  b_drop(&s->pending, b_len(&s->pending));
}

// Output for the attached views. It waits for BATCH_MS; with no memory to wait in, it goes out now.
static void queue_out(Session* s, const char* d, size_t n) {
  if (!s->pending.n) s->pending_since = mono_ms();
  b_put(&s->pending, d, n);
  if (!s->pending.bad) return;
  s->pending.bad = 0;
  flush_pending(s);
  for (int c = 0; c < MAX_CLIENTS; c++) if (s->attached[c]) send_data(c, s->id, d, n);
}

static void exit_event(Session* s, int c) {
  Buf j = { 0 };
  b_cat(&j, "{\"op\":\"exit\",\"id\":"); b_jcstr(&j, s->id); b_fmt(&j, ",\"code\":%d,\"signal\":%d}", s->code, s->sig);
  if (c >= 0) send_json(c, &j); else for (int k = 0; k < MAX_CLIENTS; k++) if (s->attached[k]) send_json(k, &j);
  free(j.p);
}

// ---- terminal callbacks ----

static size_t session_write(Session* s, const char* d, size_t dn);

// The answer to a query of the program (fish asks for the device attributes at start) goes to the program while no view is
// attached. An attached view answers by itself.
static void on_write(GhosttyTerminal t, void* ud, const uint8_t* d, size_t n) {
  (void)t; Session* s = ud;
  if (s->nattached || s->fd < 0) return;
  session_write(s, (const char*)d, n); // a program that reads late gets it too
}
static bool on_da(GhosttyTerminal t, void* ud, GhosttyDeviceAttributes* o) {
  (void)t; (void)ud;
  memset(o, 0, sizeof *o);
  o->primary.conformance_level = 62; o->primary.features[0] = GHOSTTY_DA_FEATURE_ANSI_COLOR; o->primary.num_features = 1;
  o->secondary.device_type = 1; o->secondary.firmware_version = 10;
  return true;
}
static bool on_size(GhosttyTerminal t, void* ud, GhosttySizeReportSize* o) {
  (void)ud; uint16_t c = 0, r = 0;
  ghostty_terminal_get(t, GHOSTTY_TERMINAL_DATA_COLS, &c); ghostty_terminal_get(t, GHOSTTY_TERMINAL_DATA_ROWS, &r);
  o->columns = c; o->rows = r; o->cell_width = 10; o->cell_height = 20;
  return true;
}
static int alternate(GhosttyTerminal t);
static GhosttyTrackedGridRef track_cursor(GhosttyTerminal t) {
  uint16_t cy = 0; ghostty_terminal_get(t, GHOSTTY_TERMINAL_DATA_CURSOR_Y, &cy);
  GhosttyPoint p; memset(&p, 0, sizeof p); p.tag = GHOSTTY_POINT_TAG_ACTIVE; p.value.coordinate.y = cy;
  GhosttyTrackedGridRef r = NULL; ghostty_terminal_grid_ref_track(t, p, &r);
  return r;
}
// OSC 133: C starts the output of a command, D;exit ends it. Each mark is a tracked row, so it stays right while the history scrolls.
static void on_prompt(GhosttyTerminal t, void* ud, const GhosttyTerminalSemanticPrompt* ev) {
  Session* s = ud;
  if (ev->kind == GHOSTTY_SEMANTIC_PROMPT_OUTPUT_START) {
    if (s->ncmds == MAX_CMDS) {
      ghostty_tracked_grid_ref_free(s->cmds[0].start); ghostty_tracked_grid_ref_free(s->cmds[0].end);
      memmove(s->cmds, s->cmds + 1, sizeof(Cmd) * (MAX_CMDS - 1)); s->ncmds--;
    }
    Cmd* c = &s->cmds[s->ncmds++]; c->start = track_cursor(t); c->end = NULL; c->exit = -1; c->start_alt = alternate(t);
  } else if (ev->kind == GHOSTTY_SEMANTIC_PROMPT_COMMAND_END && s->ncmds && !s->cmds[s->ncmds - 1].end) {
    Cmd* c = &s->cmds[s->ncmds - 1]; c->end = track_cursor(t); c->end_alt = alternate(t); c->exit = ev->has_exit_code ? ev->exit_code : -1;
  }
}
static char* dup_gs(GhosttyString g) { char* c = malloc(g.len + 1); if (c) { memcpy(c, g.ptr, g.len); c[g.len] = 0; } return c; }
static const char* const STATES[] = { "idle", "working", "done", "blocked", "error", "clear" };
static const char* const KINDS[] = { "", "permission", "question", "auth" };
static void status_json(Buf* j, Session* s) {
  b_fmt(j, "{\"state\":\"%s\"", STATES[s->st_state]);
  if (s->st_kind > 0 && s->st_kind < 4) b_fmt(j, ",\"kind\":\"%s\"", KINDS[s->st_kind]);
  if (s->st_progress >= 0) b_fmt(j, ",\"progress\":%d", s->st_progress);
  if (s->st_title) { b_cat(j, ",\"title\":"); b_jcstr(j, s->st_title); }
  if (s->st_message) { b_cat(j, ",\"message\":"); b_jcstr(j, s->st_message); }
  b_cat(j, "}");
}
// OSC 7501 (Program Status Protocol): the program says idle, working, done, blocked or error. Every client gets it as an event.
static void on_status(GhosttyTerminal t, void* ud, const GhosttyTerminalProgramStatus* r) {
  (void)t; Session* s = ud;
  if (r->state > GHOSTTY_PROGRAM_STATUS_STATE_CLEAR) return;
  s->st_state = r->state; s->st_kind = r->kind; s->st_progress = r->progress;
  free(s->st_title); free(s->st_message);
  s->st_title = r->title.len ? dup_gs(r->title) : NULL;
  s->st_message = r->message.len ? dup_gs(r->message) : NULL;
  Buf j = { 0 };
  b_cat(&j, "{\"op\":\"status\",\"id\":"); b_jcstr(&j, s->id); b_cat(&j, ",\"status\":"); status_json(&j, s); b_cat(&j, "}");
  broadcast_json(&j); free(j.p);
}
// OSC 9;4: a progress bar of the program.
static void on_progress(GhosttyTerminal t, void* ud, const GhosttyTerminalProgressReport* r) {
  (void)t; Session* s = ud;
  static const char* const P[] = { "remove", "set", "error", "indeterminate", "pause" };
  if (r->state > GHOSTTY_TERMINAL_PROGRESS_STATE_PAUSE) return;
  Buf j = { 0 };
  b_cat(&j, "{\"op\":\"progress\",\"id\":"); b_jcstr(&j, s->id); b_fmt(&j, ",\"state\":\"%s\",\"progress\":%d}", P[r->state], r->progress);
  broadcast_json(&j); free(j.p);
}
// OSC 9, 99 and 777: a desktop notification of the program.
static void on_notify(GhosttyTerminal t, void* ud, const GhosttyTerminalDesktopNotification* n) {
  (void)t; Session* s = ud;
  Buf j = { 0 };
  b_cat(&j, "{\"op\":\"notify\",\"id\":"); b_jcstr(&j, s->id);
  b_cat(&j, ",\"title\":"); b_jstr(&j, (const char*)n->title.ptr, n->title.len);
  b_cat(&j, ",\"body\":"); b_jstr(&j, (const char*)n->body.ptr, n->body.len); b_cat(&j, "}");
  broadcast_json(&j); free(j.p);
}

// ---- reading the terminal ----

static size_t get_size(GhosttyTerminal t, GhosttyTerminalData d) { size_t v = 0; ghostty_terminal_get(t, d, &v); return v; }
static uint16_t get_u16(GhosttyTerminal t, GhosttyTerminalData d) { uint16_t v = 0; ghostty_terminal_get(t, d, &v); return v; }
static int alternate(GhosttyTerminal t) { int v = 0; ghostty_terminal_get(t, GHOSTTY_TERMINAL_DATA_ACTIVE_SCREEN, &v); return v == GHOSTTY_TERMINAL_SCREEN_ALTERNATE; }
static int history_rows(GhosttyTerminal t) { return alternate(t) ? 0 : (int)get_size(t, GHOSTTY_TERMINAL_DATA_SCROLLBACK_ROWS); }

// Formats rows [y0, y1] (screen coordinates: 0 is the oldest history row) as plain text or VT. Returns malloc'd bytes.
static uint8_t* format_rows(Session* s, int y0, int y1, int vt, int unwrap, GhosttyFormatterExtras extras, size_t* len) {
  GhosttyFormatter f = NULL; *len = 0;
  if (ghostty_formatter_terminal_new(NULL, &f, s->term) != GHOSTTY_SUCCESS) return NULL;
  GhosttyFormatterFormat emit = vt ? GHOSTTY_FORMATTER_FORMAT_VT : GHOSTTY_FORMATTER_FORMAT_PLAIN;
  bool uw = unwrap;
  ghostty_formatter_set(f, GHOSTTY_FORMATTER_OPT_EMIT, &emit);
  ghostty_formatter_set(f, GHOSTTY_FORMATTER_OPT_UNWRAP, &uw);
  ghostty_formatter_set(f, GHOSTTY_FORMATTER_OPT_EXTRAS, &extras);
  if (y0 >= 0) {
    GhosttySelection sel; memset(&sel, 0, sizeof sel);
    GhosttyPoint a; memset(&a, 0, sizeof a); a.tag = GHOSTTY_POINT_TAG_SCREEN; a.value.coordinate.y = (uint32_t)y0;
    GhosttyPoint b = a; b.value.coordinate.y = (uint32_t)y1; b.value.coordinate.x = (uint16_t)(s->cols - 1);
    if (ghostty_terminal_grid_ref(s->term, a, &sel.start) != GHOSTTY_SUCCESS || ghostty_terminal_grid_ref(s->term, b, &sel.end) != GHOSTTY_SUCCESS) {
      ghostty_formatter_free(f); return NULL;
    }
    ghostty_formatter_set(f, GHOSTTY_FORMATTER_OPT_SELECTION, &sel);
  }
  uint8_t* out = NULL;
  if (ghostty_formatter_format_alloc(f, NULL, &out, len) != GHOSTTY_SUCCESS) out = NULL;
  ghostty_formatter_free(f);
  if (!out) return NULL;
  uint8_t* copy = malloc(*len + 1);
  if (copy) { memcpy(copy, out, *len); copy[*len] = 0; }
  ghostty_free(NULL, out, *len);
  return copy;
}

static void info_json(Buf* j, Session* s) {
  b_cat(j, "\"id\":"); b_jcstr(j, s->id);
  b_fmt(j, ",\"pid\":%d,\"file\":", (int)s->pid); b_jcstr(j, s->file);
  b_cat(j, ",\"cwd\":"); b_jcstr(j, s->cwd);
  b_cat(j, ",\"name\":"); b_jcstr(j, s->name);
  GhosttyString title; memset(&title, 0, sizeof title);
  ghostty_terminal_get(s->term, GHOSTTY_TERMINAL_DATA_TITLE, &title);
  b_cat(j, ",\"title\":"); b_jstr(j, (const char*)title.ptr, title.len);
  b_fmt(j, ",\"cols\":%d,\"rows\":%d,\"created\":%lld,\"exit\":", s->cols, s->rows, (long long)s->created);
  if (s->exited) b_fmt(j, "{\"code\":%d,\"signal\":%d}", s->code, s->sig); else b_cat(j, "null");
  b_fmt(j, ",\"clients\":%d,\"status\":", s->nattached);
  if (s->st_state != GHOSTTY_PROGRAM_STATUS_STATE_CLEAR) status_json(j, s); else b_cat(j, "null");
}

// ---- spawn, end ----

static void free_session(int i);
static void drop_in(Session* s);

static void set_size(int fd, int cols, int rows) {
  struct winsize w = { (unsigned short)rows, (unsigned short)cols, 0, 0 };
  ioctl(fd, TIOCSWINSZ, &w);
}

// The old program of a `replace` gets no chance to clean up. Its modes go, the text stays. Without it: the new program ran on the alternate
// screen, with the mouse mode, the kitty keys and the colors of the old one.
static void leave_modes(Session* s) {
  // CAN ends a cut escape code. Each screen has its own kitty key flags. CSI ! p: colors, scroll region, cursor, wrap, cursor keys, keypad.
  static const char keys[] = "\x18\x1b[<99u\x1b[>4m", screen[] = "\x1b[?1049l\x1b[<99u",
    rest[] = "\x1b[!p\x1b]8;;\x1b\\\x1b[0 q\x1b[?5;9;1000;1002;1003;1004;1005;1006;1015;1016;2004;2026;2031;2048l";
  Buf b = { 0 };
  b_cat(&b, keys);
  if (alternate(s->term)) b_cat(&b, screen); // on the main screen it would move the cursor
  b_cat(&b, rest);
  ghostty_terminal_vt_write(s->term, (const uint8_t*)b.p, b.n);
  if (s->nattached) { queue_out(s, b.p, b.n); flush_pending(s); }
  free(b.p);
}

static const char* spawn_session(Jv* m, Session** out) {
  const char* id = j_s(m, "id");
  if (!id || !*id || strlen(id) > 80) return "bad session id";
  for (const char* c = id; *c; c++) if (!(*c == '_' || *c == '.' || *c == ':' || *c == '-' || (*c >= '0' && *c <= '9') || ((*c | 32) >= 'a' && (*c | 32) <= 'z'))) return "bad session id";
  Session* old = find(id);
  int replace = old && j_n(m, "replace", 0) != 0; // keep the terminal and the clients, end the old program
  if (old && !old->exited && !replace) return "session exists";
  const char* file = j_s(m, "file");
  if (!file) return "no file";
  int slot = -1;
  for (int i = 0; i < MAX_SESSIONS; i++) if (sessions[i] == old && old) { slot = i; break; }
  if (slot < 0) for (int i = 0; i < MAX_SESSIONS; i++) if (!sessions[i]) { slot = i; break; }
  if (slot < 0) return "too many sessions";
  int cols = (int)j_n(m, "cols", 80), rows = (int)j_n(m, "rows", 24);
  if (cols < 1 || cols > 1000) cols = 80;
  if (rows < 1 || rows > 500) rows = 24;
  if (replace) { cols = old->cols; rows = old->rows; } // the size of the views stays
  const char* cwd = j_s(m, "cwd");

  // The argument and environment lists, built before the fork.
  Jv* args = j_get(m, "args"); Jv* env = j_get(m, "env");
  int na = args && args->t == JARR ? args->len : 0;
  char** argv = calloc((size_t)na + 2, sizeof(char*));
  if (!argv) return "out of memory";
  argv[0] = (char*)file;
  for (int i = 0; i < na; i++) argv[i + 1] = args->v[i].t == JSTR ? args->v[i].s : "";
  char** envp = NULL;
  Buf store = { 0 };
  if (env && env->t == JOBJ) {
    envp = calloc((size_t)env->len + 1, sizeof(char*));
    size_t* offs = calloc((size_t)env->len + 1, sizeof(size_t)); int ne = 0;
    if (!envp || !offs) { free(offs); free(envp); free(argv); return "out of memory"; }
    for (int i = 0; i < env->len; i++) {
      if (env->v[i].t != JSTR) continue;
      offs[ne++] = store.n;
      b_cat(&store, env->k[i]); b_cat(&store, "="); b_cat(&store, env->v[i].s); b_put(&store, "", 1);
    }
    for (int i = 0; i < ne && !store.bad; i++) envp[i] = store.p + offs[i];
    free(offs);
    if (store.bad) { free(argv); free(envp); free(store.p); return "out of memory"; }
  }
  const char* tname = j_s(m, "term");
  if (!tname) tname = "xterm-256color";

  Session* s = NULL; // the new session, not used by a replace
  if (!replace) {
    s = calloc(1, sizeof *s);
    if (!s || ghostty_terminal_new(NULL, &s->term, (uint16_t)cols, (uint16_t)rows) != GHOSTTY_SUCCESS) {
      free(s); free(argv); free(envp); free(store.p); return "out of memory";
    }
  }

  int master = posix_openpt(O_RDWR | O_NOCTTY | O_CLOEXEC);
  const char* bad = master < 0 || grantpt(master) || unlockpt(master) ? "no PTY" : NULL;
  char* slave_name = bad ? NULL : ptsname(master);
  if (!bad) set_size(master, cols, rows);
  pid_t pid = bad ? -1 : fork();
  if (pid < 0) {
    if (master >= 0) close(master);
    if (s) { ghostty_terminal_free(s->term); free(s); }
    free(argv); free(envp); free(store.p); return bad ? bad : "fork failed";
  }
  if (pid == 0) {
    setsid();
    int sl = open(slave_name, O_RDWR);
    if (sl < 0) _exit(127);
    ioctl(sl, TIOCSCTTY, 0);
    dup2(sl, 0); dup2(sl, 1); dup2(sl, 2);
    if (sl > 2) close(sl);
    for (int fd = 3; fd < 1024; fd++) close(fd);
    signal(SIGPIPE, SIG_DFL); signal(SIGHUP, SIG_DFL); signal(SIGCHLD, SIG_DFL);
    sigprocmask(SIG_SETMASK, &wait_mask, NULL); // the host blocks SIGCHLD, and exec keeps the mask
    if (envp) environ = envp;
    if (!getenv("TERM") || !envp) setenv("TERM", tname, 1);
    if (cwd && chdir(cwd)) { const char* h = getenv("HOME"); if (h && chdir(h)) {} }
    else if (!cwd) { const char* h = getenv("HOME"); if (h && chdir(h)) {} }
    execvp(file, argv);
    _exit(127);
  }
  free(argv); free(envp); free(store.p);
  fcntl(master, F_SETFL, fcntl(master, F_GETFL) | O_NONBLOCK);

  if (replace) {
    if (!old->exited && old->pid > 1) kill(-old->pid, SIGHUP); // the whole group: the child leads its own session // reap() ignores it: the pid changes below
    if (old->fd >= 0) { flush_pending(old); close(old->fd); }
    drop_in(old); // input for the old program does not go to the new one
    old->pid = pid; old->fd = master; old->exited = old->code = old->sig = 0;
    leave_modes(old);
    free(old->file); old->file = strdup(file);
    free(old->cwd); old->cwd = cwd ? strdup(cwd) : NULL;
    const char* nm = j_s(m, "name"); if (nm) { free(old->name); old->name = strdup(nm); }
    old->st_state = GHOSTTY_PROGRAM_STATUS_STATE_CLEAR; old->st_progress = -1;
    *out = old;
    return NULL;
  }
  if (old) free_session(slot); // the slot of an ended session with the same id
  snprintf(s->id, sizeof s->id, "%s", id);
  s->pid = pid; s->fd = master; s->cols = cols; s->rows = rows; s->created = now_ms();
  s->file = strdup(file); s->cwd = cwd ? strdup(cwd) : NULL;
  const char* nm = j_s(m, "name"); s->name = nm ? strdup(nm) : NULL;
  s->st_state = GHOSTTY_PROGRAM_STATUS_STATE_CLEAR; s->st_progress = -1;
  size_t sb = HISTORY_BYTES, lines = HISTORY;
  ghostty_terminal_set(s->term, GHOSTTY_TERMINAL_OPT_SCROLLBACK_MAX_BYTES, &sb);
  ghostty_terminal_set(s->term, GHOSTTY_TERMINAL_OPT_SCROLLBACK_MAX_LINES, &lines);
  ghostty_terminal_set(s->term, GHOSTTY_TERMINAL_OPT_USERDATA, s);
  ghostty_terminal_set(s->term, GHOSTTY_TERMINAL_OPT_WRITE_PTY, (const void*)on_write);
  ghostty_terminal_set(s->term, GHOSTTY_TERMINAL_OPT_DEVICE_ATTRIBUTES, (const void*)on_da);
  ghostty_terminal_set(s->term, GHOSTTY_TERMINAL_OPT_SIZE, (const void*)on_size);
  ghostty_terminal_set(s->term, GHOSTTY_TERMINAL_OPT_SEMANTIC_PROMPT, (const void*)on_prompt);
  ghostty_terminal_set(s->term, GHOSTTY_TERMINAL_OPT_PROGRAM_STATUS, (const void*)on_status);
  ghostty_terminal_set(s->term, GHOSTTY_TERMINAL_OPT_PROGRESS_REPORT, (const void*)on_progress);
  ghostty_terminal_set(s->term, GHOSTTY_TERMINAL_OPT_DESKTOP_NOTIFICATION, (const void*)on_notify);
  sessions[slot] = s;
  *out = s;
  return NULL;
}

static void session_read(Session* s) {
  char buf[65536];
  for (;;) {
    ssize_t n = read(s->fd, buf, sizeof buf);
    if (n > 0) {
      ghostty_terminal_vt_write(s->term, (const uint8_t*)buf, (size_t)n);
      if (s->nattached) queue_out(s, buf, (size_t)n);
      if (s->pending.n >= 65536) flush_pending(s);
      continue;
    }
    if (n < 0 && (errno == EAGAIN || errno == EINTR)) return;
    // EIO: the program and all its children closed the terminal.
    flush_pending(s);
    drop_in(s); // nothing reads it any more
    close(s->fd); s->fd = -1;
    return;
  }
}

static void reap(void) {
  int st; pid_t pid;
  while ((pid = waitpid(-1, &st, WNOHANG)) > 0) {
    for (int i = 0; i < MAX_SESSIONS; i++) {
      Session* s = sessions[i];
      if (!s || s->pid != pid || s->exited) continue;
      if (s->fd >= 0) session_read(s); // the last output first
      flush_pending(s);
      s->exited = 1;
      s->code = WIFEXITED(st) ? WEXITSTATUS(st) : 0;
      s->sig = WIFSIGNALED(st) ? WTERMSIG(st) : 0;
      exit_event(s, -1);
    }
  }
}

static void free_session(int i) {
  Session* s = sessions[i];
  if (s->fd >= 0) close(s->fd);
  for (int k = 0; k < s->ncmds; k++) { ghostty_tracked_grid_ref_free(s->cmds[k].start); ghostty_tracked_grid_ref_free(s->cmds[k].end); }
  ghostty_terminal_free(s->term);
  free(s->file); free(s->cwd); free(s->name); free(s->pending.p); free(s->in_buf); free(s->st_title); free(s->st_message); free(s);
  sessions[i] = NULL;
}

static int signal_of(const char* name) {
  if (!name) return SIGHUP;
  static const struct { const char* n; int s; } S[] = { { "SIGHUP", SIGHUP }, { "SIGINT", SIGINT }, { "SIGTERM", SIGTERM }, { "SIGKILL", SIGKILL }, { "SIGQUIT", SIGQUIT } };
  for (size_t i = 0; i < sizeof S / sizeof *S; i++) if (!strcmp(name, S[i].n)) return S[i].s;
  return SIGHUP;
}

// ---- requests ----

static int quitting = 0;

static void begin(Buf* j, Jv* m, const char* op) {
  b_cat(j, "{");
  Jv* rid = j_get(m, "rid");
  if (rid && rid->t == JNUM) b_fmt(j, "\"rid\":%.0f,", rid->n);
  b_fmt(j, "\"op\":\"%s\"", op);
}
static void answer_error(int c, Jv* m, const char* e) {
  Buf j = { 0 }; begin(&j, m, "error"); b_cat(&j, ",\"error\":"); b_jcstr(&j, e); b_cat(&j, "}"); send_json(c, &j); free(j.p);
}
static void answer_id(int c, Jv* m, const char* op) {
  Buf j = { 0 }; begin(&j, m, op); b_cat(&j, ",\"id\":"); b_jcstr(&j, j_s(m, "id")); b_cat(&j, "}"); send_json(c, &j); free(j.p);
}

static void request(int c, Jv* m) {
  const char* op = j_s(m, "op");
  if (!op) return;
  Session* s = find(j_s(m, "id"));
  Buf j = { 0 };
  if (!strcmp(op, "hello")) {
    begin(&j, m, "hello"); b_fmt(&j, ",\"version\":%d,\"pid\":%d,\"live\":%d,\"engine\":\"ghostty\"}", VERSION, (int)getpid(), live());
  } else if (!strcmp(op, "spawn")) {
    Session* n = NULL; const char* e = spawn_session(m, &n);
    if (e) { answer_error(c, m, !strcmp(e, "session exists") ? "session exists" : e); return; }
    begin(&j, m, "spawned"); b_cat(&j, ",\"id\":"); b_jcstr(&j, n->id); b_fmt(&j, ",\"pid\":%d}", (int)n->pid);
  } else if (!strcmp(op, "list")) {
    begin(&j, m, "sessions"); b_cat(&j, ",\"list\":[");
    int first = 1;
    for (int i = 0; i < MAX_SESSIONS; i++) if (sessions[i]) { b_cat(&j, first ? "{" : ",{"); info_json(&j, sessions[i]); b_cat(&j, "}"); first = 0; }
    b_cat(&j, "]}");
  } else if (!strcmp(op, "attach")) {
    if (!s) { answer_error(c, m, "no session"); return; }
    flush_pending(s);
    // A snapshot first (the history and the screen as escape codes, with the modes and the cursor), then the live bytes.
    size_t n = 0;
    // No palette: the app keeps its own theme colors.
    uint8_t* shot = format_rows(s, -1, -1, 1, 0, GHOSTTY_FORMATTER_EXTRAS_ALL & ~GHOSTTY_FORMATTER_EXTRA_PALETTE, &n);
    if (shot && n) send_data(c, s->id, (const char*)shot, n);
    free(shot);
    if (clients[c].fd < 0) return; // dropped: its slot follows nothing
    if (!s->attached[c]) { s->attached[c] = 1; s->nattached++; }
    begin(&j, m, "attached"); b_cat(&j, ","); info_json(&j, s); b_cat(&j, "}");
    send_json(c, &j); free(j.p);
    if (s->exited) exit_event(s, c);
    return;
  } else if (!strcmp(op, "detach")) {
    if (s && s->attached[c]) { s->attached[c] = 0; s->nattached--; }
    answer_id(c, m, "detached"); return;
  } else if (!strcmp(op, "resize")) {
    int cols = (int)j_n(m, "cols", 0), rows = (int)j_n(m, "rows", 0);
    if (s && !s->exited && cols > 0 && cols <= 1000 && rows > 0 && rows <= 500 && (cols != s->cols || rows != s->rows)) {
      set_size(s->fd, cols, rows);
      ghostty_terminal_resize(s->term, (uint16_t)cols, (uint16_t)rows, 10, 20);
      s->cols = cols; s->rows = rows;
    }
    answer_id(c, m, "resized"); return;
  } else if (!strcmp(op, "screen")) {
    // Lines [from, to] as tmux counts them: 0 is the top row of the screen, a negative number a row of the history.
    // joined: a wrapped line comes as one line. styled: each line has its SGR codes (capture-pane -e).
    if (!s) { answer_error(c, m, "no session"); return; }
    int hist = history_rows(s->term);
    int from = j_has(m, "from") ? (int)j_n(m, "from", 0) : 0;
    int to = j_has(m, "to") ? (int)j_n(m, "to", 0) : s->rows - 1;
    int64_t y0 = (int64_t)hist + from, y1 = (int64_t)hist + to;
    if (y0 < 0) y0 = 0;
    if (y1 > hist + s->rows - 1) y1 = hist + s->rows - 1;
    begin(&j, m, "screen"); b_cat(&j, ",\"id\":"); b_jcstr(&j, s->id); b_cat(&j, ",\"lines\":[");
    if (y0 <= y1) {
      size_t n = 0;
      uint8_t* text = format_rows(s, y0, y1, j_n(m, "styled", 0) != 0, j_n(m, "joined", 0) != 0, GHOSTTY_FORMATTER_EXTRAS_NONE, &n);
      if (text) {
        const char* p = (const char*)text; const char* end = p + n; int first = 1;
        while (p <= end) {
          const char* nl = memchr(p, '\n', (size_t)(end - p));
          const char* e = nl ? nl : end;
          size_t len = (size_t)(e - p);
          if (len && p[len - 1] == '\r') len--;
          if (!(nl == NULL && len == 0 && !first)) { if (!first) b_cat(&j, ","); b_jstr(&j, p, len); first = 0; }
          if (!nl) break;
          p = nl + 1;
        }
      }
      free(text);
    }
    GhosttyString title; memset(&title, 0, sizeof title);
    ghostty_terminal_get(s->term, GHOSTTY_TERMINAL_DATA_TITLE, &title);
    bool vis = true; ghostty_terminal_get(s->term, GHOSTTY_TERMINAL_DATA_CURSOR_VISIBLE, &vis);
    b_fmt(&j, "],\"cursor\":{\"x\":%d,\"y\":%d,\"visible\":%s},\"cols\":%d,\"rows\":%d,\"history\":%d,\"alternate\":%s,\"title\":",
          get_u16(s->term, GHOSTTY_TERMINAL_DATA_CURSOR_X), get_u16(s->term, GHOSTTY_TERMINAL_DATA_CURSOR_Y), vis ? "true" : "false",
          s->cols, s->rows, hist, alternate(s->term) ? "true" : "false");
    b_jstr(&j, (const char*)title.ptr, title.len);
    b_cat(&j, "}");
  } else if (!strcmp(op, "commands")) {
    // The OSC 133 command marks, oldest first: start and end in tmux lines (0 = the top row of the screen, negative =
    // history), null for a mark that left the history, for a mark of the screen that does not show now (the alternate screen of
    // vim), or for a command that still runs.
    if (!s) { answer_error(c, m, "no session"); return; }
    int hist = history_rows(s->term), alt = alternate(s->term);
    begin(&j, m, "commands"); b_cat(&j, ",\"id\":"); b_jcstr(&j, s->id); b_fmt(&j, ",\"history\":%d,\"list\":[", hist);
    for (int i = 0; i < s->ncmds; i++) {
      GhosttyPointCoordinate a, b;
      int ha = s->cmds[i].start_alt == alt && ghostty_tracked_grid_ref_point(s->cmds[i].start, GHOSTTY_POINT_TAG_SCREEN, &a) == GHOSTTY_SUCCESS;
      int hb = s->cmds[i].end && s->cmds[i].end_alt == alt && ghostty_tracked_grid_ref_point(s->cmds[i].end, GHOSTTY_POINT_TAG_SCREEN, &b) == GHOSTTY_SUCCESS;
      b_cat(&j, i ? ",{" : "{");
      if (ha) b_fmt(&j, "\"start\":%d", (int)a.y - hist); else b_cat(&j, "\"start\":null");
      if (hb) b_fmt(&j, ",\"end\":%d", (int)b.y - hist); else b_cat(&j, ",\"end\":null");
      b_fmt(&j, ",\"running\":%s,\"exit\":%d}", s->cmds[i].end ? "false" : "true", s->cmds[i].exit);
    }
    b_cat(&j, "]}");
  } else if (!strcmp(op, "kill")) {
    if (s && !s->exited) kill(s->pid, signal_of(j_s(m, "signal")));
    answer_id(c, m, "killed"); return;
  } else if (!strcmp(op, "forget")) {
    for (int i = 0; i < MAX_SESSIONS; i++) if (sessions[i] && sessions[i] == s && s->exited) free_session(i);
    answer_id(c, m, "forgot"); return;
  } else if (!strcmp(op, "quit")) {
    // An update of the host: mttyd asks the old one to go only when no program runs in it (force ends them).
    if (live() && !j_n(m, "force", 0)) {
      char e[64]; snprintf(e, sizeof e, "%d sessions still run", live()); answer_error(c, m, e); return;
    }
    begin(&j, m, "quit"); b_cat(&j, "}");
    for (int i = 0; i < MAX_SESSIONS; i++) if (sessions[i] && !sessions[i]->exited) kill(sessions[i]->pid, SIGHUP);
    quitting = 1;
  } else {
    char e[96]; snprintf(e, sizeof e, "unknown op %.60s", op); answer_error(c, m, e); return;
  }
  send_json(c, &j); free(j.p);
}

static void drop_client(int c) {
  Client* k = &clients[c];
  if (k->fd < 0) return;
  close(k->fd); k->fd = -1;
  free(k->in.p); free(k->out.p); memset(&k->in, 0, sizeof k->in); memset(&k->out, 0, sizeof k->out);
  for (int i = 0; i < MAX_SESSIONS; i++) if (sessions[i] && sessions[i]->attached[c]) { sessions[i]->attached[c] = 0; sessions[i]->nattached--; }
}

// Writes to the PTY without blocking: what it does not take waits in s->in_buf until poll says POLLOUT.
// The queue holds at most IN_QUEUE_MAX. Returns the bytes taken; the caller drops the rest.
static size_t session_write(Session* s, const char* d, size_t dn) {
  size_t taken = 0;
  while (dn && s->in_len == 0) {
    ssize_t w = write(s->fd, d, dn);
    if (w < 0 && errno == EINTR) continue;
    if (w <= 0) break;
    d += w; dn -= (size_t)w; taken += (size_t)w;
  }
  size_t room = IN_QUEUE_MAX - s->in_len;
  if (dn > room) dn = room;
  if (!dn) return taken;
  if (s->in_len + dn > s->in_cap) {
    size_t cap = s->in_cap ? s->in_cap : 4096;
    while (cap < s->in_len + dn) cap *= 2;
    char* nb = realloc(s->in_buf, cap);
    if (!nb) return taken;
    s->in_buf = nb; s->in_cap = cap;
  }
  memcpy(s->in_buf + s->in_len, d, dn); s->in_len += dn;
  return taken + dn;
}
static void drop_in(Session* s) { free(s->in_buf); s->in_buf = NULL; s->in_len = s->in_cap = 0; }
static void session_flush_in(Session* s) {
  if (!s->in_len || s->fd < 0) { drop_in(s); return; }
  ssize_t w = write(s->fd, s->in_buf, s->in_len);
  if (w < 0) { if (errno != EAGAIN && errno != EINTR) drop_in(s); return; }
  s->in_len -= (size_t)w;
  memmove(s->in_buf, s->in_buf + w, s->in_len);
  // A long input that waited does not keep its memory.
  if (!s->in_len && s->in_cap > 65536) drop_in(s);
}

// Handles the whole frames in the input of client c. mttyd sends the text, `kill` and `list` of all sessions over one connection, so
// input for a full session queue never stops it: the rest of that frame is dropped, and the client gets an error event for the session.
static void client_process(int c) {
  Client* k = &clients[c];
  while (b_len(&k->in) >= 5 && clients[c].fd >= 0) {
    unsigned char* h = (unsigned char*)b_data(&k->in);
    size_t len = (size_t)h[1] << 24 | (size_t)h[2] << 16 | (size_t)h[3] << 8 | h[4];
    if (len > (64u << 20)) { drop_client(c); return; }
    if (b_len(&k->in) < 5 + len) break;
    char type = (char)h[0];
    char* p = b_data(&k->in) + 5;
    if (type == 'D' && len >= 1) {
      size_t idn = (unsigned char)p[0];
      if (1 + idn <= len) {
        char id[256]; memcpy(id, p + 1, idn); id[idn] = 0;
        Session* s = find(id);
        const char* d = p + 1 + idn; size_t dn = len - 1 - idn;
        if (s && !s->exited && s->fd >= 0) {
          size_t took = session_write(s, d, dn);
          if (took < dn) {
            Buf j = { 0 };
            b_cat(&j, "{\"op\":\"error\",\"id\":"); b_jcstr(&j, s->id);
            b_fmt(&j, ",\"error\":\"the program does not read its input\",\"dropped\":%zu}", dn - took);
            send_json(c, &j); free(j.p);
          }
        }
      }
    } else if (type == 'J') {
      char* text = malloc(len + 1); if (!text) { drop_client(c); return; } memcpy(text, p, len); text[len] = 0;
      const char* q = text; Jv m;
      j_oom = 0;
      if (!j_parse(&q, &m, 0)) { if (m.t == JOBJ) request(c, &m); }
      else if (j_oom) drop_client(c);
      j_free(&m); free(text);
    }
    if (clients[c].fd >= 0) b_drop(&k->in, 5 + len);
  }
}

static void client_input(int c) {
  Client* k = &clients[c];
  char buf[65536];
  ssize_t n = read(k->fd, buf, sizeof buf);
  if (n == 0 || (n < 0 && errno != EAGAIN && errno != EINTR)) { drop_client(c); return; }
  if (n < 0) return;
  b_put(&k->in, buf, (size_t)n);
  if (k->in.bad) { drop_client(c); return; }
  client_process(c);
}

static void client_output(int c) {
  Client* k = &clients[c];
  while (b_len(&k->out)) {
    ssize_t w = write(k->fd, b_data(&k->out), b_len(&k->out));
    if (w > 0) { b_drop(&k->out, (size_t)w); continue; }
    if (w < 0 && (errno == EAGAIN || errno == EINTR)) return;
    drop_client(c); return;
  }
}

static void on_term(int sig) { (void)sig; }

int main(int argc, char** argv) {
  char def[512];
  if (argc > 1) sock_path = argv[1];
  else { snprintf(def, sizeof def, "%s/.config/mtty/ptyhost.sock", getenv("HOME") ? getenv("HOME") : "/root"); sock_path = def; }
  if (strlen(sock_path) >= sizeof(((struct sockaddr_un*)0)->sun_path)) { fprintf(stderr, "socket path too long\n"); return 2; }
  struct sockaddr_un a; memset(&a, 0, sizeof a); a.sun_family = AF_UNIX; strcpy(a.sun_path, sock_path);
  // One host for each socket: a socket that answers belongs to a running host. A dead one (a host that was killed) is removed.
  // The lock covers the steps up to listen(): of two hosts that start together, one removed the socket of the other, and that
  // one lived on with its sessions out of reach.
  char lp[600]; snprintf(lp, sizeof lp, "%s.lock", sock_path);
  int lock = open(lp, O_RDWR | O_CREAT | O_CLOEXEC, 0600);
  if (lock >= 0) while (flock(lock, LOCK_EX) && errno == EINTR) {}
  int probe = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
  if (connect(probe, (struct sockaddr*)&a, sizeof a) == 0) { close(probe); return 0; }
  close(probe);
  unlink(sock_path);
  listen_fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
  mode_t um = umask(077);
  if (bind(listen_fd, (struct sockaddr*)&a, sizeof a) || listen(listen_fd, 16)) { perror("bind"); return 1; }
  umask(um);
  { char pp[600]; snprintf(pp, sizeof pp, "%s.pid", sock_path); FILE* f = fopen(pp, "w"); if (f) { fprintf(f, "%d", (int)getpid()); fclose(f); } }
  if (lock >= 0) close(lock);
  // The host lives on when mttyd and its terminal go.
  signal(SIGHUP, SIG_IGN); signal(SIGPIPE, SIG_IGN);
  struct sigaction sa; memset(&sa, 0, sizeof sa); sa.sa_handler = on_term; sigaction(SIGCHLD, &sa, NULL);
  sigset_t chld; sigemptyset(&chld); sigaddset(&chld, SIGCHLD);
  sigprocmask(SIG_BLOCK, &chld, &wait_mask); sigdelset(&wait_mask, SIGCHLD);
  for (int i = 0; i < MAX_CLIENTS; i++) clients[i].fd = -1;

  struct pollfd pf[1 + MAX_CLIENTS + MAX_SESSIONS];
  int who[1 + MAX_CLIENTS + MAX_SESSIONS]; // >= 0 client, < 0: -(session + 1)
  int64_t quit_at = 0;
  for (;;) {
    reap();
    if (quitting && !quit_at) quit_at = mono_ms() + 100;
    if (quit_at && mono_ms() >= quit_at) {
      for (int c = 0; c < MAX_CLIENTS; c++) if (clients[c].fd >= 0) { fcntl(clients[c].fd, F_SETFL, 0); client_output(c); }
      unlink(sock_path); return 0;
    }
    int n = 0, timeout = -1; // ms; -1: nothing to do until a client, a program or SIGCHLD
    pf[n].fd = listen_fd; pf[n].events = POLLIN; who[n++] = MAX_CLIENTS;
    for (int c = 0; c < MAX_CLIENTS; c++) if (clients[c].fd >= 0) { pf[n].fd = clients[c].fd; pf[n].events = POLLIN | (b_len(&clients[c].out) ? POLLOUT : 0); who[n++] = c; }
    int64_t t = mono_ms();
    for (int i = 0; i < MAX_SESSIONS; i++) {
      Session* s = sessions[i]; if (!s) continue;
      if (s->pending.n) { int left = (int)(s->pending_since + BATCH_MS - t); if (left < 1) left = 0; if (timeout < 0 || left < timeout) timeout = left; }
      if (s->fd >= 0) { pf[n].fd = s->fd; pf[n].events = POLLIN | (s->in_len ? POLLOUT : 0); who[n++] = -(i + 1); }
    }
    if (quit_at) timeout = 20;
    struct timespec ts = { timeout / 1000, (timeout % 1000) * 1000000L };
    int r = ppoll(pf, (nfds_t)n, timeout < 0 ? NULL : &ts, &wait_mask);
    if (r < 0 && errno != EINTR) return 1;
    for (int i = 0; r > 0 && i < n; i++) {
      if (!pf[i].revents) continue;
      if (who[i] == MAX_CLIENTS) {
        int fd = accept4(listen_fd, NULL, NULL, SOCK_NONBLOCK | SOCK_CLOEXEC);
        if (fd < 0) continue;
        int c = 0; while (c < MAX_CLIENTS && clients[c].fd >= 0) c++;
        if (c == MAX_CLIENTS) { close(fd); continue; }
        clients[c].fd = fd;
      } else if (who[i] >= 0) {
        int c = who[i];
        if (clients[c].fd < 0) continue;
        if (pf[i].revents & POLLOUT) client_output(c);
        if (clients[c].fd >= 0 && pf[i].revents & (POLLIN | POLLHUP | POLLERR)) client_input(c);
      } else {
        Session* s = sessions[-who[i] - 1];
        if (s && s->fd >= 0 && pf[i].revents & POLLOUT) session_flush_in(s);
        if (s && s->fd >= 0 && pf[i].revents & (POLLIN | POLLHUP | POLLERR)) session_read(s);
      }
    }
    // Output that waited BATCH_MS goes out now; then each client gets what it can take.
    t = mono_ms();
    for (int i = 0; i < MAX_SESSIONS; i++) if (sessions[i] && sessions[i]->pending.n && t - sessions[i]->pending_since >= BATCH_MS) flush_pending(sessions[i]);
    for (int c = 0; c < MAX_CLIENTS; c++) if (clients[c].fd >= 0 && b_len(&clients[c].out)) client_output(c);
  }
}
