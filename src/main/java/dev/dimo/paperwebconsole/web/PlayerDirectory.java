package dev.dimo.paperwebconsole.web;

import dev.dimo.paperwebconsole.player.PaperPlayerRecords;
import dev.dimo.paperwebconsole.player.PlayerHistoryStore;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;

final class PlayerDirectory {
    private static final int PAGE_SIZE = 25;
    private static final Comparator<Entry> DIRECTORY_ORDER = Comparator
        .comparing(Entry::online).reversed()
        .thenComparing(Entry::lastSeen, Comparator.nullsLast(Comparator.comparingLong(Activity::at).reversed()))
        .thenComparing(Entry::name, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER))
        .thenComparing(Entry::uuid);

    private PlayerDirectory() {
    }

    static Page<Entry> search(Stream<Entry> entries, Query query) {
        List<Entry> matches = entries.filter(query::includes).sorted(DIRECTORY_ORDER).toList();
        return page(matches, query.page());
    }

    static <T> Page<T> page(List<T> items, int requestedPage) {
        int pageCount = Math.max(1, Math.ceilDiv(items.size(), PAGE_SIZE));
        int page = Math.min(requestedPage, pageCount);
        int start = (page - 1) * PAGE_SIZE;
        return new Page<>(page, pageCount, items.size(), List.copyOf(items.subList(start, start + Math.min(PAGE_SIZE, items.size() - start))));
    }

    static Activity lastJoin(PlayerHistoryStore.Summary tracked, PaperPlayerRecords.Metadata paper, Long archivedLoginAt) {
        Activity join = tracked == null || tracked.lastJoinedAt() == null ? null
            : new Activity(tracked.lastJoinedAt(), Source.TRACKED_JOIN);
        if (paper != null && paper.lastLoginAt() != null && (join == null || paper.lastLoginAt() > join.at())) {
            join = new Activity(paper.lastLoginAt(), Source.PAPER_LOGIN);
        }
        if (archivedLoginAt != null && (join == null || archivedLoginAt > join.at())) {
            join = new Activity(archivedLoginAt, Source.ARCHIVED_LOGIN);
        }
        return join;
    }

    static Activity lastSeen(PlayerHistoryStore.Summary tracked, PaperPlayerRecords.Metadata paper) {
        Activity saved = savedActivity(paper);
        if (tracked == null) {
            return saved;
        }
        var session = tracked.latest();
        long observedAt = session.endedAt() == null ? session.at() : session.endedAt();
        if (paper != null && paper.lastLoginAt() != null && paper.lastLoginAt() > observedAt) {
            return saved;
        }
        if (session.end() == PlayerHistoryStore.End.INTERRUPTED && saved != null
            && saved.source() == Source.PAPER_SAVE && saved.at() > observedAt) {
            return saved;
        }
        return new Activity(observedAt, switch (session.end()) {
            case QUIT -> Source.TRACKED_QUIT;
            case SERVER_STOP -> Source.SERVER_STOP;
            case TRACKING_STOPPED -> Source.TRACKING_STOPPED;
            default -> Source.TRACKED_OBSERVATION;
        });
    }

    private static Activity savedActivity(PaperPlayerRecords.Metadata paper) {
        if (paper == null) {
            return null;
        }
        if (paper.savedAt() != null && (paper.lastLoginAt() == null || paper.savedAt() >= paper.lastLoginAt())) {
            return new Activity(paper.savedAt(), Source.PAPER_SAVE);
        }
        if (paper.lastLoginAt() != null) {
            return new Activity(paper.lastLoginAt(), Source.PAPER_LOGIN);
        }
        return paper.fileModifiedAt() == null ? null : new Activity(paper.fileModifiedAt(), Source.FILE_METADATA);
    }

    enum Filter {
        PLAYED, ONLINE, OFFLINE, WHITELIST, BANNED
    }

    enum Source {
        TRACKED_JOIN, TRACKED_OBSERVATION, TRACKED_QUIT, SERVER_STOP, TRACKING_STOPPED, PAPER_LOGIN, PAPER_SAVE, FILE_METADATA, ARCHIVED_LOGIN
    }

    record Query(int page, String search, Filter filter) {
        static Query parse(String page, String search, String filter) {
            if (search != null && (search.length() > 64 || search.codePoints().anyMatch(Character::isISOControl))) {
                throw new IllegalArgumentException("Search must be 64 characters or fewer.");
            }
            Filter selection = switch (filter == null ? "played" : filter) {
                case "played" -> Filter.PLAYED;
                case "online" -> Filter.ONLINE;
                case "offline" -> Filter.OFFLINE;
                case "whitelist" -> Filter.WHITELIST;
                case "banned" -> Filter.BANNED;
                default -> throw new IllegalArgumentException("Unknown player filter.");
            };
            return new Query(PlayerAction.pageNumber(page), search == null ? "" : search.strip().toLowerCase(Locale.ROOT), selection);
        }

        private boolean includes(Entry entry) {
            boolean inFilter = switch (filter) {
                case PLAYED -> entry.played();
                case ONLINE -> entry.online();
                case OFFLINE -> entry.played() && !entry.online();
                case WHITELIST -> entry.whitelisted();
                case BANNED -> entry.banned();
            };
            if (!inFilter || search.isEmpty()) {
                return inFilter;
            }
            if (entry.name() != null && entry.name().toLowerCase(Locale.ROOT).contains(search)) {
                return true;
            }
            if (search.length() < 8) {
                return false;
            }
            String uuid = entry.uuid().toString();
            return uuid.startsWith(search) || uuid.replace("-", "").equals(search);
        }
    }

    record Page<T>(int page, int pageCount, int total, List<T> items) {
    }

    record Activity(long at, Source source) {
    }

    record Entry(UUID uuid, String name, boolean online, boolean played, boolean whitelisted, boolean banned,
                 Activity lastSeen, Activity lastJoin, Long lastDisconnectedAt) {
    }
}
