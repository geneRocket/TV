package com.fongmi.android.tv.repository;

import com.fongmi.android.tv.bean.History;
import com.fongmi.android.tv.db.dao.HistoryDao;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Only keys and normalized names for the active scope. Owned by HistoryStorage's write lock. */
final class HistoryTitleIndex {
    private final HistoryAggregator titles;
    private final Map<String, Set<String>> keys = new HashMap<>();
    private final Map<String, String> names = new HashMap<>();
    private final Map<String, Long> times = new HashMap<>();
    private final TreeSet<String> recent = new TreeSet<>((left, right) -> {
        int order = Long.compare(times.get(right), times.get(left));
        return order == 0 ? left.compareTo(right) : order;
    });
    private final Set<Integer> scope = new HashSet<>();

    HistoryTitleIndex(HistoryAggregator titles) { this.titles = titles; }

    void clear() {
        keys.clear();
        names.clear();
        recent.clear();
        times.clear();
        scope.clear();
    }

    void remove(String key) {
        if (times.containsKey(key)) recent.remove(key);
        times.remove(key);
        String previous = names.remove(key);
        if (previous == null) return;
        Set<String> group = keys.get(previous);
        group.remove(key);
        if (group.isEmpty()) keys.remove(previous);
    }

    void saved(History item) {
        if (scope.contains(item.getCid())) put(item.getKey(), item.getVodName(), item.getCreateTime());
        else remove(item.getKey());
    }

    private void put(String key, String title, long time) {
        remove(key);
        times.put(key, time);
        recent.add(key);
        String name = titles.normalizedName(title);
        if (name == null || name.isEmpty()) return;
        names.put(key, name);
        keys.computeIfAbsent(name, ignored -> new HashSet<>()).add(key);
    }

    private void ensure(HistoryDao dao, List<Integer> cids) {
        if (!scope.equals(new HashSet<>(cids))) {
            clear();
            for (HistoryDao.Title row : dao.titles(cids)) put(row.key, row.vodName, row.createTime);
            scope.addAll(cids);
        }
    }

    List<History> find(HistoryDao dao, List<Integer> cids, String name) {
        ensure(dao, cids);
        return keys.containsKey(name) ? read(dao, new ArrayList<>(keys.get(name))) : new ArrayList<>();
    }

    List<History> recent(HistoryDao dao, List<Integer> cids, int limit) {
        ensure(dao, cids);
        List<String> matches = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int count = 0;
        for (String key : recent) {
            String name = names.get(key);
            if (name == null) matches.add(key);
            else if (seen.add(name)) matches.addAll(keys.get(name)); // Include older poster alternatives.
            else continue;
            if (++count == limit) break;
        }
        return read(dao, matches);
    }

    private List<History> read(HistoryDao dao, List<String> matches) {
        List<History> rows = new ArrayList<>();
        // Stay below the SQLite parameter limit on older TV boxes.
        for (int i = 0; i < matches.size(); i += 900) {
            rows.addAll(dao.byKeys(matches.subList(i, Math.min(i + 900, matches.size()))));
        }
        rows.removeIf(item -> !scope.contains(item.getCid()));
        return rows;
    }
}
