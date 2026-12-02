// mtty-hook: the C version of mttyd/hook.mjs. Claude Code starts it for each Notification and PermissionRequest hook
// event and sends the event as JSON on stdin. It does the same job as hook.mjs with no Node start (about 1 ms, not 57 ms).
// Files, all next to $MTTY_STATUS: .log (event log), .notify (Notification), .perm.<id>.json and .answer (permission request).
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

typedef struct { const char *p; size_t n; } Span; // a raw slice of the input; p is NULL when absent

static const char *skip_ws(const char *s, const char *e) {
  while (s < e && (*s == ' ' || *s == '\t' || *s == '\n' || *s == '\r')) s++;
  return s;
}

// Skips one JSON value and checks its structure. Returns the end, or NULL when the value is not valid.
static const char *skip_value(const char *s, const char *e, int depth) {
  s = skip_ws(s, e);
  if (s >= e || depth > 64) return NULL;
  if (*s == '"') {
    for (s++; s < e; s++) {
      if (*s == '\\') { s++; if (s >= e) return NULL; }
      else if (*s == '"') return s + 1;
      else if ((unsigned char)*s < 0x20) return NULL;
    }
    return NULL;
  }
  if (*s == '{' || *s == '[') {
    char close = *s == '{' ? '}' : ']';
    s = skip_ws(s + 1, e);
    if (s < e && *s == close) return s + 1;
    for (;;) {
      if (close == '}') {
        if (s >= e || *s != '"') return NULL;
        if (!(s = skip_value(s, e, depth + 1))) return NULL;
        s = skip_ws(s, e);
        if (s >= e || *s != ':') return NULL;
        s++;
      }
      if (!(s = skip_value(s, e, depth + 1))) return NULL;
      s = skip_ws(s, e);
      if (s >= e) return NULL;
      if (*s == close) return s + 1;
      if (*s != ',') return NULL;
      s = skip_ws(s + 1, e);
    }
  }
  const char *t = s;
  while (t < e && strchr("-+.eE0123456789abcdefghijklmnopqrstuvwxyz", *t)) t++;
  if (t == s) return NULL;
  size_t n = (size_t)(t - s);
  if (*s == 't' && !(n == 4 && !memcmp(s, "true", 4))) return NULL;
  if (*s == 'f' && !(n == 5 && !memcmp(s, "false", 5))) return NULL;
  if (*s == 'n' && !(n == 4 && !memcmp(s, "null", 4))) return NULL;
  if (*s != 't' && *s != 'f' && *s != 'n' && !strchr("-0123456789", *s)) return NULL;
  return t;
}

// The raw value of a top-level key of the object [s, e). Absent key: p is NULL. Invalid object: *bad is set.
static Span get(const char *s, const char *e, const char *key, int *bad) {
  Span r = { NULL, 0 };
  size_t kl = strlen(key);
  s = skip_ws(s, e);
  if (s >= e || *s != '{') { *bad = 1; return r; }
  s = skip_ws(s + 1, e);
  if (s < e && *s == '}') return r;
  for (;;) {
    const char *ks = s, *ke = skip_value(s, e, 1);
    if (!ke) { *bad = 1; return r; }
    s = skip_ws(ke, e);
    if (s >= e || *s != ':') { *bad = 1; return r; }
    const char *vs = skip_ws(s + 1, e), *ve = skip_value(vs, e, 1);
    if (!ve) { *bad = 1; return r; }
    if ((size_t)(ke - ks) == kl + 2 && !memcmp(ks + 1, key, kl)) { r.p = vs; r.n = (size_t)(ve - vs); }
    s = skip_ws(ve, e);
    if (s >= e) { *bad = 1; return r; }
    if (*s == '}') return r;
    if (*s != ',') { *bad = 1; return r; }
    s = skip_ws(s + 1, e);
  }
}

static int is_str(Span v) { return v.p && v.n >= 2 && v.p[0] == '"'; }
static int str_is(Span v, const char *lit) { size_t n = strlen(lit); return is_str(v) && v.n == n + 2 && !memcmp(v.p + 1, lit, n); }
static int is_null(Span v) { return v.p && v.n == 4 && !memcmp(v.p, "null", 4); }

// A string span cut to at most max content bytes, never inside an escape or a UTF-8 character. Returns a quoted string.
static Span cut(Span v, size_t max) {
  if (!is_str(v) || v.n - 2 <= max) return v;
  size_t i = 1;
  while (i < v.n - 1) {
    size_t step = 1;
    if (v.p[i] == '\\') step = v.p[i + 1] == 'u' ? 6 : 2;
    else if ((unsigned char)v.p[i] >= 0xF0) step = 4;
    else if ((unsigned char)v.p[i] >= 0xE0) step = 3;
    else if ((unsigned char)v.p[i] >= 0xC0) step = 2;
    if (i - 1 + step > max) break;
    i += step;
  }
  static char buf[1024];
  memcpy(buf, v.p, i);
  buf[i] = '"';
  Span r = { buf, i + 1 };
  return r;
}

static long long now_ms(void) { struct timespec t; clock_gettime(CLOCK_REALTIME, &t); return (long long)t.tv_sec * 1000 + t.tv_nsec / 1000000; }

static char *read_all(int fd, size_t *len) {
  size_t cap = 65536, n = 0;
  char *b = malloc(cap);
  if (!b) return NULL;
  for (;;) {
    if (n == cap) { cap *= 2; char *nb = realloc(b, cap); if (!nb) { free(b); return NULL; } b = nb; }
    ssize_t r = read(fd, b + n, cap - n);
    if (r < 0 && errno == EINTR) continue;
    if (r <= 0) break;
    n += (size_t)r;
  }
  *len = n;
  return b;
}

static void write_file(const char *path, const char *mode, const char *data, size_t n) {
  int fd = open(path, O_WRONLY | O_CREAT | (mode[0] == 'a' ? O_APPEND : O_TRUNC), 0644);
  if (fd < 0) return;
  while (n) { ssize_t w = write(fd, data, n); if (w < 0) { if (errno == EINTR) continue; break; } data += w; n -= (size_t)w; }
  close(fd);
}

typedef struct { char *b; size_t n, cap; } Buf;
static void add(Buf *b, const char *s, size_t n) {
  if (b->n + n + 1 > b->cap) { b->cap = (b->n + n + 1) * 2; b->b = realloc(b->b, b->cap); if (!b->b) _exit(0); }
  memcpy(b->b + b->n, s, n);
  b->n += n;
  b->b[b->n] = 0;
}
static void adds(Buf *b, const char *s) { add(b, s, strlen(s)); }

static char base[4200];
static void clean(void) {
  char p[4300];
  snprintf(p, sizeof p, "%s.json", base); unlink(p);
  snprintf(p, sizeof p, "%s.answer", base); unlink(p);
}
static void on_term(int sig) { (void)sig; clean(); _exit(0); }

int main(void) {
  const char *status = getenv("MTTY_STATUS");
  size_t len = 0;
  char *raw = read_all(0, &len);
  if (!raw) return 0;
  int bad = 0;
  const char *s = skip_ws(raw, raw + len);
  Span top = { s, (size_t)(raw + len - s) };
  if (!top.n || *s != '{' || !skip_value(s, raw + len, 0)) return 0;
  const char *e = raw + len;
  if (!status || !*status || strlen(status) > 4000) return 0;
  Span ev = get(s, e, "hook_event_name", &bad), tool = get(s, e, "tool_name", &bad);
  if (bad) return 0;
  char path[4300];

  Buf lg = { 0 };
  #define LOG(extra_key, extra_val) do { \
    char at[40]; snprintf(at, sizeof at, "{\"at\":%lld", now_ms()); lg.n = 0; adds(&lg, at); \
    Span _e = ev, _t = tool; \
    if (_e.p && !is_null(_e)) { adds(&lg, ",\"event\":"); add(&lg, _e.p, _e.n); } \
    if (_t.p && !is_null(_t)) { adds(&lg, ",\"tool\":"); add(&lg, _t.p, _t.n); } \
    Span _x = (extra_val); if (_x.p) { adds(&lg, ",\"" extra_key "\":"); add(&lg, _x.p, _x.n); } \
    adds(&lg, "}\n"); snprintf(path, sizeof path, "%s.log", status); write_file(path, "a", lg.b, lg.n); } while (0)

  if (str_is(ev, "Notification")) {
    Span type = get(s, e, "notification_type", &bad), msg = get(s, e, "message", &bad);
    LOG("type", type);
    char at[40];
    Buf nb = { 0 };
    snprintf(at, sizeof at, "{\"at\":%lld", now_ms()); adds(&nb, at);
    if (type.p && !is_null(type)) { adds(&nb, ",\"type\":"); add(&nb, type.p, type.n); }
    adds(&nb, ",\"message\":");
    if (is_str(msg)) { Span m = cut(msg, 300); add(&nb, m.p, m.n); } else adds(&nb, "\"\"");
    adds(&nb, "}");
    snprintf(path, sizeof path, "%s.notify", status);
    write_file(path, "w", nb.b, nb.n);
    return 0;
  }
  // The plan card is not a yes or no question: the terminal screen shows it.
  if (!str_is(ev, "PermissionRequest") || str_is(tool, "ExitPlanMode")) {
    if (str_is(ev, "PermissionRequest")) { const char *n = "\"left to the screen\""; Span x = { n, strlen(n) }; LOG("note", x); }
    return 0;
  }
  { Span none = { NULL, 0 }; LOG("x", none); }

  unsigned char rnd[4] = { 0 };
  int rf = open("/dev/urandom", O_RDONLY);
  if (rf >= 0) { if (read(rf, rnd, 4) < 0) rnd[0] = (unsigned char)getpid(); close(rf); }
  snprintf(base, sizeof base, "%s.perm.%02x%02x%02x%02x", status, rnd[0], rnd[1], rnd[2], rnd[3]);
  signal(SIGTERM, on_term);
  signal(SIGINT, on_term);

  Span input = get(s, e, "tool_input", &bad), sug = get(s, e, "permission_suggestions", &bad), mode = get(s, e, "permission_mode", &bad);
  Buf rq = { 0 };
  char hd[80];
  snprintf(hd, sizeof hd, "{\"at\":%lld,\"pid\":%ld", now_ms(), (long)getpid()); adds(&rq, hd);
  if (tool.p && !is_null(tool)) { adds(&rq, ",\"tool\":"); add(&rq, tool.p, tool.n); }
  if (input.p && !is_null(input)) { adds(&rq, ",\"input\":"); add(&rq, input.p, input.n); }
  adds(&rq, ",\"suggestions\":");
  if (sug.p && sug.n && sug.p[0] != 'n' && sug.p[0] != 'f' && !(sug.p[0] == '0')) add(&rq, sug.p, sug.n); else adds(&rq, "[]");
  if (mode.p && !is_null(mode)) { adds(&rq, ",\"mode\":"); add(&rq, mode.p, mode.n); }
  adds(&rq, "}");
  char tmp[4300], json[4300], ans[4300];
  snprintf(tmp, sizeof tmp, "%s.tmp", base); snprintf(json, sizeof json, "%s.json", base); snprintf(ans, sizeof ans, "%s.answer", base);
  write_file(tmp, "w", rq.b, rq.n);
  rename(tmp, json);
  free(raw);

  struct timespec nap = { 0, 150000000 };
  while (access(ans, F_OK) != 0) nanosleep(&nap, NULL);
  size_t al = 0;
  int af = open(ans, O_RDONLY);
  char *ab = af >= 0 ? read_all(af, &al) : NULL;
  if (af >= 0) close(af);
  clean();
  if (!ab) return 0;
  bad = 0;
  const char *as = skip_ws(ab, ab + al);
  if (as >= ab + al || *as != '{' || !skip_value(as, ab + al, 0)) return 0;
  Span beh = get(as, ab + al, "behavior", &bad);
  if (bad || !is_str(beh) || beh.n == 2) return 0; // no decision: Claude Code asks in the terminal
  Buf out = { 0 };
  adds(&out, "{\"hookSpecificOutput\":{\"hookEventName\":\"PermissionRequest\",\"decision\":{\"behavior\":");
  if (str_is(beh, "allow")) {
    adds(&out, "\"allow\"");
    Span up = get(as, ab + al, "updatedPermissions", &bad), ui = get(as, ab + al, "updatedInput", &bad);
    // Same as the JS truthy test: null, false, 0 and "" leave the key out.
    if (up.p && !is_null(up) && up.p[0] != 'f' && up.p[0] != '0' && up.n != 2) { adds(&out, ",\"updatedPermissions\":"); add(&out, up.p, up.n); }
    if (ui.p && !is_null(ui) && ui.p[0] != 'f' && ui.p[0] != '0' && ui.n != 2) { adds(&out, ",\"updatedInput\":"); add(&out, ui.p, ui.n); }
  } else {
    Span m = get(as, ab + al, "message", &bad);
    adds(&out, "\"deny\",\"message\":");
    if (is_str(m) && m.n > 2) add(&out, m.p, m.n); else adds(&out, "\"Denied in the app\"");
  }
  adds(&out, "}}}");
  fwrite(out.b, 1, out.n, stdout);
  return 0;
}
