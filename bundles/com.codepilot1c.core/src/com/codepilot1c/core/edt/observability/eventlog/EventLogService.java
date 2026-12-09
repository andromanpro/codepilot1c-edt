package com.codepilot1c.core.edt.observability.eventlog;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PushbackReader;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.codepilot1c.core.filesystem.SecureDirectoryMutation;

/**
 * Reads the classic text event log ({@code 1Cv8Log/1Cv8.lgf} + daily
 * {@code *.lgp} partitions) of a file infobase and answers filtered,
 * newest-first queries with bounded scanning.
 *
 * <p>The SQLite variant ({@code 1Cv8Log/1Cv8.lgd}) is intentionally out of
 * scope: this service reports it distinctly so the caller can suggest
 * switching the infobase to the text format.</p>
 */
public final class EventLogService {

    /** Hard cap on parsed records per query — CPU guard for huge logs. */
    public static final int DEFAULT_SCAN_CAP = 500_000;
    public static final int MAX_OFFSET = 10_000;
    private static final long BYTE_BUDGET = 32L * 1024 * 1024;
    private static final int MAX_PARTITIONS = 512;

    private static final Pattern PARTITION_NAME = Pattern.compile("(\\d{14})\\.lgp"); //$NON-NLS-1$

    /** Query filter; {@code null}/empty members mean "no restriction". */
    public static final class Query {
        public long sinceRaw; // yyyyMMddHHmmss literal, 0 = open
        public long untilRaw; // 0 = open
        public Set<String> severities; // decoded names: Error, Warning, ...
        public String eventContains;
        public String userContains;
        public String metadataContains;
        public String textContains;
        public int limit = 50;
        public int offset;
    }

    public static final class Result {
        public final List<EventLogRecord> records = new ArrayList<>();
        public long matched;
        public long scanned;
        public long skippedUndecodable;
        public long latestDecodedRaw;
        public String latestDecodedTimestamp;
        public int partitionsScanned;
        public boolean hasMore;
        public boolean scanCapHit;
        public boolean partialTail;
    }

    private final int scanCap;

    public EventLogService() {
        this(DEFAULT_SCAN_CAP);
    }

    public EventLogService(int scanCap) {
        this.scanCap = scanCap;
    }

    public Result query(Path database, Query q) throws IOException {
        return queryDirectory(database, database.resolve("1Cv8Log"), q);
    }

    public Result queryDirectory(Path root, Path logDir, Query q) throws IOException {
        if (q.limit < 1 || q.limit > 500 || q.offset < 0 || q.offset > MAX_OFFSET) {
            throw new IllegalArgumentException("Event log page is outside the supported bounds");
        }
        Result result = new Result();
        Budget budget = new Budget();
        try (var directory = SecureDirectoryMutation.open(
                SecureDirectoryMutation.bindRoot(root), logDir, null)) {
            if (directory.exists("1Cv8.lgd")) {
                throw new UnsupportedOperationException("SQLITE_LOG_FORMAT: classic .lgf/.lgp logs required");
            }
            LgfCatalog refs;
            try (var file = open(directory, "1Cv8.lgf"); var reader = snapshotReader(file, file.size(), budget)) {
                refs = LgfCatalog.load(reader);
            } catch (LgValue.TruncatedRecordException e) {
                throw new IOException("Event log catalog is being written; retry after the current write", e);
            }
            List<Path> partitions = partitionsNewestFirst(logDir, q);
            directory.validateCurrent();
            int required = q.offset + q.limit + 1;
            List<EventLogRecord> collected = new ArrayList<>();
            for (Path partition : partitions) {
                if (collected.size() >= required) {
                    break;
                }
                if (result.scanned >= scanCap || result.partitionsScanned >= MAX_PARTITIONS) {
                    result.scanCapHit = true;
                    break;
                }
                result.partitionsScanned++;
                ArrayDeque<EventLogRecord> matches = new ArrayDeque<>();
                try (var file = open(directory, partition.getFileName().toString())) {
                    if (!scanPartition(file, refs, q, result, matches, required - collected.size(), budget)) {
                        result.scanCapHit = true;
                        break;
                    }
                } catch (BudgetExceededException e) {
                    result.scanCapHit = true;
                    break;
                }
                collected.addAll(matches);
            }
            directory.validateCurrent();
            int from = Math.min(q.offset, collected.size());
            int to = Math.min(from + q.limit, collected.size());
            result.records.addAll(collected.subList(from, to));
            result.hasMore = to < collected.size();
            return result;
        }
    }

    private static FileChannel open(SecureDirectoryMutation directory, String name) throws IOException {
        return directory.openFileChannel(name, Set.of(StandardOpenOption.READ), "event-log-read");
    }

    private static PushbackReader snapshotReader(FileChannel channel, long size, Budget budget) throws IOException {
        var stream = new InputStream() {
            private long remaining = size - channel.position();
            private final InputStream delegate = Channels.newInputStream(channel);

            @Override
            public int read() throws IOException {
                byte[] one = new byte[1];
                return read(one, 0, 1) < 0 ? -1 : Byte.toUnsignedInt(one[0]);
            }

            @Override
            public int read(byte[] bytes, int offset, int length) throws IOException {
                if (length == 0) {
                    return 0;
                }
                if (remaining == 0) {
                    return -1;
                }
                int count = delegate.read(bytes, offset, budget.allow(Math.min(length, remaining)));
                if (count < 0) {
                    throw new IOException("Event log changed during reading");
                }
                budget.remaining -= count;
                remaining -= count;
                return count;
            }
        };
        return new PushbackReader(new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8)), 1);
    }

    private static final class Budget {
        private long remaining = BYTE_BUDGET;

        private int allow(long desired) throws BudgetExceededException {
            if (remaining <= 0) {
                throw new BudgetExceededException();
            }
            return (int) Math.min(desired, remaining);
        }
    }

    private static final class BudgetExceededException extends IOException {
        private static final long serialVersionUID = 1L;

        BudgetExceededException() {
            super("Event log read budget exhausted; narrow the time range");
        }
    }

    /**
     * Byte offset of the first record whose stamp is at or after {@code sinceRaw}.
     *
     * <p>Why this exists: partitions are visited newest first, but INSIDE a
     * partition the parse used to start at byte zero. A single busy day easily
     * exceeds {@link #DEFAULT_SCAN_CAP}, so the budget was spent on records far
     * older than the requested window and the scan never reached the tail — the
     * query answered "nothing found" for a window that was full of records.
     * Observed 2026-08-18 on a 76 MB daily partition: a {@code since} one hour
     * back returned empty while the log kept growing.</p>
     *
     * <p>Records are append-ordered and every top-level record starts a line
     * with <code>{yyyyMMddHHmmss,</code>, so a plain binary search over byte
     * offsets finds the window start without parsing the prefix at all.</p>
     *
     * @return offset to start parsing at; file size when nothing is in window.
     */
    private static long windowStartOffset(FileChannel channel, long size, long sinceRaw, Budget budget) throws IOException {
        if (sinceRaw <= 0 || size == 0) {
            return 0L;
        }
        {
            // Границы двигаются по mid, а НЕ по найденному смещению записи:
            // найденное смещение >= mid и может совпасть с hi, тогда интервал
            // перестаёт сужаться и поиск зацикливается (поймано при первом
            // прогоне правки — запрос уходил в таймаут вместо ответа).
            long lo = 0L;
            long hi = size;
            while (lo < hi) {
                long mid = lo + (hi - lo) / 2;
                long[] found = recordAtOrAfter(channel, mid, size, budget);
                if (found == null || found[1] >= sinceRaw) {
                    hi = mid;
                } else {
                    lo = mid + 1;
                }
            }
            long[] window = recordAtOrAfter(channel, lo, size, budget);
            // Начать чуть раньше окна безопасно: лишние записи отсечёт matches().
            return window == null ? size : window[0];
        }
    }

    /**
     * First top-level record start at or after {@code from}.
     *
     * @return {@code [offset, stamp]} or {@code null} when none is left.
     */
    private static long[] recordAtOrAfter(SeekableByteChannel channel, long from, long size, Budget budget)
            throws IOException {
        final int window = 64 * 1024;
        long position = from;
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(window);
        StringBuilder carry = new StringBuilder();
        long carryOffset = from;
        while (position < size) {
            channel.position(position);
            buffer.clear();
            buffer.limit(budget.allow(Math.min(window, size - position)));
            int read = channel.read(buffer);
            if (read <= 0) {
                return null;
            }
            budget.remaining -= read;
            String chunk = new String(buffer.array(), 0, read, StandardCharsets.ISO_8859_1);
            carry.append(chunk);
            if (carry.length() > 2 * window) {
                throw new BudgetExceededException();
            }
            int lineStart = 0;
            while (true) {
                int newline = carry.indexOf("\n", lineStart); //$NON-NLS-1$
                if (newline < 0) {
                    break;
                }
                int candidate = newline + 1;
                // Заголовок записи - 16 символов; если они ещё не дочитаны, кандидата
                // НЕ отбрасываем, а оставляем в carry до следующего блока: иначе
                // граница записи, попавшая на стык чтений, теряется молча.
                if (candidate + 16 > carry.length()) {
                    break;
                }
                Long stamp = stampAt(carry, candidate);
                if (stamp != null) {
                    return new long[] { carryOffset + candidate, stamp };
                }
                lineStart = candidate;
            }
            carry.delete(0, lineStart);
            carryOffset += lineStart;
            position += read;
        }
        return null;
    }

    /** Stamp of a record header line {@code {yyyyMMddHHmmss,} at {@code index}, or null. */
    private static Long stampAt(CharSequence text, int index) {
        if (index + 16 > text.length()) {
            return null;
        }
        if (text.charAt(index) != '{' || text.charAt(index + 15) != ',') {
            return null;
        }
        long stamp = 0;
        for (int i = index + 1; i < index + 15; i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
            stamp = stamp * 10 + (c - '0');
        }
        return stamp;
    }

    /** @return whether the partition was read far enough for a consistent newest-first page. */
    private boolean scanPartition(FileChannel channel, LgfCatalog refs, Query q, Result result,
            ArrayDeque<EventLogRecord> sink, int capacity, Budget budget) throws IOException {
        long size = channel.size();
        long start = windowStartOffset(channel, size, q.sinceRaw, budget);
        if (start >= size && q.sinceRaw > 0) {
            return true;
        }
        channel.position(start);
        try (PushbackReader reader = snapshotReader(channel, size, budget)) {
            while (result.scanned < scanCap) {
                LgValue record;
                try {
                    record = LgValue.readRecord(reader);
                } catch (LgValue.TruncatedRecordException e) {
                    result.partialTail = true;
                    return true;
                }
                if (record == null) {
                    return true;
                }
                result.scanned++;
                EventLogRecord event = EventLogRecord.decode(record, refs);
                if (event == null) {
                    result.skippedUndecodable++;
                    continue;
                }
                if (event.dateRaw > result.latestDecodedRaw) {
                    result.latestDecodedRaw = event.dateRaw;
                    result.latestDecodedTimestamp = event.dateIso;
                }
                if (!matches(event, q)) {
                    continue;
                }
                result.matched++;
                if (sink.size() == capacity) {
                    sink.removeLast();
                }
                sink.addFirst(event);
            }
            return false;
        }
    }

    private static boolean matches(EventLogRecord ev, Query q) {
        if (q.sinceRaw > 0 && ev.dateRaw < q.sinceRaw) {
            return false;
        }
        if (q.untilRaw > 0 && ev.dateRaw > q.untilRaw) {
            return false;
        }
        if (q.severities != null && !q.severities.isEmpty()
                && (ev.severity == null || !q.severities.contains(ev.severity))) {
            return false;
        }
        if (!containsIgnoreCase(ev.event, q.eventContains)) {
            return false;
        }
        if (!containsIgnoreCase(ev.user, q.userContains)) {
            return false;
        }
        if (!containsIgnoreCase(ev.metadata, q.metadataContains)) {
            return false;
        }
        if (q.textContains != null && !q.textContains.isEmpty()) {
            return containsIgnoreCase(ev.comment, q.textContains)
                    || containsIgnoreCase(ev.dataPresentation, q.textContains)
                    || containsIgnoreCase(ev.dataValue, q.textContains);
        }
        return true;
    }

    private static boolean containsIgnoreCase(String haystack, String needle) {
        if (needle == null || needle.isEmpty()) {
            return true;
        }
        return haystack != null
                && haystack.toLowerCase(Locale.ROOT).contains(needle.toLowerCase(Locale.ROOT));
    }

    /**
     * Partitions carry their day in the file name ({@code yyyyMMdd000000.lgp});
     * a partition is skipped when its whole day lies outside the query window.
     */
    private List<Path> partitionsNewestFirst(Path logDir, Query q) throws IOException {
        List<Path> out = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(logDir, "*.lgp")) { //$NON-NLS-1$
            for (Path p : stream) {
                Matcher m = PARTITION_NAME.matcher(p.getFileName().toString());
                if (!m.matches()) {
                    continue;
                }
                long partitionStart = Long.parseLong(m.group(1));
                // Имя партиции даёт только НИЖНЮЮ границу — дату, с которой файл начат.
                // Верхней границы в имени нет: платформа заводит новый .lgp не каждый день,
                // а по своему порогу, поэтому 20260817000000.lgp спокойно содержит записи
                // за 18 и 19 августа. Прежний код считал имя однодневным интервалом
                // (dayStart + 235959) и отбрасывал такую партицию для окна «последние 90 минут
                // 19.08» — запрос возвращал partitions_scanned: 0 при живом растущем журнале
                // (verified 2026-08-19 на wms_test: 7.5 МБ, 5426 записей за 19.08, из них
                // 45 ошибок — и пустой ответ инструмента).
                //
                // Отсекать снизу по имени нельзя. Точную отсечку «вся партиция старше окна»
                // делает scanPartition через windowStartOffset — двоичный поиск по содержимому,
                // то есть по фактическим меткам записей.
                if (q.untilRaw > 0 && partitionStart > q.untilRaw) {
                    continue;
                }
                out.add(p);
            }
        }
        out.sort((a, b) -> b.getFileName().toString().compareTo(a.getFileName().toString()));
        return out;
    }
}
