package com.islandrelay;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * SystemUI 补丁注入的回复 PendingIntent 随机 nonce 存储（内存不可变记录）。
 *
 * 安全设计：
 *   - 有效期收紧至 15 分钟（{@link #DEFAULT_TTL_MS}），降低 PendingIntent 截获与重放窗口；
 *   - 容量上限 64 条（LRU 淘汰）；
 *   - 同一通知（pkg/id/tag）刷新补丁时立即作废其旧 nonce；
 *   - 通知被系统/用户移除时通过 {@link #revokeByNotification} 立即吊销对应 nonce。
 */
public final class ReplyNonceStore {

    /** 默认 nonce 有效期：15 分钟。 */
    public static final long DEFAULT_TTL_MS = 15L * 60L * 1000L;
    /** 默认内存记录上限。 */
    public static final int DEFAULT_MAX_RECORDS = 64;

    public static final class Record {
        public final String pkg;
        public final int id;
        public final String tag;
        public final String conv;
        public final String hint;
        public final int chatType;
        public final long createdAt;

        public Record(String pkg, int id, String tag, String conv, String hint,
                      int chatType, long createdAt) {
            this.pkg = pkg;
            this.id = id;
            this.tag = tag;
            this.conv = conv;
            this.hint = hint;
            this.chatType = chatType;
            this.createdAt = createdAt;
        }

        public String notifKey() {
            return makeNotifKey(pkg, id, tag);
        }
    }

    private final int maxRecords;
    private final long ttlMs;
    private final LinkedHashMap<String, Record> records;

    public ReplyNonceStore() {
        this(DEFAULT_MAX_RECORDS, DEFAULT_TTL_MS);
    }

    public ReplyNonceStore(int maxRecords, long ttlMs) {
        this.maxRecords = Math.max(1, maxRecords);
        this.ttlMs = Math.max(1L, ttlMs);
        this.records = new LinkedHashMap<String, Record>(this.maxRecords, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Record> eldest) {
                return size() > ReplyNonceStore.this.maxRecords;
            }
        };
    }

    public static String makeNotifKey(String pkg, int id, String tag) {
        return pkg + "/" + id + "/" + tag;
    }

    /** 写入一条新 nonce 记录：先清过期项，同时吊销同一通知此前签发的旧 nonce。 */
    public synchronized void put(String nonce, Record rec, long nowMs) {
        if (nonce == null || nonce.isEmpty() || rec == null) return;
        pruneExpiredLocked(nowMs);
        String targetKey = rec.notifKey();
        Iterator<Map.Entry<String, Record>> it = records.entrySet().iterator();
        while (it.hasNext()) {
            Record existing = it.next().getValue();
            if (existing != null && targetKey.equals(existing.notifKey())) {
                it.remove();
            }
        }
        records.put(nonce, rec);
    }

    /** 读取有效记录；不存在或超过 TTL 时移除并返回 null。 */
    public synchronized Record get(String nonce, long nowMs) {
        if (nonce == null || nonce.isEmpty()) return null;
        Record rec = records.get(nonce);
        if (rec == null) return null;
        if (nowMs - rec.createdAt > ttlMs) {
            records.remove(nonce);
            return null;
        }
        return rec;
    }

    /** 通知移除时即时吊销该通知对应的全部 nonce。 */
    public synchronized int revokeByNotification(String pkg, int id, String tag) {
        if (pkg == null) return 0;
        String targetKey = makeNotifKey(pkg, id, tag);
        int removed = 0;
        Iterator<Map.Entry<String, Record>> it = records.entrySet().iterator();
        while (it.hasNext()) {
            Record r = it.next().getValue();
            if (r != null && targetKey.equals(r.notifKey())) {
                it.remove();
                removed++;
            }
        }
        return removed;
    }

    public synchronized int size() {
        return records.size();
    }

    public synchronized void clear() {
        records.clear();
    }

    private void pruneExpiredLocked(long nowMs) {
        Iterator<Map.Entry<String, Record>> it = records.entrySet().iterator();
        while (it.hasNext()) {
            Record r = it.next().getValue();
            if (r == null || nowMs - r.createdAt > ttlMs) {
                it.remove();
            }
        }
    }
}
