/* Live screen for supported FM-1 releases: called each time the firmware starts a transfer to its display (SPI1's DMA).
 * While a viewer asks for it over USB-MIDI, the transfer's bytes go to the computer too, run-length coded in SysEx.
 * It keeps nothing in RAM of its own: only the stack, the viewer's request where the USB hardware put it, and the firmware's own buffer for what it
 * sends. The chip does not say where those two are (WL82.h: the endpoints' addresses and counts are write-only), so whoever puts this into a firmware
 * passes them. No viewer: a few register reads, and back.
 *
 * viewer -> FM-1   F0 7D 4C 56 01 F7            (again every 100 ms or so. Another message stops it, or 0.8 s without
 *                  one, counted in USB frames: the time goes over the request, once the firmware is done with it)
 * FM-1 -> viewer   F0 7D 4C 57 at[3] (total[3]) tokens.. F7       (7-bit; each message is one USB packet, so a note
 *                  the firmware sends meanwhile never lands inside one)
 *   at: where in the transfer this goes, in bytes; | 1 << 20: raw bytes, not tokens; | 1 << 19: a command (D/C low)
 *   total: the transfer's length, only when at is 0
 *   a token is `count` pixels of one colour (16 bits, in the panel's byte order as RGB565):
 *     0 nnnn cc  c c     a new colour: 2 + 7 + 7 bits; also goes into the 8 last colours. n: count - 1, 15: 2 more septets: count - 16
 *     1 iii nnn          one of this transfer's last 8 colours. n: count - 1, 7: 2 more septets: count - 8
 *   raw (a transfer of 16 bytes or less, or an odd one): its bytes as 2 septets each */
typedef unsigned int u32; typedef unsigned short u16; typedef unsigned char u8;
#define R(a) (*(volatile u32 *)(a))
#define IN static inline __attribute__((always_inline))
#define CON0 R(0x11800u)
#define CON1 R(0x11804u)
/* USB-MIDI is endpoint 1 in the community's drivers, 4 in M-VAVE's own */
#define TXCNT(ep) R((ep) == 1u ? 0x1180Cu : 0x11834u)      /* (write-only, as is TXADR) */
#define TXADR(ep) R((ep) == 1u ? 0x1181Cu : 0x11838u)
typedef struct { u32 buf[16]; u32 n, k, ev, dead, len, ep, home; } W;

static __attribute__((noinline)) u32 sie(u32 cmd)
{
    u32 i;
    for (i = 0; i < 24u; i++)                         /* accesses a few cycles apart make the controller babble, and the host turns the port off */
        __asm__ volatile("nop");
    CON1 = cmd;
    __asm__ volatile("csync" ::: "memory");
    for (i = 2000; !(CON1 & 0x8000u) && --i;)
        ;
    return CON1 & 0xFFu;
}
#define LOCK(f) __asm__ volatile("%0 = icfg\n\tcli" : "=r"(f) :: "memory")
#define UNLOCK(f) __asm__ volatile("csync\n\ticfg = %0" :: "r"(f) : "memory")
#define RD(r) sie((r) << 8 | 0x4000u)
#define WR(r, v) sie((r) << 8 | (v))

/* The packet, once the one before it has gone (TxPktRdy), out of the buffer the firmware sends its own from: it leaves that alone until this has gone
 * too. Its INDEX stays as it was. */
static __attribute__((noinline)) u32 tx(W *w)
{
    u32 ix, csr, f, i;
    LOCK(f);
    ix = RD(14u);
    WR(14u, w->ep);
    csr = RD(17u);
    if (!(csr & 1u)) {
        for (i = 0; i < 16u; i++)
            ((volatile u32 *)w->home)[i] = w->buf[i];
        __asm__ volatile("csync" ::: "memory");
        TXADR(w->ep) = w->home;
        TXCNT(w->ep) = w->n;
        __asm__ volatile("csync" ::: "memory");
        WR(17u, csr | 1u);
    }
    WR(14u, ix);
    UNLOCK(f);
    return csr & 1u;
}
static __attribute__((noinline)) void flush(W *w)
{
    u32 i;
    if (w->n && !w->dead) {
        for (i = 4000; tx(w) && --i;)
            ;
        w->dead = !i;
    }
    w->n = 0;
}
static __attribute__((noinline)) void event(W *w, u32 cin)
{
    w->buf[w->n >> 2] = cin | w->ev << 8;
    w->n += 4;
    w->k = w->ev = 0;
    if (w->n == 64u)
        flush(w);
}
static __attribute__((noinline)) void put(W *w, u32 b)
{
    if (w->k == 24u)
        event(w, 4);
    w->len++;
    w->ev |= b << w->k;
    w->k += 8;
}

/* is a viewer asking? rx: where the firmware has the endpoint's packets */
static __attribute__((noinline)) u32 asked(u32 ep, u32 rx)
{
    u32 w, ix, now, held, f;
    if (!(CON0 & 4u))
        return 0;
    __asm__ volatile("ssync" ::: "memory");
    w = R(rx + 4u);
    if (R(rx) != 0x4C7DF004u || (w != 0xF7015607u && w >> 24 != 0x5Eu))
        return 0;
    LOCK(f);
    ix = RD(14u);
    now = RD(12u);
    now |= (RD(13u) & 7u) << 8;
    WR(14u, ep);
    held = RD(20u) & 1u;                              /* RxPktRdy: the firmware has not read it yet */
    WR(14u, ix);
    if (w == 0xF7015607u) {
        if (!held)
            R(rx + 4u) = 0x5E000000u | now;
    } else if (((now - w) & 0x7FFu) > 800u)
        w = R(rx) = 0;
    UNLOCK(f);
    return w;
}

__attribute__((section(".live"), used)) void live(const u32 *regs, u32 pn, u32 rx, u32 tx)
{
    u32 p = regs[pn & 15u], two = rx >> 25 << 2, n = pn & 256u ? pn >> 12 : regs[pn >> 4 & 15u], at = 0, i, raw, last[8], li = 0;
    W w;
    if (!n || n >> 19)
        return;
    /* rx: the buffer, and in its upper 7 bits how many words further there is a second one. pn & 1024: endpoint 4 */
    rx &= 0x1FFFFFFu;
    w.ep = pn & 1024u ? 4u : 1u;
    w.home = tx;
    if (!asked(w.ep, rx) && !(two && asked(w.ep, rx += two)))
        return;
    w.n = w.k = w.ev = w.dead = 0;
    raw = (n <= 16u || (n | p) & 1u) << 20 | (~R(0x50080u) & 256u) << 11;   /* (D/C low: a command) */
    for (i = 0; i < 8u; i++)
        last[i] = 0x10000u;
    while (at < n && !w.dead) {
        u32 t = at | raw;
        w.len = 0;
        put(&w, 0xF0); put(&w, 0x7D); put(&w, 0x4C); put(&w, 0x57);
        for (i = 0; i < 21u; i += 7u)
            put(&w, t >> i & 127u);
        for (i = 0; !at && i < 21u; i += 7u)
            put(&w, n >> i & 127u);
        while (at < n && w.len < 43u) {              /* (48 a packet: a token of 5 at most, and F7) */
            u32 c, run = 1, most;
            if (raw >> 20) {
                c = *(const u8 *)(p + at++);
                put(&w, c & 127u); put(&w, c >> 7);
                continue;
            }
            c = *(const u16 *)(p + at);
            most = (n - at) >> 1;
            if (most > 16000u)
                most = 16000u;
            while (run < most && *(const u16 *)(p + at + 2u * run) == c)
                run++;
            at += 2u * run;
            for (i = 0; i < 8u && last[i] != c; i++)
                ;
            if (i < 8u) {
                put(&w, 64u | i << 3 | (run > 7u ? 7u : run - 1u));
                run -= 8u;
                if ((int)run >= 0) { put(&w, run & 127u); put(&w, run >> 7); }
            } else {
                last[li++ & 7u] = c;
                put(&w, (run > 15u ? 15u : run - 1u) << 2 | c >> 14);
                put(&w, c >> 7 & 127u); put(&w, c & 127u);
                run -= 16u;
                if ((int)run >= 0) { put(&w, run & 127u); put(&w, run >> 7); }
            }
        }
        put(&w, 0xF7);
        event(&w, 4u + (w.k >> 3));
        flush(&w);
    }
    if (w.dead)                                       /* the computer takes nothing any more: until it asks again */
        R(rx) = 0;
}
