/*
 * Project Drishti · Any data. Any domain. One grammar.
 *
 * Copyright (c) 2026 Ashutosh Sinha <ajsinha@gmail.com>.
 * All rights reserved.
 *
 * PROPRIETARY AND CONFIDENTIAL.
 *
 * This file is the confidential and proprietary property of Ashutosh Sinha.
 * Unauthorised copying, use, modification, distribution or disclosure of this
 * file, via any medium, is strictly prohibited except with the express prior
 * written permission of the copyright holder.
 *
 * See the LICENSE file in the root of this repository for the full terms.
 */
package com.ash.drishtiplatform.risk.market.engine;

import com.ash.drishtiplatform.api.engine.Answer;
import com.ash.drishtiplatform.api.engine.Answers;
import com.ash.drishtiplatform.api.engine.Cell;
import com.ash.drishtiplatform.api.engine.Control;
import com.ash.drishtiplatform.api.engine.EngineException;
import com.ash.drishtiplatform.api.engine.EngineException.Kind;
import com.ash.drishtiplatform.api.engine.EngineMeter;
import com.ash.drishtiplatform.api.engine.Explaining;
import com.ash.drishtiplatform.api.engine.Explanation;
import com.ash.drishtiplatform.api.engine.Filter;
import com.ash.drishtiplatform.api.engine.MemoryBudget;
import com.ash.drishtiplatform.api.engine.Missing;
import com.ash.drishtiplatform.api.engine.Request;
import com.ash.drishtiplatform.api.engine.Session;
import com.ash.drishtiplatform.api.engine.Snapshot;
import com.ash.drishtiplatform.api.engine.Table;
import com.ash.drishtiplatform.api.engine.Visibility;
import com.ash.drishtiplatform.risk.kernel.workbook.AnswerBook;
import com.ash.drishtiplatform.quant.var.VarLens;
import com.ash.drishtiplatform.quant.frtb.FrtbSa;
import java.io.IOException;
import java.io.OutputStream;
import com.ash.drishtiplatform.quant.var.VarCalc;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A market-risk session: one business date's inputs and the books built from them, one per (scenario set, window, currency,
 * visibility). A book is built at its first ask and kept for the session; a viewer's book is built from the rows that viewer may see,
 * so an answer never depends on rows outside the visibility (filter equivalence holds by construction). The outputs over earlier dates
 * and over the sensitivities read their own inputs under their own filters; each output that lacks an input it needs is answered
 * NOT_FOUND by name while the others are answered (a partial answer).
 */
public final class MarketSession implements Session, Explaining {

    /** The outputs answered from a book of scenario vectors. */
    static final Set<String> BOOK = Set.of("node-var", "node-components", "basket-var", "headline", "node-pvar", "node-pvar-components",
            "node-var-horizon", "what-if");
    /** The inputs each other output cannot be answered without. */
    static final Map<String, List<String>> NEEDS = Map.ofEntries(
            Map.entry("backtest", List.of(MarketExtras.HISTORY, MarketExtras.DESK_PNL)),
            Map.entry("backtest-days", List.of(MarketExtras.HISTORY, MarketExtras.DESK_PNL)),
            Map.entry("official-history", List.of(MarketExtras.HISTORY)),
            Map.entry("official-backtest", List.of(MarketExtras.HISTORY)),
            Map.entry("period-stats", List.of(MarketExtras.HISTORY)),
            Map.entry("official-statistics", List.of(MarketExtras.HISTORY)),
            Map.entry("regulatory-report", List.of(MarketExtras.HISTORY, MarketExtras.REPORT_ROW)),
            Map.entry("stress-window", List.of(MarketExtras.PNL_HISTORY)),
            Map.entry("sensitivity-sum", List.of(MarketExtras.SENSITIVITY, MarketExtras.FACTOR)),
            Map.entry("sensitivity-ladder", List.of(MarketExtras.SENSITIVITY, MarketExtras.FACTOR)),
            Map.entry("frtb-sa", List.of(MarketExtras.SENSITIVITY, MarketExtras.FACTOR)),
            Map.entry("frtb-contributions", List.of(MarketExtras.SENSITIVITY, MarketExtras.FACTOR)));

    private final MarketRiskEngine engine;
    private final Snapshot snapshot;
    private final MarketDay day;
    private final Map<MarketBooks.Key, MarketBooks.Built> books = new ConcurrentHashMap<>();
    /** Each built book's reservation (its held bytes), by its key: a trimmed book gives its own back. */
    private final Map<MarketBooks.Key, MemoryBudget.Reservation> holds = new ConcurrentHashMap<>();
    /** When each book was last asked (nanoseconds): a trim closes only books not asked within the grace. */
    private final Map<MarketBooks.Key, Long> asked = new ConcurrentHashMap<>();

    /** The context's clock in nanoseconds (the kit refuses any other clock). */
    private long tick() {
        return engine.context().clock().millis() * 1_000_000L;
    }
    /** The book the session was opened for (its first): never trimmed. */
    private volatile MarketBooks.Key opened;
    /** A book asked within this is kept by a trim (the host's snapshot grace, two minutes). */
    private volatile long bookGraceNanos = java.util.concurrent.TimeUnit.SECONDS.toNanos(120);

    /** The grace a book asked within is kept by a trim (a test shortens it). */
    void bookGrace(java.time.Duration d) {
        bookGraceNanos = d.toNanos();
    }
    /** The position caches' room, granted by the engine's budget in steps (heap review item 2): one reservation, sized to the grants. */
    private final java.util.Deque<long[]> cacheSteps = new java.util.ArrayDeque<>();
    /** The most a session's position caches keep together (heap review item 9: the engine's double[] stays small; a vector is summed in ms). */
    static final long POSITION_CACHE_MAX = 4L << 20;
    private final java.util.Deque<MemoryBudget.Reservation> cacheHolds = new java.util.ArrayDeque<>();
    /** Asks, explanations and workbooks hold it shared; a trim drops the extras only when it gets it alone (none is reading them). */
    private final java.util.concurrent.locks.ReentrantReadWriteLock reading = new java.util.concurrent.locks.ReentrantReadWriteLock();
    /** The books asks, explanations and workbooks in flight read now, by key (a count each): an eviction never takes one. */
    private final Map<MarketBooks.Key, Integer> pins = new ConcurrentHashMap<>();
    /** The calling thread's in-flight ask: how deep it is entered and the books it has pinned (released when it leaves). */
    private final ThreadLocal<Scope> scope = new ThreadLocal<>();
    /** The book being built now (guarded by {@code books}); null between builds. */
    /** What a kept build holds per row beside the host's scratch rows (its ids, columns and row texts), measured by KeptBuildHeapProfile, rounded up. */
    static final long KEPT_ROW_BYTES = 1_536;
    private Building building;
    /** The session's books whose rows are the host's mapped pages (identity). */
    private final Set<com.ash.drishtiplatform.risk.market.calc.VarBook> mapped = java.util.Collections.newSetFromMap(new ConcurrentHashMap<>());
    private volatile boolean closed;
    /** Why this date's rows are not one run the engine can answer ({@link MarketRunChecks}), once a read found it: no later ask reads again. */
    private volatile EngineException refused;

    MarketSession(MarketRiskEngine engine, Snapshot snapshot, MarketDay day) {
        this.engine = engine;
        this.snapshot = snapshot;
        this.day = day;
    }

    @Override
    public Snapshot snapshot() {
        return snapshot;
    }

    @Override
    public long memoryBytes() {
        if (closed) {
            return 0;
        }
        long b = day.bytes();
        for (MarketBooks.Built x : books.values()) {
            b += held(x);
        }
        return b;
    }

    /**
     * The heap bytes a built book holds: its skeleton and what the session derived from it; the rows of a book read from the host's
     * kept image are the host's mapped pages, not this session's heap (a heap image, as a kit without kept files gives, is counted).
     */
    long held(MarketBooks.Built x) {
        com.ash.drishtiplatform.risk.market.calc.VarBook v = x.book();
        return v.heapBytes() - (mapped.contains(v) ? v.vectorBytes() : 0) + x.derived().bytes();
    }

    private static final class Scope {
        int depth;
        final List<MarketBooks.Key> keys = new java.util.ArrayList<>();
    }

    /** An ask, explanation or workbook enters: it reads shared, and the books it asks are pinned until it leaves. */
    private void enter() {
        reading.readLock().lock();
        Scope sc = scope.get();
        if (sc == null) {
            scope.set(sc = new Scope());
        }
        sc.depth++;
    }

    private void leave() {
        Scope sc = scope.get();
        if (sc != null && --sc.depth == 0) {
            scope.remove();
            for (MarketBooks.Key k : sc.keys) {
                pins.compute(k, (x, n) -> n == null || n <= 1 ? null : n - 1);
            }
        }
        reading.readLock().unlock();
    }

    /** Pins a book for the calling ask (before it is looked up: an eviction in between cannot take it). */
    private void pin(MarketBooks.Key key) {
        Scope sc = scope.get();
        if (sc != null) {
            pins.merge(key, 1, Integer::sum);
            sc.keys.add(key);
        }
    }

    /** Books evicted ahead of the grace because the budget refused a build (a count that keeps rising means books alternate: thrash). */
    private final java.util.concurrent.atomic.AtomicLong forced = new java.util.concurrent.atomic.AtomicLong();

    long forcedEvictions() {
        return forced.get();
    }

    private boolean pinned(MarketBooks.Key key) {
        return pins.containsKey(key);
    }

    /**
     * Drops the book when no ask pins it, the check and the drop atomic against {@link #pin} (both under the pin's bin lock): an ask that
     * pins after this returns finds the book gone and maps it again; one that pinned first keeps it. True only when a book was really dropped.
     */
    private boolean dropIfIdle(MarketBooks.Key k) {
        boolean[] dropped = {false};
        pins.compute(k, (x, n) -> {
            if (n == null) {
                dropped[0] = dropBook(k);
            }
            return n;
        });
        return dropped[0];
    }

    /**
     * Room for a build that the budget refused (one eviction pass): drops books beyond the grace's idleness, least recently asked first,
     * never {@code keep} (the book being asked for) and never a book an ask in flight reads; stops as soon as {@code room} succeeds.
     * A dropped book costs a re-map of its kept image at its next ask, not a rebuild. Under the books' lock (a build holds it).
     */
    private boolean evictForRoom(MarketBooks.Key keep, java.util.function.BooleanSupplier room) {
        List<MarketBooks.Key> idle = asked.entrySet().stream().filter(e -> !e.getKey().equals(keep) && !pinned(e.getKey()))
                .sorted(Map.Entry.comparingByValue()).map(Map.Entry::getKey).toList();
        for (MarketBooks.Key k : idle) {
            if (!dropIfIdle(k)) {
                continue;                                               // pinned meanwhile, or not there: nothing evicted, nothing counted
            }
            long n = forced.incrementAndGet();
            engine.context().log().warn("market-risk: memory budget refused the build of " + keep + "; evicted idle book " + k
                    + " ahead of its grace (forced eviction #" + n + "; its image is re-mapped at its next ask, not rebuilt)");
            if (room.getAsBoolean()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Answer ask(Request request, Control control) throws EngineException {
        engine.running();
        for (String out : request.outputs()) {
            MarketGrants.admit(request, out);                           // no grants: refused; a limited caller is not given what the grants do not cut
        }
        enter();
        try {
            return engine.meter().measure(() -> answer(request, control), Math.max(0, day.vectorRows()), 0);
        } finally {
            leave();
        }
    }

    /**
     * Gives back warm heap state (design S2, heap review item 3), in order, until about {@code bytes} are released: the derived node and
     * position measures, the position caches (their budget room with them), the extra inputs read (only while no ask reads them), then the
     * books not asked within the grace, never the book the session was opened for. All of it is made again, or mapped from the kept
     * image, at the next ask that needs it. Beside asks: an ask keeps what it already holds.
     */
    @Override
    public long trim(long bytes) {
        if (closed) {
            return 0;
        }
        long before = memoryBytes();
        long freed = 0;
        for (MarketBooks.Built b : books.values()) {                    // (1) the derived measures
            freed += b.derived().dropMeasures();
        }
        if (freed < bytes) {                                            // (2) the position caches and their granted room
            long room = 0;
            for (MarketBooks.Built b : books.values()) {
                room += b.book().dropPositionCache();
            }
            giveBackCache(room);
            freed = Math.max(0, before - memoryBytes());
        }
        if (freed < bytes && reading.writeLock().tryLock()) {           // (3) the extras: only when no ask is reading them
            try {
                day.extras().drop();
            } finally {
                reading.writeLock().unlock();
            }
            freed = Math.max(0, before - memoryBytes());
        }
        if (freed < bytes) {                                            // (4) books not asked within the grace, least recently asked first
            long now = tick();
            List<MarketBooks.Key> old = asked.entrySet().stream().filter(e -> !e.getKey().equals(opened) && !pinned(e.getKey()) && now - e.getValue() >= bookGraceNanos)
                    .sorted(Map.Entry.comparingByValue()).map(Map.Entry::getKey).toList();
            for (MarketBooks.Key k : old) {
                if (Math.max(0, before - memoryBytes()) >= bytes) {
                    break;
                }
                dropIfIdle(k);
            }
            freed = Math.max(0, before - memoryBytes());
        }
        return Math.max(0, before - memoryBytes());
    }

    /** One book out of the session: its reservation back; its rows stay in the kept image (the next ask maps them again). */
    private boolean dropBook(MarketBooks.Key k) {
        MarketBooks.Built b = books.remove(k);                          // no lock: a build holds the books' lock and may be asking for room
        asked.remove(k);
        if (b == null) {
            return false;
        }
        giveBackCache(b.book().dropPositionCache());
        mapped.remove(b.book());
        MemoryBudget.Reservation h = holds.remove(k);
        if (h != null) {
            h.close();
        }
        return true;
    }

    /** Grants a book's position cache {@code bytes} more room from the engine's budget: false when it cannot give them now. */
    private boolean grantCache(long bytes) {
        if (closed) {
            return false;
        }
        synchronized (cacheHolds) {
            long granted = 0;
            for (long[] st : cacheSteps) {
                granted += st[0];
            }
            if (granted + bytes > POSITION_CACHE_MAX) {
                return false;                                           // the session's position vectors keep at most this; the rest summed when asked
            }
        }
        MemoryBudget.Reservation r;
        try {                                                           // no lock held: the budget may ask other sessions for room
            r = engine.context().memory().reserve(bytes, "market-risk position vectors of " + snapshot.text());
        } catch (EngineException e) {
            return false;                                               // summed on each ask instead
        }
        synchronized (cacheHolds) {
            if (closed) {
                r.close();
                return false;
            }
            cacheHolds.push(r);
            cacheSteps.push(new long[] {bytes});
        }
        return true;
    }

    /** Takes {@code bytes} of the position caches' room back into the engine's budget (a shrink never waits nor asks for room). */
    private void giveBackCache(long bytes) {
        synchronized (cacheHolds) {
            while (bytes > 0 && !cacheHolds.isEmpty()) {
                long[] size = cacheSteps.peek();
                MemoryBudget.Reservation r = cacheHolds.peek();
                if (size[0] <= bytes) {
                    bytes -= size[0];
                    cacheSteps.pop();
                    cacheHolds.pop().close();
                } else {
                    try {
                        r.resize(size[0] - bytes);
                        size[0] -= bytes;
                    } catch (EngineException e) {
                        // not reached: a smaller size is released at once
                    }
                    bytes = 0;
                }
            }
        }
    }

    /** What one request computed, kept for the explanation and the workbook of the same request. */
    private final class Computed {
        final Request request;
        final Control control;
        final Map<String, Object> made = new LinkedHashMap<>();
        MarketBooks.Built built;
        MarketBooks.Built horizonBook;
        boolean noFx;

        Computed(Request request, Control control) {
            this.request = request;
            this.control = control;
        }

        MarketBooks.Built book() throws EngineException {
            if (built == null) {
                built = MarketSession.this.book(request, control, null);
                noFx = built == null;
            }
            return built;
        }

        MarketBooks.Built horizon() throws EngineException {
            if (horizonBook == null) {
                if (Boolean.TRUE.equals(request.param("stressed"))) {
                    horizonBook = MarketSession.this.book(request, control, day.stressSet());
                } else {
                    horizonBook = book();
                }
            }
            return horizonBook;
        }

        @SuppressWarnings("unchecked")
        <T> T get(String key, Make<T> make) throws EngineException {
            Object have = made.get(key);
            if (have == null) {
                have = make.make();
                made.put(key, have);
            }
            return (T) have;
        }
    }

    @FunctionalInterface
    private interface Make<T> {
        T make() throws EngineException;
    }

    private Answer answer(Request request, Control control) throws EngineException {
        Map<String, Missing> missing = missing(request, control);
        Computed c = new Computed(request, control);
        List<Table> tables = new ArrayList<>();
        for (String out : request.outputs()) {
            control.check();
            if (missing.values().stream().anyMatch(m -> m.outputs().contains(out))) {
                continue;
            }
            Table t = table(c, out);
            if (t == null) {                                                // the reporting currency has no FX on the set
                String cur = String.valueOf(request.param("currency"));
                missing.put(MarketDay.FX + "|" + out, new Missing(MarketDay.FX, MarketDay.CONTRACT.get(MarketDay.FX), snapshot, List.of("RATES of " + cur),
                        List.of(out)));
                continue;
            }
            tables.add(t);
        }
        List<Missing> named = merge(missing);
        if (tables.isEmpty()) {
            return Answers.notFound(engine.context(), this, request, named);
        }
        Answer answer = named.isEmpty() ? Answers.complete(engine.context(), this, request, tables)
                : Answers.of(engine.context(), this, request, tables, named);
        return Answers.withNotes(Answers.withoutOptional(answer, engine.descriptor(), absentOptional(request, control)), rowNotes(request, control));
    }

    /** The rows left out a note names. */
    private static final int NAMED = 20;

    /**
     * Two notes a scenario set whose book this ask read: how many failed trades it left out, and how many rows that cannot be used, the first of
     * them named with the reason; 0 said too (no note: not counted). A viewer who does not see every row is told of their own rows alone: from a
     * book of every row, the rows left out that pass their filters, and nothing of the failed trades.
     */
    private List<String> rowNotes(Request request, Control control) throws EngineException {
        Map<String, Integer> bySet = new java.util.TreeMap<>();
        Map<String, List<com.ash.drishtiplatform.risk.market.calc.VarBook.LeftOut>> left = new java.util.TreeMap<>();
        Scope sc = scope.get();
        Filter[] see = sc == null || sc.keys.isEmpty() ? null : visibility(request);   // an ask that read no book (FRTB) names no rows
        for (MarketBooks.Key k : sc == null ? List.<MarketBooks.Key>of() : sc.keys) {
            MarketBooks.Built b = k.matured() ? null : books.get(k);
            if (b != null) {
                boolean own = seesAll(see) && !MarketGrants.limited(request) || !ALL.equals(k.visibility());
                if (!own && MarketGrants.limited(request)) {
                    continue;                                           // the book of every row: what it left out is no limited caller's to hear (8.6 rule 8)
                }
                if (own) {
                    bySet.merge(k.set(), b.book().failed(), Math::max); // the same rows whatever the window and the currency
                }
                if (!left.containsKey(k.set())) {
                    left.put(k.set(), own ? b.book().leftOut() : seen(see, b.book().leftOut(), control));
                }
            }
        }
        List<String> out = new ArrayList<>();
        bySet.forEach((set, n) -> out.add("FAILED_TRADES " + n + ": trades of the scenario set " + set
                + " whose pricer says they failed (STATUS failed, no vector); they are in no figure"));
        left.forEach((set, rows) -> out.add("ROWS_LEFT_OUT " + rows.size() + ": rows of the scenario set " + set + " that cannot be used; they are in no figure"
                + (rows.isEmpty() ? "" : ": " + rows.stream().limit(NAMED).map(MarketBooks::words).collect(java.util.stream.Collectors.joining(" | ")))));
        return out;
    }

    /** Those of {@code left} whose row passes the viewer's filter of its input; one without a key cannot be found and is not told. */
    private List<com.ash.drishtiplatform.risk.market.calc.VarBook.LeftOut> seen(Filter[] see, List<com.ash.drishtiplatform.risk.market.calc.VarBook.LeftOut> left,
            Control control) throws EngineException {
        if (left.isEmpty()) {
            return left;
        }
        Set<String> passes = new java.util.HashSet<>();
        MarketDay.Vectors[] inputs = {MarketDay.PV_INPUT, MarketDay.PNL_INPUT};
        for (int k = 0; k < inputs.length; k++) {
            String input = inputs[k].name();
            Set<String> keys = left.stream().filter(r -> r.input().equals(input) && r.row() != null).map(r -> r.row()).collect(java.util.stream.Collectors.toSet());
            if (keys.isEmpty()) {
                continue;
            }
            Filter f = see[k];
            MarketRows rows = MarketRows.read(day.vectors(inputs[k]), inputs[k].key(), new TreeSet<>(f.columns()), control);
            for (String key : keys) {
                int row = rows.row(key);
                if (row >= 0 && f.test(c -> rows.text(c, row))) {
                    passes.add(input + '\0' + key);
                }
            }
        }
        return left.stream().filter(r -> r.row() != null && passes.contains(r.input() + '\0' + r.row())).toList();
    }

    /** The inputs an output asked declares optional (ENGINE_SPEC 6.2.2) that the date does not have: the answer says it was given without them. */
    private Set<String> absentOptional(Request request, Control control) throws EngineException {
        Set<String> absent = new TreeSet<>();
        for (String out : request.outputs()) {
            for (String input : engine.descriptor().output(out).optional()) {
                if (day.missing(input, control) != null) {
                    absent.add(input);
                }
            }
        }
        return absent;
    }

    /** One table of a request; null when its book cannot be built (no FX for the reporting currency). */
    private Table table(Computed c, String out) throws EngineException {
        Request request = c.request;
        MarketOptions o = engine.options();
        MarketTables t = new MarketTables(engine.descriptor(), o, engine.sums());
        if (MarketScopes.OUTPUTS.contains(out)) {
            return new MarketScopes(engine.descriptor(), o, engine.sums(), this).table(c.request, c.control, out);
        }
        if (MarketScopes.nodesOver(request, out)) {                    // a basket's own tree, or every node with its matured items
            return new MarketScopes(engine.descriptor(), o, engine.sums(), this).nodes(c.request, c.control, out);
        }
        if (BOOK.contains(out)) {
            boolean lensed = out.equals("node-var-horizon") || out.equals("node-pvar") && lensed(request);   // node-pvar through a lens
            MarketBooks.Built b = lensed ? c.horizon() : c.book();
            if (b == null) {
                return null;
            }
            return switch (out) {
                case "node-var" -> t.nodeVar(b);
                case "node-components" -> t.nodeComponents(b, c.control);
                case "basket-var" -> t.basketVar(b, day, String.valueOf(request.param("currency")));
                case "headline" -> t.headline(b);
                case "node-pvar" -> lensed ? new MarketParametric(engine.descriptor(), o).nodes(b.book(), new MarketHorizon(engine.descriptor(), o)
                        .lens(request)) : new MarketParametric(engine.descriptor(), o).nodes(b);
                case "node-pvar-components" -> new MarketParametric(engine.descriptor(), o).components(b.book(), c.control);
                case "node-var-horizon" -> {
                    MarketHorizon h = new MarketHorizon(engine.descriptor(), o);
                    VarLens lens = h.lens(request);
                    yield h.nodes(b, b.scenarios().isEmpty() ? "" : setOf(request), lens);
                }
                default -> {
                    MarketWhatIf w = new MarketWhatIf(engine.descriptor(), o);
                    yield w.table(whatIf(c, w, b));
                }
            };
        }
        MarketHistory h = new MarketHistory(engine.descriptor(), o, day);
        MarketSensitivities s = new MarketSensitivities(engine.descriptor(), o, day);
        return switch (out) {
            case "backtest" -> h.backtest(backtests(c, h));
            case "backtest-days" -> h.backtestDays(backtests(c, h));
            case "official-history" -> h.officialDays(c.get("official-history", () -> h.officialHistory(request, see(request, MarketExtras.HISTORY))));
            case "official-backtest" -> h.officialBacktest(c.get("official-history", () -> h.officialHistory(request, see(request, MarketExtras.HISTORY))));
            case "official-statistics" -> h.officialStatistics(request, see(request, MarketExtras.HISTORY), see(request, MarketExtras.DESK_PNL));
            case "period-stats" -> h.periodTable(c.get("period-stats", () -> h.periodStats(request, see(request, MarketExtras.HISTORY))));
            case "regulatory-report" -> h.reportTable(c.get("regulatory-report", () -> h.reports(request, see(request, MarketExtras.HISTORY))));
            case "stress-window" -> h.windowTable(c.get("stress-window", () -> h.windows(request, see(request, MarketExtras.PNL_HISTORY))));
            case "sensitivity-sum" -> s.sumTable(c.get("sensitivity-sum", () -> s.sums(scoped(c, s), String.valueOf(request.param("by")))));
            case "sensitivity-ladder" -> s.ladderTable(c.get("sensitivity-ladder", () -> s.ladder(scoped(c, s), request)));
            case "frtb-sa" -> s.frtbTable(frtb(c, s));
            case "frtb-contributions" -> s.contributionTable(frtb(c, s), String.valueOf(request.param("attribute")));
            default -> throw new EngineException("ENG-3003", Kind.REFUSED, "market-risk has no output " + out);
        };
    }

    /**
     * The request's what-if, once per request: on its row set ({@code rows}: any scope the host resolved, summed as scope-var sums it, in
     * the reporting currency) or on its node; the answer, its explanations and its workbook part all read this one.
     */
    private MarketWhatIf.Asked whatIf(Computed c, MarketWhatIf w, MarketBooks.Built b) throws EngineException {
        return c.get("what-if", () -> {
            double[] rows = c.request.param("rows") instanceof java.util.Collection<?> rc && !rc.isEmpty()
                    ? new MarketScopes(engine.descriptor(), engine.options(), engine.sums(), this).rowsVector(c.request, c.control) : null;
            return w.ask(b, c.request, rows);
        });
    }

    /** True when a request asks a horizon or the stress set (node-pvar then fits each node's vector through that lens). */
    static boolean lensed(Request request) {
        return Boolean.TRUE.equals(request.param("stressed")) || "10d".equals(String.valueOf(request.param("horizon")))
                || nonZero(request.param("lens-confidence")) || nonZero(request.param("lens-es-confidence"));
    }

    private static boolean nonZero(Object q) {
        return q instanceof Number n ? n.doubleValue() != 0 : q != null && !String.valueOf(q).isBlank() && Double.parseDouble(String.valueOf(q)) != 0;
    }

    String setOf(Request request) {
        if (Boolean.TRUE.equals(request.param("stressed"))) {
            MarketDay.ScenarioSet s = day.stressSet();
            return s == null ? "" : s.id();
        }
        MarketDay.ScenarioSet s = day.set(String.valueOf(request.param("scenario-set")));
        return s == null ? "" : s.id();
    }

    private List<MarketHistory.Test> backtests(Computed c, MarketHistory h) throws EngineException {
        return c.get("backtest", () -> h.backtests(c.request, see(c.request, MarketExtras.HISTORY), see(c.request, MarketExtras.DESK_PNL)));
    }

    private MarketSensitivities.Scoped scoped(Computed c, MarketSensitivities s) throws EngineException {
        return c.get("scoped", () -> s.scoped(c.request, see(c.request, MarketExtras.SENSITIVITY)));
    }

    private FrtbSa.Result frtb(Computed c, MarketSensitivities s) throws EngineException {
        return c.get("frtb", () -> s.frtb(scoped(c, s), c.request));
    }

    /** One missing input per name, naming every output it stops. */
    private static List<Missing> merge(Map<String, Missing> missing) {
        Map<String, Missing> byInput = new LinkedHashMap<>();
        for (Missing m : missing.values()) {
            Missing was = byInput.get(m.input());
            if (was == null) {
                byInput.put(m.input(), m);
            } else {
                List<String> outs = new ArrayList<>(was.outputs());
                m.outputs().stream().filter(x -> !outs.contains(x)).forEach(outs::add);
                List<String> cols = new ArrayList<>(was.columns());
                m.columns().stream().filter(x -> !cols.contains(x)).forEach(cols::add);
                byInput.put(m.input(), new Missing(was.input(), was.contract(), was.snapshot(), cols, outs));
            }
        }
        return List.copyOf(byInput.values());
    }

    /** What the outputs asked need and the date does not have, by input and output: the answer names it; nothing is substituted. */
    private Map<String, Missing> missing(Request request, Control control) throws EngineException {
        Map<String, Missing> out = new LinkedHashMap<>();
        Object ccy = request.param("currency");
        boolean usd = ccy == null || ccy.toString().isBlank() || "USD".equalsIgnoreCase(ccy.toString());
        // the scope words and (in USD) the basket limits are read from the options and the limits: no book, so no vectors, are needed
        List<String> book = request.outputs().stream().filter(x -> BOOK.contains(x) || MarketScopes.OUTPUTS.contains(x))
                .filter(x -> !x.equals("scope-words") && !(x.equals("scope-limits") && usd)).toList();
        if (!book.isEmpty()) {
            for (String name : List.of(MarketDay.SCENARIO_SET, MarketDay.FX)) {
                Missing m = day.missing(name, control);
                if (m != null) {
                    out.put(name, new Missing(m.input(), m.contract(), m.snapshot(), m.columns(), book));
                }
            }
            if (day.noVectors()) {
                Missing m = day.missing(MarketDay.SCENARIO_PV, control);
                if (m == null) {
                    m = new Missing(MarketDay.SCENARIO_PV, MarketDay.CONTRACT.get(MarketDay.SCENARIO_PV), snapshot, List.of(), List.of());
                }
                out.put(MarketDay.SCENARIO_PV, new Missing(m.input(), m.contract(), m.snapshot(), m.columns(), book));
            }
            if (request.outputs().contains("basket-var") && day.missing(MarketDay.BASKET, control) != null) {
                Missing m = day.missing(MarketDay.BASKET, control);
                out.put(MarketDay.BASKET, new Missing(m.input(), m.contract(), m.snapshot(), m.columns(), List.of("basket-var")));
            }
            if (!out.containsKey(MarketDay.SCENARIO_SET)) {
                List<String> normal = book.stream().filter(x -> !x.equals("node-var-horizon") || !Boolean.TRUE.equals(request.param("stressed"))).toList();
                if (!normal.isEmpty() && day.set(String.valueOf(request.param("scenario-set"))) == null) {
                    out.put(MarketDay.SCENARIO_SET + "|normal", new Missing(MarketDay.SCENARIO_SET, MarketDay.CONTRACT.get(MarketDay.SCENARIO_SET),
                            snapshot, List.of("SCENARIO_SET_ID " + request.param("scenario-set")), normal));
                }
                List<String> stressed = book.stream().filter(x -> x.equals("node-var-horizon") || MarketScopes.LENSED.contains(x)).toList();
                if (!stressed.isEmpty() && Boolean.TRUE.equals(request.param("stressed")) && day.stressSet() == null) {
                    out.put(MarketDay.SCENARIO_SET + "|stress", new Missing(MarketDay.SCENARIO_SET, MarketDay.CONTRACT.get(MarketDay.SCENARIO_SET),
                            snapshot, List.of("SET_TYPE STRESS"), stressed));
                }
            }
        }
        for (String o : request.outputs()) {
            for (String input : NEEDS.getOrDefault(o, List.of())) {
                Missing m = day.missing(input, control);
                if (m != null) {
                    out.put(input + "|" + o, new Missing(m.input(), m.contract(), m.snapshot(), m.columns(), List.of(o)));
                }
            }
            for (String input : engine.descriptor().output(o).optional()) {   // read at the first ask; the answer says when it is absent
                day.missing(input, control);
            }
        }
        return out;
    }

    /** The visibility over the two vector inputs, each its own filter (a request without them is refused, ENG-4001, ENG-4002). */
    static Filter[] visibility(Request request) throws EngineException {
        return new Filter[] {see(request, MarketDay.SCENARIO_PV), see(request, MarketDay.PNL_VECTOR)};
    }

    /** The rows of one input the request may read (ENGINE_SPEC 8.6 rule 1: nothing is read as "all" by default). */
    static Filter see(Request request, String input) throws EngineException {
        Visibility v = request.visibility();
        if (v == null) {
            throw new EngineException("ENG-4001", Kind.NOT_PERMITTED, "the request has no visibility");
        }
        Filter f = v.rows().get(input);
        if (f == null) {
            throw new EngineException("ENG-4002", Kind.NOT_PERMITTED, "the request names no rows of " + input + " it may read");
        }
        return f;
    }

    /** The book of a request (of {@code over} when given: the stress set), built once per key. Null when the reporting currency has no FX. */
    MarketBooks.Built book(Request request, Control control, MarketDay.ScenarioSet over) throws EngineException {
        Filter[] see = visibility(request);
        com.ash.drishtiplatform.api.engine.Visibility.Grants g = MarketGrants.of(request);
        if (!g.all()) {                                                 // a limited caller's book holds their rows only (8.6 rule 8)
            MarketBooks.Built all = over == null ? allBook(request, control, "USD") : allBook(request, control, "USD", over);
            if (all == null) {
                return null;
            }
            see = MarketGrants.narrowed(see, g, all.book());
        }
        // a caller who sees every row shares the book of every row (one book, the visibility a selection: EN-63)
        String signature = see[0] == Filter.ALL && see[1] == Filter.ALL ? ALL : request.visibility().signature();
        return book(request, control, over, see, signature,
                String.valueOf(request.param("currency")).toUpperCase(java.util.Locale.ROOT));
    }

    /** The visibility signature of the one book every caller's row set selects from (EN-63: visibility a selection, never a book). */
    static final String ALL = "\u0000all";

    /**
     * The date's book of every row (no visibility applied) in {@code currency}: the ordinals a host's row set names (EN-68). A caller's
     * visibility is then a selection over it ({@link MarketScopes#visible}), as Drishti's in-tree book applies it.
     */
    MarketBooks.Built allBook(Request request, Control control, String currency) throws EngineException {
        return book(request, control, null, new Filter[] {Filter.ALL, Filter.ALL}, ALL, currency);
    }

    /** The same on {@code over} (the stress set; null: the request's set). */
    MarketBooks.Built allBook(Request request, Control control, String currency, MarketDay.ScenarioSet over) throws EngineException {
        return book(request, control, over, new Filter[] {Filter.ALL, Filter.ALL}, ALL, currency);
    }

    /** The book of every matured record of the date (USD, the request's set and window; MarketBooks.build with matured), built once. */
    MarketBooks.Built maturedBook(Request request, Control control) throws EngineException {
        return book(request, control, null, new Filter[] {Filter.ALL, Filter.ALL}, ALL, "USD", true);
    }

    MarketDay day() {
        return day;
    }

    private MarketBooks.Built book(Request request, Control control, MarketDay.ScenarioSet over, Filter[] see, String signature,
            String currency) throws EngineException {
        return book(request, control, over, see, signature, currency, false);
    }

    private MarketBooks.Built book(Request request, Control control, MarketDay.ScenarioSet over, Filter[] see, String signature,
            String currency, boolean matured) throws EngineException {
        try {
            return bookOf(request, control, over, see, signature, currency, matured);
        } catch (EngineException e) {
            // the date is checked over every row whoever asks; what the check found is named only to a viewer who sees every row
            throw seesAll(visibility(request)) && !MarketGrants.limited(request) ? e : MarketRunChecks.unnamed(e, day.date);
        }
    }

    private static boolean seesAll(Filter[] see) {
        return see[0] == Filter.ALL && see[1] == Filter.ALL;
    }

    private MarketBooks.Built bookOf(Request request, Control control, MarketDay.ScenarioSet over, Filter[] see, String signature,
            String currency, boolean matured) throws EngineException {
        String named = String.valueOf(request.param("scenario-set"));
        MarketDay.ScenarioSet set = over != null ? over : day.set(named);
        if (set == null) {
            throw new EngineException("ENG-3005", Kind.REFUSED, "the date has no such scenario set");
        }
        if (refused != null) {
            throw refused;
        }
        day.usable(set, over == null && !named.isBlank());
        int window = ((Number) request.param("window")).intValue();
        // the whole set however asked: one book. The window is the normal set's: a stress set is the stress period itself, always used whole
        window = set.stress() || window <= 0 || window >= set.dates().size() ? 0 : window;
        MarketBooks.Key key = new MarketBooks.Key(set.id(), window, currency, signature, matured);
        pin(key);
        MarketBooks.Built have = books.get(key);
        if (have != null) {
            asked.put(key, tick());
            engine.meter().cacheHit();
            return have;
        }
        engine.meter().cacheMiss();
        synchronized (books) {
            have = books.get(key);
            if (have != null) {
                return have;
            }
            if (refused != null) {                                      // found while this ask waited for the lock
                throw refused;
            }
            control.check();
            // the build's transient (the heap book's float64 rows and the builder's scratch), reserved only while a book is built on the
            // heap; a found image builds nothing. Once built the reservation is the book's held bytes (a mapped book: its skeleton)
            long need = 16L * 1024 * 1024 + 2L * 8 * (long) set.dates().size() * Math.max(0, day.vectorRows());
            // a kept book's rows are the host's scratch, never the heap: its transient is what the builder holds per row beside them
            long keptNeed = keptNeed(day.vectorRows());
            building = new Building(need, keptNeed, "market-risk book " + key, key, Math.max(0, day.vectorRows()));
            try {
                if (engine.options().keptRows() == null || matured) {
                    building.take();                                    // the heap tier and the matured book: built on the heap here
                }
                MarketBooks.Built b = MarketBooks.build(day, set, window, currency, see[0], see[1], engine.options(), engine.sums(), engine.context().clock(),
                        this::kept, ALL.equals(signature) ? "all" : signature, matured, control);
                if (b == null) {
                    return null;
                }
                if (building.mapped.contains(b.book())) {
                    mapped.add(b.book());
                }
                holds.put(key, building.keep(held(b)));
                b.book().positionCacheGrant(this::grantCache);          // its position vectors kept only in room the budget grants
                books.put(key, b);
                asked.put(key, tick());
                if (opened == null) {
                    opened = key;
                }
                return b;
            } catch (EngineException e) {
                if (MarketRunChecks.CODES.contains(e.code())) {
                    refused = e;
                }
                throw e;
            } finally {
                building.close();                                       // a failed or empty build gives its reservation back
                building = null;
            }
        }
    }

    /**
     * The host's refusal of a build (ENG-5002) in words that say what to do: the rows, the memory the build needs (16 MB + {@link #KEPT_ROW_BYTES}
     * bytes a row), what the host said it had, and the two settings (the server's heap, and the engine's ceiling when one is set).
     */
    static long keptNeed(long rows) {
        return 16L * 1024 * 1024 + KEPT_ROW_BYTES * Math.max(0, rows);
    }

    static EngineException refusalInWords(EngineException host, long rows, long needBytes) {
        return new EngineException("ENG-5002", Kind.LIMIT, String.format("the market-risk book of %,d vector rows needs about %,d MB to build "
                + "(16 MB + %,d bytes a row) and the engine's memory cannot give it: %s Give the server more heap (-Xmx; the engines' pool is a share of it, "
                + "and a build needs the room of the rows beside the books already held), or, when DRISHTI_MARKET_RISK_MEMORY_MB is set, raise it or set it "
                + "to 0 (no ceiling: the engines' pool is then the limit); or fewer rows (a shorter window, fewer positions).", rows,
                (needBytes + (1 << 20) - 1) >> 20, KEPT_ROW_BYTES, host.getMessage()), host.detail(), host);
    }

    /** The reservation of the book being built (under the books' lock): taken at its first heap build, then sized to what is held. */
    private final class Building {
        private final long need;
        private final long keptNeed;
        private final String what;
        private MemoryBudget.Reservation hold;
        /** The books this build read from a host-leased image (their rows mapped). */
        final Set<com.ash.drishtiplatform.risk.market.calc.VarBook> mapped = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

        private final MarketBooks.Key key;
        private final long rows;

        Building(long need, long keptNeed, String what, MarketBooks.Key key, long rows) {
            this.rows = rows;
            this.need = need;
            this.keptNeed = keptNeed;
            this.what = what;
            this.key = key;
        }

        /** Reserves the build's transient before a heap build (once a book: a converted book's build follows its USD book's). */
        void take() throws EngineException {
            if (hold == null) {
                hold = reserveOrEvict(need, what);
            }
        }

        /** Reserves the transient of a kept book's build (its rows are the host's scratch: the builder's per-row bookkeeping only). */
        void takeKept() throws EngineException {
            if (hold == null) {
                hold = reserveOrEvict(keptNeed, what);
            }
        }

        /** A reservation; refused: one eviction pass (idle books beyond the grace too, never the asked book nor one in use), then once more. */
        private MemoryBudget.Reservation reserveOrEvict(long bytes, String why) throws EngineException {
            try {
                return engine.context().memory().reserve(bytes, why);
            } catch (EngineException refused) {
                MemoryBudget.Reservation[] got = {null};
                boolean evicted = evictForRoom(key, () -> {
                    try {
                        got[0] = engine.context().memory().reserve(bytes, why);
                        return true;
                    } catch (EngineException e) {
                        return false;
                    }
                });
                if (!evicted) {
                    throw refusalInWords(refused, rows, bytes);
                }
                return got[0];
            }
        }

        /** The reservation of the built book, resized to {@code held} bytes (or reserved at that size when nothing was built). */
        MemoryBudget.Reservation keep(long held) throws EngineException {
            MemoryBudget.Reservation h = hold;
            hold = null;
            if (h == null) {
                return reserveOrEvict(held, what + " (held)");     // a found image: the held bytes may need an idle book out too
            }
            try {
                h.resize(held);
            } catch (EngineException | RuntimeException e) {
                h.close();
                throw e;
            }
            return h;
        }

        void close() {
            if (hold != null) {
                hold.close();
                hold = null;
            }
        }
    }

    /**
     * A book in the host's kept image (ENGINE_SPEC 18 rule 8): found (a restart, an eviction, a second session of the same inputs: mapped,
     * nothing read), else built on the heap once, written through the host's writer and read back from the image; the heap book is then
     * released, so the session's heap holds the book's skeleton only.
     */
    private com.ash.drishtiplatform.risk.market.calc.VarBook kept(String name, MarketBooks.BookBuild build) throws EngineException {
        com.ash.drishtiplatform.api.engine.Kept kept = engine.context().kept();
        long t0 = engine.context().clock().millis();
        java.util.Optional<com.ash.drishtiplatform.api.engine.Image> found = kept.find(this, name);
        com.ash.drishtiplatform.api.engine.Image image;
        try {
            image = found.isPresent() ? found.get() : kept.build(this, name, w -> {
                building.takeKept();
                com.ash.drishtiplatform.risk.market.calc.VarBook h = build.build(MarketImage.rows(w));
                try {
                    com.ash.drishtiplatform.risk.market.calc.VarHotFile.write(MarketImage.sink(w), h, engine.options().keptRows(), null, engine.context().clock());
                } catch (IOException e) {
                    if (e.getCause() instanceof EngineException refused) {
                        throw refused;                                  // the host's refusal (its disk bound), in its own words
                    }
                    throw MarketImage.failed(name, e);
                } finally {
                    h.close();
                }
            });
        } catch (RuntimeException e) {
            EngineException refused = MarketImage.Refused.in(e);
            if (refused == null) {
                throw e;
            }
            throw refused;                                              // a row the host's scratch refused: ENG-5003, not a fault
        }
        try {
            com.ash.drishtiplatform.risk.market.calc.VarBook book = com.ash.drishtiplatform.risk.market.calc.VarHotFile.open(MarketImage.parts(image),
                    engine.context().clock().millis() - t0);
            if (image.lease() != com.ash.drishtiplatform.api.engine.Lease.FOREVER) {
                building.mapped.add(book);                              // the host's kept file: its rows are mapped, not on the heap
            }
            return book;
        } catch (IOException e) {
            throw MarketImage.failed(name, e);
        }
    }

    @Override
    public Explanation explain(Request request, Cell cell, Control control) throws EngineException {
        engine.running();
        MarketGrants.admit(request, cell.output());
        enter();
        try {
            return explainRead(request, cell, control);
        } finally {
            leave();
        }
    }

    private Explanation explainRead(Request request, Cell cell, Control control) throws EngineException {
        Computed c = new Computed(request, control);
        if (!missing(request, control).values().stream().filter(m -> m.outputs().contains(cell.output())).toList().isEmpty()) {
            throw new EngineException("ENG-3005", Kind.REFUSED, "the cell is not in this request's answer: an input it needs is missing");
        }
        MarketOptions o = engine.options();
        MarketExplain historical = new MarketExplain(o, engine.sums());
        String out = cell.output();
        if (MarketAnswered.handles(request, out)) {
            Answer a = ask(request, control);
            if (a.table(out) == null) {
                throw new EngineException("ENG-3005", Kind.REFUSED, "the cell is not in this request's answer");
            }
            return answered(request, control, out, a.table(out)).explain(cell);
        }
        if (BOOK.contains(out)) {
            MarketBooks.Built b = out.equals("node-var-horizon") ? c.horizon() : c.book();
            if (b == null) {
                throw new EngineException("ENG-3005", Kind.REFUSED, "the cell is not in this request's answer: the reporting currency has no FX");
            }
            return switch (out) {
                case "node-pvar", "node-pvar-components" -> new MarketParametric(engine.descriptor(), o).explain(b, cell, historical);
                case "node-var-horizon" -> {
                    MarketHorizon h = new MarketHorizon(engine.descriptor(), o);
                    yield h.explain(b, cell, h.lens(request), historical);
                }
                case "what-if" -> {
                    MarketWhatIf w = new MarketWhatIf(engine.descriptor(), o);
                    yield w.explain(whatIf(c, w, b), b, cell);
                }
                default -> historical.explain(b, day, cell);
            };
        }
        MarketHistory h = new MarketHistory(engine.descriptor(), o, day);
        MarketSensitivities s = new MarketSensitivities(engine.descriptor(), o, day);
        return switch (out) {
            case "backtest" -> h.explainBacktest(backtests(c, h), cell);
            case "period-stats" -> h.explainStats(h.periodStats(request, see(request, MarketExtras.HISTORY)), cell);
            case "regulatory-report" -> h.explainReport(h.reports(request, see(request, MarketExtras.HISTORY)), cell);
            case "stress-window" -> h.explainWindow(h.windows(request, see(request, MarketExtras.PNL_HISTORY)), cell);
            case "sensitivity-sum" -> s.explainSum(s.sums(scoped(c, s), String.valueOf(request.param("by"))), cell, "ROW_KEY", "COLUMN_KEY");
            case "sensitivity-ladder" -> s.explainSum(s.ladder(scoped(c, s), request), cell, "QUALIFIER", "BUCKET");
            case "frtb-sa", "frtb-contributions" -> s.explainFrtb(frtb(c, s), cell,
                    request.params().containsKey("attribute") ? String.valueOf(request.param("attribute")) : "DESK");
            default -> throw new EngineException("ENG-3005", Kind.REFUSED, out + " has no measure cells to explain");
        };
    }

    /**
     * The explain contract of an output read from its answer ({@link MarketAnswered}): each row's measured vector, the scope's (its PNL
     * list, or scope-var's for the replay and the parametric fit), a node's of a basket's own tree, with matured items or through a lens.
     */
    private MarketAnswered answered(Request request, Control control, String out, Table t) throws EngineException {
        MarketOptions o = engine.options();
        VarCalc base = o.calc();
        VarCalc lensCalc = lensed(request) ? new MarketHorizon(engine.descriptor(), o).lens(request).calc(base) : base;
        List<String> key = engine.descriptor().output(out).key();
        MarketAnswered.Vectors vs = null;
        switch (out) {
            case "scope-var", "scope-path" -> vs = r -> t.isNull("PNL", r) ? null : new MarketAnswered.Vector(t.lists("PNL")[r], lensCalc);
            case "scope-backtest", "scope-pvar" -> {
                MarketAnswered.Vector[] held = {null};
                vs = r -> {
                    if (held[0] == null) {
                        Table sv = new MarketScopes(engine.descriptor(), o, engine.sums(), this).table(request, control, "scope-var");
                        held[0] = sv == null || sv.rows() == 0 ? new MarketAnswered.Vector(new double[0], lensCalc)
                                : new MarketAnswered.Vector(sv.lists("PNL")[0], lensCalc);
                    }
                    return held[0].v().length == 0 ? null : held[0];
                };
            }
            case "node-var", "node-var-horizon", "node-pvar" -> {
                java.util.Map<String, double[]> byNode = new java.util.HashMap<>();
                new MarketScopes(engine.descriptor(), o, engine.sums(), this).nodes(request, control, out, byNode);
                VarCalc calc = out.equals("node-var") ? base : lensCalc;
                vs = r -> {
                    double[] v = byNode.get(t.texts("NODE_ID")[r]);
                    return v == null ? null : new MarketAnswered.Vector(v, calc);
                };
            }
            default -> {
            }
        }
        return new MarketAnswered(out, t, key, vs);
    }

    @Override
    public void workbook(Request request, OutputStream out, Control control) throws EngineException, IOException {
        engine.running();
        for (String o : request.outputs()) {
            MarketGrants.admit(request, o);
        }
        enter();
        try {
            workbookRead(request, out, control);
        } finally {
            leave();
        }
    }

    private void workbookRead(Request request, OutputStream out, Control control) throws EngineException, IOException {
        Answer a = ask(request, control);
        Computed c = new Computed(request, control);
        MarketOptions o = engine.options();
        List<AnswerBook.Part> parts = new ArrayList<>();
        boolean varDone = false;
        for (String name : request.outputs()) {
            if (a.table(name) == null) {
                continue;
            }
            if (MarketAnswered.handles(request, name)) {                 // read from the answer: scopes, a basket's own tree, matured, stored
                parts.add(answered(request, control, name, a.table(name)));
                continue;
            }
            switch (name) {
                case "node-var", "node-components", "basket-var", "headline" -> {
                    if (!varDone) {
                        varDone = true;
                        parts.add(new MarketWorkbook(c.book(), o, request.outputs().contains("headline")));
                    }
                }
                case "node-pvar" -> parts.add(new MarketParametric(engine.descriptor(), o).part(c.book(),
                        request.outputs().contains("node-pvar-components")));
                case "node-pvar-components" -> {
                    if (!request.outputs().contains("node-pvar")) {
                        parts.add(new MarketParametric(engine.descriptor(), o).part(c.book(), true));
                    }
                }
                case "node-var-horizon" -> {
                    MarketHorizon h = new MarketHorizon(engine.descriptor(), o);
                    parts.add(h.part(c.horizon(), h.lens(request)));
                }
                case "what-if" -> {
                    MarketWhatIf w = new MarketWhatIf(engine.descriptor(), o);
                    parts.add(w.part(whatIf(c, w, c.book()), c.book()));
                }
                case "backtest", "backtest-days" -> {
                    if (name.equals("backtest") || !request.outputs().contains("backtest")) {
                        MarketHistory h = new MarketHistory(engine.descriptor(), o, day);
                        parts.add(h.backtestPart(backtests(c, h)));
                    }
                }
                case "period-stats" -> {
                    MarketHistory h = new MarketHistory(engine.descriptor(), o, day);
                    parts.add(h.statsPart(h.periodStats(request, see(request, MarketExtras.HISTORY))));
                }
                case "regulatory-report" -> {
                    MarketHistory h = new MarketHistory(engine.descriptor(), o, day);
                    parts.add(h.reportPart(h.reports(request, see(request, MarketExtras.HISTORY))));
                }
                case "stress-window" -> {
                    MarketHistory h = new MarketHistory(engine.descriptor(), o, day);
                    parts.add(h.windowPart(h.windows(request, see(request, MarketExtras.PNL_HISTORY))));
                }
                case "sensitivity-sum" -> {
                    MarketSensitivities s = new MarketSensitivities(engine.descriptor(), o, day);
                    parts.add(s.sumPart(s.sums(scoped(c, s), String.valueOf(request.param("by"))), name));
                }
                case "sensitivity-ladder" -> {
                    MarketSensitivities s = new MarketSensitivities(engine.descriptor(), o, day);
                    parts.add(s.sumPart(s.ladder(scoped(c, s), request), name));
                }
                case "frtb-sa", "frtb-contributions" -> {
                    if (name.equals("frtb-sa") || !request.outputs().contains("frtb-sa")) {
                        MarketSensitivities s = new MarketSensitivities(engine.descriptor(), o, day);
                        parts.add(s.frtbPart(frtb(c, s), request.outputs().contains("frtb-contributions") ? String.valueOf(request.param("attribute")) : null));
                    }
                }
                default -> {
                }
            }
        }
        AnswerBook.write(out, parts, String.join("; ", a.missing().stream().map(Missing::words).toList()));
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        books.values().forEach(b -> b.book().close());
        books.clear();
        asked.clear();
        holds.values().forEach(MemoryBudget.Reservation::close);
        holds.clear();
        synchronized (cacheHolds) {
            cacheHolds.forEach(MemoryBudget.Reservation::close);
            cacheHolds.clear();
            cacheSteps.clear();
        }
        mapped.clear();
        engine.meter().sessionClosed();
    }

    /** The books built so far (a test reads their held bytes against the host's ledger). */
    java.util.Collection<MarketBooks.Built> built() {
        return List.copyOf(books.values());
    }

    EngineMeter meter() {
        return engine.meter();
    }

    // ---- declared functions (specification 19.7): the scope's scenario P&L vector, summed in the host's order -------------------------------

    /** The scope's scenario P&L vector: one value per scenario, the rows' vectors added in the host's order ({@code VarMath.addInto}). */
    @com.ash.drishtiplatform.api.engine.EngineFunction(name = "scenario-pnl", version = "1.0", mergeable = true,
            description = "The scope's scenario P&L vector, summed in the host's order (VarMath.addInto)")
    public double[] scenarioPnl(com.ash.drishtiplatform.api.engine.DoubleVectors pnl, com.ash.drishtiplatform.api.engine.RowSet rows) throws EngineException {
        double[] acc = new double[pnl.width()];
        pnl.addInto(acc, rows);
        return acc;
    }

    /** The merge of {@link #scenarioPnl}: the elementwise sum of the partial vectors, in list order. */
    @com.ash.drishtiplatform.api.engine.EngineFunction.Merge(name = "scenario-pnl", version = "1.0")
    public double[] mergeScenarioPnl(List<double[]> partials) {
        double[] out = new double[partials.isEmpty() ? 0 : partials.get(0).length];
        for (double[] p : partials) {
            com.ash.drishtiplatform.quant.var.VarMath.addInto(out, p);
        }
        return out;
    }

    /** The value at risk of the scope's scenario P&L vector at {@code confidence}, by the session's own rule (VarMath.var). */
    @com.ash.drishtiplatform.api.engine.EngineFunction(name = "var", version = "1.0",
            description = "The VaR of the scope's scenario P&L vector, summed in the host's order (VarMath.var)")
    public double var(com.ash.drishtiplatform.api.engine.DoubleVectors pnl, com.ash.drishtiplatform.api.engine.RowSet rows, double confidence)
            throws EngineException {
        com.ash.drishtiplatform.quant.var.VarCalc calc = engine.options().calc();
        return com.ash.drishtiplatform.quant.var.VarMath.var(scenarioPnl(pnl, rows), confidence, calc.rule(), calc.decay());
    }

    /** The expected shortfall of the scope's scenario P&L vector at {@code confidence} (VarMath.es). */
    @com.ash.drishtiplatform.api.engine.EngineFunction(name = "es", version = "1.0",
            description = "The ES of the scope's scenario P&L vector, summed in the host's order (VarMath.es)")
    public double es(com.ash.drishtiplatform.api.engine.DoubleVectors pnl, com.ash.drishtiplatform.api.engine.RowSet rows, double confidence)
            throws EngineException {
        return com.ash.drishtiplatform.quant.var.VarMath.es(scenarioPnl(pnl, rows), confidence);
    }
}
